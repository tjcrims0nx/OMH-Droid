#!/usr/bin/env python3
"""Check two APKs, never install/sign/modify either file. No signing keys accepted."""
import argparse, hashlib, json, os, re, subprocess, sys
from pathlib import Path

APP = 'com.openmind.harness'
ALPHA_SHA = 'ef21868aca92429c4e7e7ddf9e58704cd56f3702b9d7f8155feb0a0531e9f5ef'
ALPHA_CERT = '293c6762154257d384f12ff5cdc37337a52803a9297da8805b84dc7ac2754679'

def extract(path, bt):
    path = Path(path).resolve(strict=True)
    data = subprocess.check_output([str(bt/'apksigner'), 'verify', '--verbose', '--print-certs', str(path)], text=True)
    certs = re.findall(r'^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-f]{64})$', data, re.M)
    if len(certs) != 1 or not re.search(r'^Verified using v[23] scheme \(APK Signature Scheme v[23]\): true$', data, re.M):
        raise ValueError('expected a single verified v2/v3 signer')
    info = subprocess.check_output([str(bt/'aapt'), 'dump', 'badging', str(path)], text=True)
    ids = re.findall(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']*)'", info, re.M)
    if len(ids) != 1 or re.search(r"^package:.*\bsplit='", info, re.M):
        raise ValueError('expected one standalone base APK')
    package, version, name = ids[0]
    with path.open('rb') as f:
        digest = hashlib.file_digest(f, 'sha256').hexdigest()
    return dict(package=package, versionCode=int(version), versionName=name,
                signer=certs[0], sha256=digest, debuggable='application-debuggable' in info.splitlines())

def evaluate(old, new, mode):
    if mode not in ('release', 'emulator', 'reject-published'): raise ValueError('unknown mode')
    failures = []
    if old['package'] != APP or new['package'] != APP: failures.append('package ID mismatch')
    if mode == 'reject-published':
        if old['signer'] == new['signer']: failures.append('negative test requires different signers')
    elif old['signer'] != new['signer']: failures.append('different signing certificate')
    if new['versionCode'] <= old['versionCode']: failures.append('versionCode must increase')
    if old['sha256'] == new['sha256']: failures.append('same APK supplied twice')
    if mode in ('release','reject-published'):
        if (old['sha256'], old['signer'], old['versionCode']) != (ALPHA_SHA, ALPHA_CERT, 1):
            failures.append('not the pinned published alpha')
        if mode == 'release' and new['debuggable']: failures.append('debug candidate not a release')
        if mode == 'reject-published' and not new['debuggable']: failures.append('negative fixture requires a disposable debug build')
    elif (old['versionCode'] != 1 or old['sha256'] == ALPHA_SHA or old['signer'] == ALPHA_CERT
          or not old['debuggable'] or not new['debuggable']):
        failures.append('emulator mode requires a freshly test-signed baseline and debug candidate')
    return failures

def main():
    p = argparse.ArgumentParser()
    p.add_argument('mode', choices=['release', 'emulator', 'reject-published'])
    p.add_argument('baseline'); p.add_argument('candidate')
    opt = p.parse_args()
    bt = Path(os.environ['ANDROID_HOME'])/'build-tools'/'35.0.0'
    old, new = extract(opt.baseline, bt), extract(opt.candidate, bt)
    failures = evaluate(old, new, opt.mode)
    print(json.dumps(dict(mode=opt.mode, baseline=old, candidate=new, failures=failures), indent=2))
    return int(bool(failures))

if __name__ == '__main__':
    sys.exit(main())
