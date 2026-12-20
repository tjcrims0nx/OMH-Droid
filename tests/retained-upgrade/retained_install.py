#!/usr/bin/env python3
"""Black-box retained install. Only a fresh API 34 emulator; no uninstall/data clear or prefs injection."""
import hashlib, json, os, re, secrets, subprocess, sys, tempfile, threading, time
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from xml.etree import ElementTree as ET
from identity import APP, evaluate, extract

def require(ok, msg):
    if not ok: raise RuntimeError(msg)

def serve_fixture(nonce, retained=True):
    first, first_reply, second, second_reply = [f'{w}{nonce}' for w in ('Seed','SeedReply','Continue','Retained')]
    secret = 'TestOnly' + secrets.token_hex(20)
    model = 'fixture' + nonce
    transcript = [('user',first), ('assistant',first_reply), ('user',second)]
    accepted = []
    rejected = []
    class Provider(BaseHTTPRequestHandler):
        def log_message(self, *_): pass
        def do_POST(self):
            try:
                count = len(accepted)
                require(count < 2 and self.path == '/v1/chat/completions', 'unexpected request')
                require(self.headers.get('Authorization') == 'Bearer '+secret, 'saved credential not used')
                size = int(self.headers.get('Content-Length','-1'))
                require(0 < size < 16384,'bad length')
                body = json.loads(self.rfile.read(size))
                require(body.get('model') == model, 'saved model not used')
                require([(m['role'],m['content']) for m in body['messages']] == transcript[:1 if count == 0 else 3], 'wrong history')
                require((body.get('stream') is True) if count and retained else ('stream' not in body), 'unexpected client')
                response = json.dumps({'choices':[{'message':{'content':first_reply if count == 0 else second_reply},'finish_reason':'stop'}]}).encode()
                accepted.append(count+1)
                self.send_response(200); self.send_header('Content-Type','application/json'); self.send_header('Content-Length',str(len(response))); self.end_headers()
                self.wfile.write(response)
            except Exception:
                rejected.append(True); self.send_error(400)
    server = HTTPServer(('127.0.0.1',0),Provider)
    threading.Thread(target=server.serve_forever,daemon=True).start()
    return server, (first,first_reply,second,second_reply,secret,model), accepted,rejected

def main():
    if len(sys.argv) != 6 or sys.argv[3] not in ('phone','tablet') or sys.argv[5] not in ('emulator','reject-published'):
        sys.exit('baseline.apk candidate.apk phone|tablet NEW_EVIDENCE_DIRECTORY emulator|reject-published')
    old,new,profile,out = Path(sys.argv[1]).resolve(),Path(sys.argv[2]).resolve(),sys.argv[3],Path(sys.argv[4])
    bt = Path(os.environ['ANDROID_HOME'])/'build-tools'/'35.0.0'
    mode = sys.argv[5]
    retained = mode=='emulator'
    before, after = extract(old,bt),extract(new,bt)
    require(not evaluate(before, after, mode), 'not an eligible test pair')
    out.mkdir(parents=True,exist_ok=False)
    serial = subprocess.check_output(['adb','get-serialno'],text=True).strip()
    require(re.fullmatch(r'emulator-[0-9]+',serial),'only one Android emulator is permitted')
    def adb(*args, raw=False):
        result = subprocess.run(['adb','-s',serial,*args],capture_output=True,timeout=45)
        require(result.returncode == 0, 'adb operation failed: '+args[0])
        return result.stdout if raw else result.stdout.decode().strip()
    def sh(*args): return adb('shell',*args)
    def screenshot(name): (out/name).write_bytes(adb('exec-out','screencap','-p',raw=True))
    def hash_installed(expected):
        m = re.fullmatch(r'package:(/data/app/[\w/~+=.-]+/base\.apk)',sh('pm','path','--user','0',APP))
        require(m and '..' not in m[1], 'expected a single installed base APK')
        with tempfile.TemporaryDirectory() as td:
            path = Path(td)/'installed.apk'
            adb('pull',m[1],str(path))
            with path.open('rb') as f: require(hashlib.file_digest(f,'sha256').hexdigest()==expected,'installed bytes mismatch')
    def identity():
        uid=re.fullmatch(r'package:com\.openmind\.harness uid:(\d+)',sh('pm','list','packages','-U','--user','0',APP))
        stamp=re.findall(r'^\s*firstInstallTime=([^\r\n]+)$',sh('dumpsys','package',APP),re.M)
        require(uid and len(stamp)==1,'missing unambiguous installed identity')
        return [uid[1],stamp[0]]
    require(sh('getprop','ro.kernel.qemu')=='1' and sh('am','get-current-user')=='0' and sh('getprop','ro.build.version.sdk')=='34','not a clean supported emulator profile')
    pixels=(sh('wm','size').splitlines() or [''])[-1].split()[-1]
    density=(sh('wm','density').splitlines() or [''])[-1].split()[-1]
    require(re.fullmatch(r'[0-9]+x[0-9]+',pixels) and density.isdecimal() and int(density)>0,'unrecognized display')
    smallest_dp=min(map(int,pixels.split('x')))*160/int(density)
    require((smallest_dp>=600)==(profile=='tablet'),'device geometry does not match its reported profile')
    packages=sh('pm','list','packages','--user','0').splitlines()
    require('package:android' in packages and 'package:'+APP not in packages,'refusing to touch an existing app')
    require('Success' in adb('install','--no-streaming',str(old)), 'old install failed')
    hash_installed(before['sha256']); install_id=identity()
    server, (first,ans1,second,ans2,token,model), accepted,rejected=serve_fixture(secrets.token_hex(5),retained)
    # No global port binding, credentials, production data, or app-files access.
    port=server.server_port
    mappings=adb('reverse','--list').splitlines()
    require(not any(re.search(r'\btcp:18081\b',line) for line in mappings),'emulator test port already in use')
    adb('reverse','--no-rebind','tcp:18081','tcp:'+str(port))
    xml_path='/data/local/tmp/omh-retained-'+secrets.token_hex(12)+'.xml'
    def snapshot():
        # exec-out has no controlling tty; dump via a unique shell-owned scratch file.
        message=sh('uiautomator','dump',xml_path)
        if ('dumped to: '+xml_path) not in message: return []
        result=adb('exec-out','cat',xml_path,raw=True)
        end=result.find(b'</hierarchy>')
        if end < 0: return []
        start=result.find(b'<hierarchy')
        if start < 0: return []
        root=ET.fromstring(result[start:end+12])
        return [node.attrib for node in root.iter('node') if node.get('package')==APP]
    def find(pred, hint):
        deadline=time.monotonic()+40
        while time.monotonic()<deadline:
            hits=[n for n in snapshot() if pred(n)]
            if hits: return hits[0]
            time.sleep(.25)
        raise RuntimeError('visible control missing: '+hint)
    def text_node(t): return find(lambda n:t.lower() == n.get('text','').lower() and n.get('enabled')=='true', 'enabled named control')
    def editor(i):
        def lookup():
            nodes=[n for n in snapshot() if n.get('class')=='android.widget.EditText']
            return nodes[i] if i < len(nodes) else None
        for _ in range(12):
            n=lookup()
            if n:return n
        raise RuntimeError('form field not visible')
    def tap(n):
        pos=re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]',n['bounds'])
        require(pos is not None and n.get('enabled')=='true','disabled/invisible control')
        l,t,r,b=map(int,pos.groups());require(r>l and b>t,'empty bounds')
        sh('input','tap',str((l+r)//2),str((t+b)//2))
    def set_text(n,value):
        require(re.fullmatch(r'[A-Za-z0-9/:.]+',value),'non-fixture text')
        tap(n);sh('input','keycombination','113','29');sh('input','keyevent','67');sh('input','text',value)
        if re.search(r'\bmInputShown=true\b', sh('dumpsys','input_method')): sh('input','keyevent','KEYCODE_BACK')
    def state_msg(t):return find(lambda n:t in n.get('text',''), 'expected reply/history')
    def start():
        result=sh('am','start','-W','-n',APP+'/.MainActivity')
        require('Status: ok' in result,'activity failed to start')
    def send(value):
        set_text(editor(0),value)
        tap(text_node('Send'))
    try:
        for setting in ['window_animation_scale','transition_animation_scale','animator_duration_scale']:
            sh('settings','put','global',setting,'0')
        sh('input','keyevent','KEYCODE_WAKEUP');sh('wm','dismiss-keyguard')
        sh('settings','put','secure','show_ime_with_hard_keyboard','0')
        start();tap(text_node('Settings'))
        set_text(editor(0),'http://localhost:18081/v1')
        set_text(editor(1),model);set_text(editor(2),token);tap(text_node('Save'))
        send(first);state_msg(ans1)
        require(accepted==[1] and not rejected,'old app did not send actual first message')
        screenshot('before.png')
        sh('am','force-stop',APP)
        if retained:
            require('Success' in adb('install','--no-streaming','-r',str(new)),'non-destructive replacement rejected')
        else:
            neg=subprocess.run(['adb','-s',serial,'install','--no-streaming','-r',str(new)],capture_output=True,text=True,timeout=45)
            require(neg.returncode != 0 and re.search(r'Failure \[INSTALL_FAILED_UPDATE_INCOMPATIBLE: [^\]\n]*signature',neg.stdout+neg.stderr,re.I),
                    'expected Android to reject the signature mismatch explicitly')
        hash_installed((after if retained else before)['sha256'])
        require(identity()==install_id,'package UID/initial installation changed')
        start();state_msg(ans1);screenshot('restored.png')
        send(second);state_msg(ans2);require(accepted==[1,2] and not rejected,'new app did not replay actual history/model/credential')
        sh('am','force-stop',APP);start();state_msg(ans2);screenshot('after-restart.png')
        (out/'retention.json').write_text(json.dumps(dict(proof='DISPOSABLE_SIGNER_RETAINED_INSTALL_V1' if retained else 'PUBLISHED_SIGNER_REJECTION_V1',
            mode=mode, profile=profile, smallest_width_dp=smallest_dp, uid=int(install_id[0]), first_install_time=install_id[1],
            apk_after_attempt=(after if retained else before)['sha256'],
            android_result='Success' if retained else 'INSTALL_FAILED_UPDATE_INCOMPATIBLE',
            app=APP, baseline=before, candidate=after, package_identity_unchanged=True,
            verified_requests=2, restored_reply_and_credential=True, second_reply_survived_restart=True),indent=2)+'\n')
        print(mode+' retained workspace validated: '+profile)
    finally:
        server.shutdown();server.server_close();adb('reverse','--remove','tcp:18081');sh('rm','-f',xml_path)

if __name__=='__main__': main()
