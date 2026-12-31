import os, hashlib, json
from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey, X25519PublicKey
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from cryptography.hazmat.primitives import hashes

p = 2**255-19
L = 2**252 + 27742317777372353535851937790883648493
d = (-121665 * pow(121666, p-2, p)) % p
def inv(a): return pow(a, p-2, p)
def recover_x(y, sign):
    x2 = (y*y-1) * inv(d*y*y+1) % p
    x = pow(x2, (p+3)//8, p)
    if (x*x - x2) % p != 0: x = x * pow(2, (p-1)//4, p) % p
    assert (x*x - x2) % p == 0
    if (x & 1) != sign: x = p - x
    return x
By = 4*inv(5) % p
Bx = recover_x(By, 0)
B = (Bx, By, 1, Bx*By % p)
def add(P, Q):
    A=(P[1]-P[0])*(Q[1]-Q[0])%p; Bq=(P[1]+P[0])*(Q[1]+Q[0])%p
    C=P[3]*2*d*Q[3]%p; D=P[2]*2*Q[2]%p
    E=Bq-A; F=D-C; G=D+C; H=Bq+A
    return (E*F%p,G*H%p,F*G%p,E*H%p)
def mul(P,k):
    R=(0,1,1,0)
    for i in reversed(range(k.bit_length())):
        R=add(R,R)
        if (k>>i)&1: R=add(R,P)
    return R
def enc(P):
    zi=inv(P[2]); x=P[0]*zi%p; y=P[1]*zi%p
    b=bytearray(y.to_bytes(32,'little'))
    if x&1: b[31]|=0x80
    return bytes(b)
def le(b): return int.from_bytes(b,'little')
def xeddsa_sign(priv, msg, rnd):
    a = le(priv)
    aenc = enc(mul(B,a))
    signbit = aenc[31] & 0x80
    prefix = bytes([0xFE]) + bytes([0xFF])*31
    r = le(hashlib.sha512(prefix+priv+msg+rnd).digest()) % L
    renc = enc(mul(B,r))
    h = le(hashlib.sha512(renc+aenc+msg).digest()) % L
    s = (h*a + r) % L
    sig = bytearray(renc + s.to_bytes(32,'little'))
    sig[63] &= 0x7F
    sig[63] |= signbit
    return bytes(sig)
def mont_to_ed(pub, signbit):
    u = le(pub) & ((1<<255)-1)
    y = (u-1)*inv(u+1) % p
    b = bytearray(y.to_bytes(32,'little'))
    b[31] |= signbit
    return bytes(b)
def xeddsa_verify_ref(pub, msg, sig):
    sig = bytearray(sig); sb = sig[63] & 0x80; sig[63] &= 0x7F
    Ed25519PublicKey.from_public_bytes(mont_to_ed(pub, sb)).verify(bytes(sig), msg)

def clamp(b):
    b=bytearray(b); b[0]&=248; b[31]&=127; b[31]|=64; return bytes(b)

def pub_of(priv):
    return X25519PrivateKey.from_private_bytes(priv).public_key().public_bytes_raw()

if __name__ == '__main__':
    out = []
    for i in range(12):
        a, b = os.urandom(32), os.urandom(32)
        shared = X25519PrivateKey.from_private_bytes(a).exchange(X25519PublicKey.from_public_bytes(pub_of(b)))
        out.append(['x25519', a.hex(), pub_of(b).hex(), shared.hex(), pub_of(a).hex()])
    for i in range(30):
        k, iv = os.urandom(32), os.urandom(12)
        pt = os.urandom(i*7 if i<20 else 1000+i); ad = os.urandom(i % 5 * 9)
        ct = AESGCM(k).encrypt(iv, pt, ad or None)
        out.append(['gcm', k.hex(), iv.hex(), pt.hex(), ad.hex(), ct.hex()])
    for i in range(5):
        ikm, salt = os.urandom(32 if i else 0), os.urandom(32)
        okm = HKDF(hashes.SHA256(), 64, salt, None).derive(ikm)
        out.append(['hkdf', ikm.hex(), salt.hex(), okm.hex()])
    for i in range(10):
        priv = clamp(os.urandom(32)); pub = pub_of(priv)
        msg = os.urandom(i*13); rnd = os.urandom(64)
        sig = xeddsa_sign(priv, msg, rnd)
        xeddsa_verify_ref(pub, msg, sig)  # python self-consistency w/ real Ed25519 verifier
        out.append(['xeddsa', priv.hex(), pub.hex(), msg.hex(), rnd.hex(), sig.hex()])
    open('vectors.txt','w').write('\n'.join(' '.join(x) for x in out)+'\n')
    print(len(out),'vectors; signbits:', sum(1 for x in out if x[0]=='xeddsa' and int(x[5][-2:],16)&0x80))
