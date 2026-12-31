import asyncio, hashlib, hmac, os, sys, time, struct
import websockets
from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey, X25519PublicKey
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from cryptography.hazmat.primitives import hashes
import wabin
from wabin import Node, J
from genvec import xeddsa_sign, xeddsa_verify_ref, clamp, pub_of

def pb_parse(b):
    out=[];i=0
    def vi():
        nonlocal i
        v=0;s=0
        while True:
            c=b[i];i+=1;v|=(c&0x7f)<<s;s+=7
            if not c&0x80: return v
    while i<len(b):
        k=vi();n=k>>3;w=k&7
        if w==0: out.append((n,vi()))
        elif w==2:
            l=vi();out.append((n,b[i:i+l]));i+=l
        elif w==5: out.append((n,int.from_bytes(b[i:i+4],'little')));i+=4
        else: raise Exception('wt')
    return out
def pb_get(f,n):
    for k,v in f:
        if k==n: return v
def pb_w(*items):
    out=bytearray()
    def vi(v):
        while v>0x7f: out.append((v&0x7f)|0x80); v>>=7
        out.append(v)
    for n,v in items:
        if isinstance(v,int): vi(n<<3); vi(v)
        else: vi(n<<3|2); vi(len(v)); out.extend(v)
    return bytes(out)

ROOT_PRIV=clamp(os.urandom(32)); ROOT_PUB=pub_of(ROOT_PRIV)
INTER_PRIV=clamp(os.urandom(32)); INTER_PUB=pub_of(INTER_PRIV)
STATIC_PRIV=os.urandom(32); STATIC_PUB=pub_of(STATIC_PRIV)
ACC_PRIV=clamp(os.urandom(32)); ACC_PUB=pub_of(ACC_PRIV)
open('/tmp/rootkey.txt','w').write(ROOT_PUB.hex())

def make_cert():
    inter_details=pb_w((1,1),(2,0),(3,INTER_PUB),(4,int(time.time())-1000),(5,int(time.time())+100000))
    leaf_details=pb_w((1,2),(2,1),(3,STATIC_PUB),(4,int(time.time())-1000),(5,int(time.time())+100000))
    inter=pb_w((1,inter_details),(2,xeddsa_sign(ROOT_PRIV,inter_details,os.urandom(64))))
    leaf=pb_w((1,leaf_details),(2,xeddsa_sign(INTER_PRIV,leaf_details,os.urandom(64))))
    return pb_w((1,leaf),(2,inter))

def iv(c): return b'\0'*8+struct.pack('>I',c)
class Noise:
    def __init__(s,header):
        s.h=b"Noise_XX_25519_AESGCM_SHA256\0\0\0\0"; s.salt=s.h; s.k=AESGCM(s.h); s.c=0; s.auth(header)
    def auth(s,d): s.h=hashlib.sha256(s.h+d).digest()
    def enc(s,p): ct=s.k.encrypt(iv(s.c),p,s.h); s.c+=1; s.auth(ct); return ct
    def dec(s,ct): p=s.k.decrypt(iv(s.c),ct,s.h); s.c+=1; s.auth(ct); return p
    def mix(s,priv,pub):
        sec=X25519PrivateKey.from_private_bytes(priv).exchange(X25519PublicKey.from_public_bytes(pub))
        o=HKDF(hashes.SHA256(),64,s.salt,None).derive(sec); s.salt=o[:32]; s.k=AESGCM(o[32:]); s.c=0
    def finish(s):
        o=HKDF(hashes.SHA256(),64,s.salt,None).derive(b''); return o[:32],o[32:]  # client write, client read

async def recv_frames(ws,buf):
    while True:
        if len(buf)>=3:
            n=int.from_bytes(buf[:3],'big')
            if len(buf)>=3+n: f=bytes(buf[3:3+n]); del buf[:3+n]; return f
        m=await ws.recv(); buf.extend(m)
def frame(d): return len(d).to_bytes(3,'big')+d

state={'conn':0,'paired':None,'log':[]}
def L(*a): print('[server]',*a,flush=True)

async def handler(ws):
    state['conn']+=1; cn=state['conn']; L('connection',cn)
    buf=bytearray()
    first=await ws.recv(); assert first[:4]==b'WA\x06\x03', first[:4]; buf.extend(first[4:])
    ch=await recv_frames(ws,buf)
    ceph=pb_get(pb_parse(pb_get(pb_parse(ch),2)),1)
    n=Noise(b'WA\x06\x03'); n.auth(ceph)
    seph_priv=os.urandom(32); seph=pub_of(seph_priv); n.auth(seph); n.mix(seph_priv,ceph)
    s_ct=n.enc(STATIC_PUB); n.mix(STATIC_PRIV,ceph); cert_ct=n.enc(make_cert())
    await ws.send(frame(pb_w((3,pb_w((1,seph),(2,s_ct),(3,cert_ct))))))
    cf=pb_get(pb_parse(await recv_frames(ws,buf)),4)
    f=pb_parse(cf)
    cnoise=n.dec(pb_get(f,1)); n.mix(seph_priv,cnoise); payload=n.dec(pb_get(f,2))
    kw,kr=n.finish(); rk=AESGCM(kw); wk=AESGCM(kr); rc=[0]; wc=[0]
    L('handshake ok, client payload',len(payload),'bytes; client noise pub',cnoise.hex()[:12])
    cp=pb_parse(payload)
    async def send(node):
        ct=wk.encrypt(iv(wc[0]),wabin.encode(node),None); wc[0]+=1; await ws.send(frame(ct))
    async def read():
        f=await recv_frames(ws,buf); pt=rk.decrypt(iv(rc[0]),f,None); rc[0]+=1; assert pt[0]==0; return wabin.decode(pt[1:])
    if pb_get(cp,19) is not None:
        pd=pb_parse(pb_get(cp,19)); ident=pb_get(pd,3); L('registration payload: regid',pb_get(pd,1).hex(),'skey id',pb_get(pd,4).hex())
        # verify signed prekey signature like WhatsApp would
        xeddsa_verify_ref(ident,b'\x05'+pb_get(pd,5),pb_get(pd,6)); L('signed prekey signature OK')
        await send(Node('iq',{'from':J('','s.whatsapp.net'),'type':'set','id':'ref1','xmlns':'md'},[Node('pair-device',{},[Node('ref',{},b'2@testref%d'%i) for i in range(3)])]))
        ack=await read(); L('got',ack); assert ack.tag=='iq' and ack.attrs['type']=='result'
        while not os.path.exists('/tmp/qr.txt'): await asyncio.sleep(0.2)
        qr=open('/tmp/qr.txt').read().strip(); L('QR',qr[:80]+'...')
        parts=qr.split('#')[1].split(',')
        import base64
        assert parts[0].startswith('2@testref'); assert base64.b64decode(parts[1])==cnoise; assert base64.b64decode(parts[2])==ident
        adv=base64.b64decode(parts[3]); assert parts[4]=='9'
        dev_details=pb_w((1,12345),(2,int(time.time())),(3,1))
        acc_sig=xeddsa_sign(ACC_PRIV,b'\x06\x00'+dev_details+ident,os.urandom(64))
        signed=pb_w((1,dev_details),(2,ACC_PUB),(3,acc_sig))
        container=pb_w((1,signed),(2,hmac.new(adv,signed,hashlib.sha256).digest()))
        await send(Node('iq',{'from':J('','s.whatsapp.net'),'type':'set','id':'ps1','t':str(int(time.time()))},[Node('pair-success',{},[
            Node('device-identity',{},container),Node('biz',{'name':'Test'}),Node('device',{'jid':J('15551234567','s.whatsapp.net',0,7),'lid':J('99887766','lid',0,7)}),Node('platform',{'name':'android'})])]))
        r=await read(); L('got',r)
        di=r.child('pair-device-sign').child('device-identity'); assert di.attrs['key-index']=='1', di.attrs
        got=pb_parse(di.content); assert pb_get(got,1)==dev_details and pb_get(got,3)==acc_sig and pb_get(got,2) is None
        xeddsa_verify_ref(ident,b'\x06\x01'+dev_details+ident+ACC_PUB,pb_get(got,4)); L('device signature OK')
        state['paired']=True
        await send(Node('stream:error',{'code':'515'}))
        await asyncio.sleep(0.3); await ws.close()
    else:
        L('login payload: username',pb_get(cp,1),'device',pb_get(cp,18),'passive',pb_get(cp,3),'pull',pb_get(cp,33))
        assert pb_get(cp,1)==15551234567 and pb_get(cp,18)==7
        await send(Node('success',{'t':str(int(time.time())),'lid':J('99887766','lid',0,7)}))
        # reply to a ping from client
        try:
            while True:
                m=await asyncio.wait_for(read(),timeout=40); L('got',m)
                if m.attrs.get('xmlns')=='w:p':
                    await send(Node('iq',{'from':J('','s.whatsapp.net'),'type':'result','id':m.attrs['id']}));
                    open('/tmp/ping_ok.txt','w').write('ok')
        except Exception as e: L('end',type(e).__name__)

async def main():
    async with websockets.serve(handler,'127.0.0.1',18081,max_size=None):
        L('listening'); await asyncio.sleep(120)
if __name__=='__main__': asyncio.run(main())
