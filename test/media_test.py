import os, subprocess, hashlib, hmac
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from cryptography.hazmat.primitives import hashes, padding
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
J='/usr/lib/jvm/java-8-openjdk-amd64/bin/java'
def java(*a): return subprocess.check_output([J,'-cp','../build/jvm',"MediaTool",*a],text=True).strip().split(' ')
def keys(mk):
    okm=HKDF(hashes.SHA256(),112,None,b'WhatsApp Image Keys').derive(mk); return okm[:16],okm[16:48],okm[48:80]
ok=0
for size in (0,1,15,16,17,1000,100000,333333):
    plain=os.urandom(size); open('/tmp/p.bin','wb').write(plain)
    # java encrypt -> python decrypt
    mk,psha,esha,pl,ul=java('enc','/tmp/p.bin','/tmp/e.bin'); mk=bytes.fromhex(mk)
    enc=open('/tmp/e.bin','rb').read(); assert len(enc)==int(ul) and int(pl)==size
    iv,ck,mkey=keys(mk); ct,tag=enc[:-10],enc[-10:]
    assert hmac.new(mkey,iv+ct,hashlib.sha256).digest()[:10]==tag, 'java mac'
    assert hashlib.sha256(enc).hexdigest()==esha and hashlib.sha256(plain).hexdigest()==psha
    d=Cipher(algorithms.AES(ck),modes.CBC(iv)).decryptor(); pt=d.update(ct)+d.finalize()
    u=padding.PKCS7(128).unpadder(); assert u.update(pt)+u.finalize()==plain,'java->py'
    # python encrypt -> java decrypt
    mk2=os.urandom(32); iv,ck,mkey=keys(mk2); p=padding.PKCS7(128).padder(); e=Cipher(algorithms.AES(ck),modes.CBC(iv)).encryptor()
    ct=e.update(p.update(plain)+p.finalize())+e.finalize(); blob=ct+hmac.new(mkey,iv+ct,hashlib.sha256).digest()[:10]
    open('/tmp/e2.bin','wb').write(blob)
    out=java('dec','/tmp/e2.bin','/tmp/p2.bin',mk2.hex(),hashlib.sha256(blob).hexdigest())
    assert open('/tmp/p2.bin','rb').read()==plain and out[0]==hashlib.sha256(plain).hexdigest(),'py->java'
    # tamper detection
    bad=bytearray(blob); 
    if len(bad)>12: bad[5]^=1
    open('/tmp/e3.bin','wb').write(bytes(bad))
    try: java('dec','/tmp/e3.bin','/tmp/p3.bin',mk2.hex()); assert size==0 and False
    except subprocess.CalledProcessError: pass
    ok+=1
print('media crypto interop ok for',ok,'sizes')
