# Usage: compile PairCode + crypto + test/PairCodeDump.java, run it > java.out, then run this in the same folder.
# Re-implements the companion side of whatsmeow's pair-code.go and compares every output byte for byte.
import hashlib, hmac
from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey, X25519PublicKey
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives import serialization as S
def seq(n,s): return bytes((s+i*7)&255 for i in range(n))
def hkdf(ikm,salt,info,n):
    prk=hmac.new(salt if salt else b'\0'*32,ikm,'sha256').digest(); t=b'';o=b'';i=1
    while len(o)<n: t=hmac.new(prk,t+info+bytes([i]),'sha256').digest();o+=t;i+=1
    return o[:n]
priv=lambda b: X25519PrivateKey.from_private_bytes(b)
pub=lambda k: k.public_key().public_bytes(S.Encoding.Raw,S.PublicFormat.Raw)
alpha="123456789ABCDEFGHJKLMNPQRSTVWXYZ"
n=int.from_bytes(seq(5,3),'big'); code=''.join(alpha[(n>>(5*i))&31] for i in range(7,-1,-1))
def ctr(key,iv,d):
    c=Cipher(algorithms.AES(key),modes.CTR(iv)).encryptor(); return c.update(d)+c.finalize()
eph=priv(seq(32,11)); ephpub=pub(eph)
wrapped=seq(32,40)+seq(16,90)+ctr(hashlib.pbkdf2_hmac('sha256',code.encode(),seq(32,40),2<<16,32),seq(16,90),ephpub)
pp=priv(seq(32,21)); ppub=pub(pp); idp=priv(seq(32,31)); idpub=pub(idp); pid=priv(seq(32,41)); pidpub=pub(pid)
shared=eph.exchange(X25519PublicKey.from_public_bytes(ppub))
bk=hkdf(shared,seq(32,110),b"link_code_pairing_key_bundle_encryption_key",32)
bundle=seq(32,110)+seq(12,120)+AESGCM(bk).encrypt(seq(12,120),idpub+pidpub+seq(32,100),None)
adv=hkdf(shared+idp.exchange(X25519PublicKey.from_public_bytes(pidpub))+seq(32,100),b'',b"adv_secret",32)
out={l.split()[0]:l.split()[1] for l in open('java.out') if len(l.split())>1}
print('code',code==out['code'],'wrapped',wrapped.hex()==out['wrapped'],'bundle',bundle.hex()==out['bundle'],'adv',adv.hex()==out['adv'])
