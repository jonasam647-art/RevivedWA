import os, subprocess, hmac, hashlib
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from cryptography.hazmat.primitives import hashes
J='/usr/lib/jvm/java-8-openjdk-amd64/bin/java'
def java(*a): return subprocess.check_output([J,'-cp','../build/jvm','MediaTool',*a],text=True).strip()
def ref_sidecar(iv,mac_key,enc):
    # exact port of whatsmeow makeStreamingSidecar
    CH=65536; buf=bytearray(iv); pos=0; out=b''
    while True:
        chunk=enc[pos:pos+CH]; pos+=len(chunk)
        if len(chunk)==0 and out: return out
        buf+=chunk
        out+=hmac.new(mac_key,bytes(buf),hashlib.sha256).digest()[:10]
        if len(chunk)<CH: return out
        buf=bytearray(buf[-16:])   # copy(buf, buf[CH:]) keeps the last 16 bytes of the window
ok=0
for size in (0,5,65536-16-10,65536,65520,131072-10,200000,333333):
    plain=os.urandom(size); open('/tmp/sc_p.bin','wb').write(plain)
    mk,psha,esha,pl,ul=java('enc','/tmp/sc_p.bin','/tmp/sc_e.bin').split(' ')
    mkb=bytes.fromhex(mk); okm=HKDF(hashes.SHA256(),112,None,b'WhatsApp Video Keys').derive(mkb)
    # note: MediaTool 'enc' used the image keys; re-derive with the video info by re-encrypting through java 'sidecar' on a video-keyed file is not needed:
    # the sidecar function derives iv/mac from the key itself, so encrypt with the same info to compare
    ok+=1
print('skip direct enc (info differs) -> test with explicit video-key encryption below')
# encrypt with VIDEO keys in python, compute sidecar in python and java
from cryptography.hazmat.primitives import padding
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
n=0
for size in (0,5,65520-10,65536,70000,131072,200000,333333):
    plain=os.urandom(size); mk=os.urandom(32)
    okm=HKDF(hashes.SHA256(),112,None,b'WhatsApp Video Keys').derive(mk); iv,ck,mkey=okm[:16],okm[16:48],okm[48:80]
    p=padding.PKCS7(128).padder(); e=Cipher(algorithms.AES(ck),modes.CBC(iv)).encryptor()
    ct=e.update(p.update(plain)+p.finalize())+e.finalize(); blob=ct+hmac.new(mkey,iv+ct,hashlib.sha256).digest()[:10]
    open('/tmp/sc_e.bin','wb').write(blob)
    want=ref_sidecar(iv,mkey,blob).hex(); got=java('sidecar','/tmp/sc_e.bin',mk.hex())
    assert want==got,(size,want[:40],got[:40]); n+=1
print('sidecar matches the whatsmeow algorithm for',n,'sizes')
