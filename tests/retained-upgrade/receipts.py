import hashlib,json,struct,sys
from pathlib import Path
from identity import evaluate

def check(pair_path,old,new,phone,tablet):
    pair=json.loads(Path(pair_path).read_text())
    old_id,new_id=pair['baseline'],pair['candidate']
    mode=pair['mode'];retained=mode=='emulator'
    if mode not in ('emulator','reject-published') or pair['failures'] != [] or evaluate(old_id,new_id,mode):
        raise ValueError('unacceptable APK identity report')
    for path,expected in [(old,old_id),(new,new_id)]:
        with Path(path).open('rb') as f:
            if hashlib.file_digest(f,'sha256').hexdigest()!=expected['sha256']:raise ValueError('APK did not match evidence')
    for profile,path in [('phone',phone),('tablet',tablet)]:
        d=Path(path);r=json.loads((d/'retention.json').read_text())
        if not(r['proof']==('DISPOSABLE_SIGNER_RETAINED_INSTALL_V1' if retained else 'PUBLISHED_SIGNER_REJECTION_V1') and
               r['mode']==mode and r['android_result']==('Success' if retained else 'INSTALL_FAILED_UPDATE_INCOMPATIBLE') and
               r['apk_after_attempt']==(new_id if retained else old_id)['sha256'] and
               type(r['uid']) is int and r['uid']>=10000 and len(r['first_install_time'])>10 and r['profile']==profile and
               type(r['smallest_width_dp']) in (float,int) and ((r['smallest_width_dp']>=600)==(profile=='tablet')) and
               r['baseline']==old_id and r['candidate']==new_id and r['package_identity_unchanged'] is True and
               r['verified_requests']==2 and r['restored_reply_and_credential'] is True and r['second_reply_survived_restart'] is True):
            raise ValueError('retention receipt is missing or inconsistent: '+profile)
        for shot in ('before.png','restored.png','after-restart.png'):
            with (d/shot).open('rb') as f:
                hdr=f.read(24)
            if hdr[:8]!=b'\x89PNG\r\n\x1a\n' or hdr[12:16]!=b'IHDR' or min(struct.unpack('>II',hdr[16:]))<240:
                raise ValueError('missing screenshot evidence: '+profile+'/'+shot)
    print('Both simulators: '+mode+'; installed bytes, UID, visible history and usable credential verified. Not a public release gate by itself.')

if __name__=='__main__': check(*sys.argv[1:])
