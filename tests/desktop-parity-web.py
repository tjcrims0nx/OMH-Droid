"""Check the built Android React UI in Chromium. Narrow, local test of the native port contract.
Not an Android emulator, a provider response, or an MCP/Android Keystore integration test.
Run: python tests/desktop-parity-web.py --screenshots /tmp/android-openui-evidence
Requires playwright for Python, a Chromium executable, and mobile-openui/dist from npm run build.
"""
import argparse
import functools
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Thread
import shutil
import time

from playwright.sync_api import expect, sync_playwright

class QuietFiles(SimpleHTTPRequestHandler):
    def log_message(self, *_):
        pass

def run(page, name, size, folder):
    page.set_viewport_size(size)
    errors = []
    page.on('pageerror', lambda exc: errors.append(str(exc)))
    requests = []
    page.on('request', lambda req: requests.append(req.url))
    def shot(stage):
        if folder:
            page.screenshot(path=str(folder / f'{name}-{stage}.png'))
    def saw_command(expression):
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline:
            if page.evaluate(expression):
                return
            time.sleep(.03)
        raise AssertionError((expression, page.evaluate('window.testCommands')))
    def snapshot(busy=False, messages=None):
        data = dict(providers=['OpenAI-compatible','Anthropic'], selected=0,
                    messages=messages or [], chats=[], activeChat=0, busy=busy, clearDraft=busy, status='')
        page.evaluate('snapshot => window.testNativePort.postMessage(JSON.stringify(snapshot))', data)
    page.goto(BASE, wait_until='networkidle')
    expect(page.get_by_role('status')).to_contain_text('Waiting for the Android message channel')
    expect(page.locator('textarea')).to_have_count(0)
    shot('startup')
    page.evaluate("""() => {
      const channel = new MessageChannel();
      window.testNativePort = channel.port1;
      window.testCommands = [];
      window.testNativePort.onmessage = e => testCommands.push(JSON.parse(e.data));
      window.postMessage('omh-home', location.origin, [channel.port2]);
    }""")
    saw_command("window.testCommands.some(cmd => cmd.type === 'state')")
    expect(page.get_by_role('status')).to_contain_text('Loading saved workspace state')
    snapshot()
    expect(page.locator('#startup')).to_be_hidden()
    expect(page.get_by_role('heading', name='What can I help you build?')).to_be_visible()
    expect(page.locator('.composer .orb-black')).to_be_visible()
    expect(page.locator('.composer .orb-black')).to_have_attribute('aria-hidden','true')
    expect(page.locator('aside')).to_be_visible() if size['width'] >= 700 else expect(page.locator('aside')).to_be_hidden()
    assert page.locator('.stage').evaluate("e => getComputedStyle(e).backgroundColor") == 'rgb(16, 13, 23)'
    assert page.locator('.stage').evaluate("e => getComputedStyle(e, '::before').backgroundImage.includes('radial-gradient')")
    assert page.locator('.hero img').evaluate('e => e.complete && e.naturalWidth > 0')
    assert page.locator('body').evaluate('e => e.scrollWidth <= innerWidth')
    assert page.locator('.orb-black .composer-orb-fallback').evaluate("(e) => getComputedStyle(e, '::after').animationName") == 'composer-orb-tide'
    assert page.locator('.suggestion-arrow').count() == 3
    shot('ready')
    awaiter = page.locator('#composer')
    page.get_by_role('button',name='Plan a project').click()
    expect(awaiter).to_have_value('Plan a project')
    page.locator('#provider').select_option('1')
    saw_command("testCommands.some(c => c.type === 'provider' && c.index === 1)")
    page.get_by_role('button',name='Send',exact=True).click()
    saw_command("testCommands.some(c => c.type === 'send' && c.text === 'Plan a project')")
    snapshot(True, [{'role':'user','content':'Plan a project'}])
    expect(page.locator('.assistant-waiting .orb-purple[data-active=true]')).to_be_visible()
    expect(awaiter).to_have_value('')
    shot('thinking')
    msgs = [{'role':'assistant','content':'First response.'}, {'role':'user','content':'What next?'}, {'role':'assistant','content':'Second response.'}]
    snapshot(False, msgs)
    expect(page.locator('.assistant-waiting')).to_have_count(0)
    expect(page.locator('article.assistant .orb-purple')).to_have_count(2)
    expect(page.locator('article.assistant:last-child .orb-purple[data-drifting=true]')).to_be_visible()
    expect(page.locator('.orb-purple[data-drifting=true]')).to_have_count(1)
    assert page.locator('.orb-purple[data-drifting=true] .composer-orb-fallback').evaluate('e => getComputedStyle(e).animationName') == 'composer-orb-tide'
    shot('reply')
    # Validate the optional GPU path can fall back without losing the frame.
    page.emulate_media(reduced_motion='reduce')
    snapshot(True,msgs)
    expect(page.locator('.assistant-waiting .orb-purple')).to_have_attribute('data-renderer','css')
    for selector, pseudo in [('.orb-black .composer-orb-fallback','::after'), ('.orb-purple[data-drifting=true] .composer-orb-fallback',None), ('.assistant-waiting .composer-orb-fallback','::after'),('.stage','::before')]:
        assert page.locator(selector).evaluate('(e,p) => getComputedStyle(e,p).animationName',pseudo) == 'none'
    shot('reduced-motion')
    assert not errors,errors
    assert all(url.startswith(BASE) for url in requests),requests
    print(f'PASS {name}: startup handshake, palette, responsive navigation, composer, suggestions, provider selection, send, thinking, latest-reply shimmer, reduced motion, no remote assets')

if __name__ == '__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--chromium',default=shutil.which('chromium') or shutil.which('google-chrome'))
    parser.add_argument('--screenshots',type=Path)
    args=parser.parse_args()
    if args.screenshots:
        args.screenshots.mkdir(parents=True,exist_ok=True)
    dist=Path(__file__).resolve().parents[1]/'mobile-openui'/'dist'
    if not (dist/'index.html').is_file():
        parser.error('Build mobile-openui first (npm ci && npm run build).')
    server=ThreadingHTTPServer(('127.0.0.1',0),functools.partial(QuietFiles,directory=str(dist)))
    BASE=f'http://127.0.0.1:{server.server_port}/'
    Thread(target=server.serve_forever,daemon=True).start()
    try:
        with sync_playwright() as pw:
            br=pw.chromium.launch(executable_path=args.chromium,headless=True)
            try:
                for name, w,h in [('phone',393,852),('phone-landscape',852,393),('tablet',800,1280),('tablet-landscape',1280,800)]:
                    p=br.new_page(reduced_motion='no-preference')
                    try: run(p,name,dict(width=w,height=h),args.screenshots)
                    finally: p.close()
            finally: br.close()
    finally:
        server.shutdown()
        server.server_close()
