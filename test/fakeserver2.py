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
        L('login payload: username',pb_get(cp,1),'device',pb_get(cp,18))
        await send(Node('success',{'t':str(int(time.time())),'lid':J('99887766','lid',0,7)}))
        await stage2(read,send)

import base64
from axolotl.sessionbuilder import SessionBuilder
from axolotl.sessioncipher import SessionCipher
from axolotl.ecc.curve import Curve
from axolotl.protocol.prekeywhispermessage import PreKeyWhisperMessage
from axolotl.protocol.whispermessage import WhisperMessage
from axolotl.state.prekeybundle import PreKeyBundle
from axolotl.tests.inmemoryaxolotlstore import InMemoryAxolotlStore
from axolotl.state.prekeyrecord import PreKeyRecord
from axolotl.state.signedprekeyrecord import SignedPreKeyRecord
from axolotl.ecc.djbec import DjbECPublicKey
from axolotl.identitykey import IdentityKey

def padmsg(b):
    p=7; return b+bytes([p])*p
def unpad(b): return b[:-b[-1]]
def pub(raw): return DjbECPublicKey(raw)


import threading, http.server, json, hmac as _hmac, hashlib as _hl
from cryptography.hazmat.primitives.kdf.hkdf import HKDF as _HKDF
from cryptography.hazmat.primitives import hashes as _hashes, padding as _padding
from cryptography.hazmat.primitives.ciphers import Cipher as _Cipher, algorithms as _alg, modes as _modes
BLOBS={}
def ref_sidecar(iv,mac_key,enc):
    CH=65536; buf=bytearray(iv); pos=0; out=b''
    while True:
        chunk=enc[pos:pos+CH]; pos+=len(chunk)
        if len(chunk)==0 and out: return out
        buf+=chunk
        out+=_hmac.new(mac_key,bytes(buf),_hl.sha256).digest()[:10]
        if len(chunk)<CH: return out
        buf=bytearray(buf[-16:])
def _mkeys(mk,info=b'WhatsApp Image Keys'):
    okm=_HKDF(_hashes.SHA256(),112,None,info).derive(mk); return okm[:16],okm[16:48],okm[48:80]
def media_enc(plain,info=b'WhatsApp Image Keys'):
    mk=os.urandom(32); iv,ck,mac=_mkeys(mk,info); p=_padding.PKCS7(128).padder(); e=_Cipher(_alg.AES(ck),_modes.CBC(iv)).encryptor()
    ct=e.update(p.update(plain)+p.finalize())+e.finalize(); blob=ct+_hmac.new(mac,iv+ct,_hl.sha256).digest()[:10]; return mk,blob
def media_dec(mk,blob,info=b'WhatsApp Image Keys'):
    iv,ck,mac=_mkeys(mk,info); ct,tag=blob[:-10],blob[-10:]
    assert _hmac.new(mac,iv+ct,_hl.sha256).digest()[:10]==tag,'media MAC'
    d=_Cipher(_alg.AES(ck),_modes.CBC(iv)).decryptor(); u=_padding.PKCS7(128).unpadder(); return u.update(d.update(ct)+d.finalize())+u.finalize()
class _H(http.server.BaseHTTPRequestHandler):
    def log_message(self,*a): pass
    def do_POST(self):
        n=int(self.headers['Content-Length']); body=self.rfile.read(n)
        idx=len([k for k in BLOBS if k.startswith('/o1/v/up')])+1; dp='/o1/v/up%d?ccb=1'%idx
        BLOBS[dp]=body; BLOBS['last_upload_path']=self.path; BLOBS['last_upload_headers']=dict(self.headers)
        out=json.dumps({'url':'https://mmg.whatsapp.net'+dp,'direct_path':dp}).replace('/','\\/').encode()
        self.send_response(200); self.send_header('Content-Length',str(len(out))); self.end_headers(); self.wfile.write(out)
    def do_GET(self):
        key=self.path.split('&hash=')[0]
        body=BLOBS.get(key)
        if body is None: self.send_response(404); self.send_header('Content-Length','0'); self.end_headers(); return
        # send chunked to exercise the client's chunk decoder
        self.send_response(200); self.send_header('Transfer-Encoding','chunked'); self.end_headers()
        for i in range(0,len(body),7000):
            ch=body[i:i+7000]; self.wfile.write(b'%x\r\n'%len(ch)+ch+b'\r\n')
        self.wfile.write(b'0\r\n\r\n')
_srv=http.server.ThreadingHTTPServer(('127.0.0.1',18082),_H); threading.Thread(target=_srv.serve_forever,daemon=True).start()

checks=[]
def CHECK(c,msg):
    checks.append((bool(c),msg)); L('CHECK',('ok' if c else 'FAIL'),msg)
    open('/tmp/stage2_result.txt','w').write('\n'.join(('ok   ' if ok else 'FAIL ')+m for ok,m in checks))

async def stage2(read,send):
    uploaded={}
    alice=InMemoryAxolotlStore()
    peers={}
    ownlid_devices=[0,7]
    def bob_for(jid):
        if jid in peers: return peers[jid]
        st=InMemoryAxolotlStore(); pk=Curve.generateKeyPair(); spk=Curve.generateKeyPair()
        sig=Curve.calculateSignature(st.getIdentityKeyPair().getPrivateKey(),spk.getPublicKey().serialize())
        st.storePreKey(5,PreKeyRecord(5,pk)); st.storeSignedPreKey(9,SignedPreKeyRecord(9,int(time.time()*1000),spk,sig))
        peers[jid]=(st,pk,spk,sig); return peers[jid]
    SRV=J('','s.whatsapp.net')
    while True:
        n=await asyncio.wait_for(read(),timeout=60)
        tag=n.tag; xmlns=n.attrs.get('xmlns'); t=n.attrs.get('type')
        L('<-',tag,xmlns or '',t or '')
        if tag=='iq' and xmlns=='encrypt' and t=='get' and n.child('count'):
            await send(Node('iq',{'from':SRV,'type':'result','id':n.attrs['id']},[Node('count',{'value':'0'})]))
        elif tag=='iq' and xmlns=='encrypt' and t=='set':
            g=lambda tg:(n.child(tg).content if n.child(tg) else None)
            uploaded['reg']=int.from_bytes(g('registration'),'big'); uploaded['ident']=g('identity'); assert g('type')==b'\x05'
            keys=n.child('list').content; uploaded['keys']=[(int.from_bytes(k.child('id').content,'big'),k.child('value').content) for k in keys]
            sk=n.child('skey'); uploaded['skey']=(int.from_bytes(sk.child('id').content,'big'),sk.child('value').content,sk.child('signature').content)
            CHECK(len(keys)>=10,'client uploaded %d one-time prekeys'%len(keys))
            await send(Node('iq',{'from':SRV,'type':'result','id':n.attrs['id']}))
        elif tag=='iq' and xmlns=='passive':
            await send(Node('iq',{'from':SRV,'type':'result','id':n.attrs['id']}))
            CHECK(n.child('active') is not None,'client went active')
            kid,kpub=uploaded['keys'][0]
            bundle=PreKeyBundle(uploaded['reg'],1,kid,pub(kpub),uploaded['skey'][0],pub(uploaded['skey'][1]),uploaded['skey'][2],IdentityKey(pub(uploaded['ident'])))
            SessionBuilder(alice,alice,alice,alice,'client',1).processPreKeyBundle(bundle)
            CHECK(True,'server verified client signed-prekey signature (XEdDSA)')
            ct=SessionCipher(alice,alice,alice,alice,'client',1).encrypt(padmsg(pb_w((1,b'hello from the python peer'))))
            await send(Node('message',{'from':J('777','lid',0,0),'id':'ABCDEF1','t':str(int(time.time())),'notify':'Python Peer','type':'text','sender_pn':J('15559876543','s.whatsapp.net')},[Node('enc',{'v':'2','type':'pkmsg'},ct.serialize())]))
            await send(Node('call',{'from':J('777','lid',0,0),'id':'CALL1','offline':'5','t':str(int(time.time()))},[Node('terminate',{'call-id':'abc'})]))
            await send(Node('status',{'from':J('status@broadcast','') if False else J('','broadcast') ,'id':'STAT1','participant':J('777','lid',0,0),'offline':'5','t':str(int(time.time()))},[Node('enc',{'type':'pkmsg','v':'2'},b'junk')]))
        elif tag=='ack' and n.attrs.get('id') in ('ABCDEF1','CALL1','STAT1'):
            CHECK(n.attrs.get('class')=={'ABCDEF1':'message','CALL1':'call','STAT1':'status'}[n.attrs['id']],'client acknowledged '+n.attrs['id']+' with class '+str(n.attrs.get('class')))
        elif tag=='receipt' and n.attrs.get('type')=='read':
            lst=n.child('list')
            ids=[n.attrs['id']]+([i.attrs['id'] for i in lst.content] if lst is not None else [])
            CHECK(str(n.attrs.get('to'))=='777@lid' and 'ABCDEF1' in ids and 'DOC1' in ids and 't' in n.attrs,'read receipt covers the incoming messages: '+repr(ids))
        elif tag=='receipt' and n.attrs.get('type') in (None,'inactive','sender'):
            CHECK(n.attrs.get('type') is None or n.attrs.get('type')=='sender','delivery receipt is a normal one, not "inactive": '+str(n.attrs.get('type')))
        elif tag=='receipt':
            CHECK(n.attrs.get('id')=='ABCDEF1' and str(n.attrs.get('to'))=='777@lid','delivery receipt for incoming message: '+repr(n))
        elif tag=='iq' and xmlns=='usync':
            us=n.child('usync'); users=[u.attrs['jid'] for u in us.child('list').content]
            lst=[]
            for u in users:
                devs=[0] if u.user in ('777','15550001111') else ownlid_devices
                lst.append(Node('user',{'jid':J(u.user,u.server)},[Node('devices',{},[Node('device-list',{},[Node('device',{'id':str(d)}) for d in devs])])]))
            await send(Node('iq',{'from':SRV,'type':'result','id':n.attrs['id']},[Node('usync',{},[Node('list',{},lst)])]))
        elif tag=='iq' and xmlns=='encrypt' and t=='get' and n.child('key'):
            res=[]
            for u in n.child('key').content:
                jid=u.attrs['jid']; st,pk,spk,sig=bob_for(str(jid))
                idraw=st.getIdentityKeyPair().getPublicKey().serialize()[1:]
                res.append(Node('user',{'jid':jid},[Node('registration',{},st.getLocalRegistrationId().to_bytes(4,'big')),
                    Node('identity',{},idraw),Node('key',{},[Node('id',{},(5).to_bytes(3,'big')),Node('value',{},pk.getPublicKey().serialize()[1:])]),
                    Node('skey',{},[Node('id',{},(9).to_bytes(3,'big')),Node('value',{},spk.getPublicKey().serialize()[1:]),Node('signature',{},sig)])]))
            await send(Node('iq',{'from':SRV,'type':'result','id':n.attrs['id']},[Node('list',{},res)]))
        elif tag=='message' and str(n.attrs['to'])=='15550001111@s.whatsapp.net':
            parts=n.child('participants').content
            jids=sorted(str(p.attrs['jid']) for p in parts)
            CHECK(jids==['15550001111@s.whatsapp.net','15551234567@s.whatsapp.net'],'PN-addressed send fans out to peer + own primary: '+str(jids))
            for p in parts:
                jid=str(p.attrs['jid']); st=bob_for(jid)[0]; enc=p.child('enc')
                pt=unpad(SessionCipher(st,st,st,st,'client',1).decryptPkmsg(PreKeyWhisperMessage(serialized=enc.content)))
                if jid.startswith('15550001111'):
                    CHECK(pb_get(pb_parse(pt),1)==b'hello pn','PN peer decrypted our text')
                    reply=SessionCipher(st,st,st,st,'client',1).encrypt(padmsg(pb_w((1,b'pn reply from lid address'))))
                    CHECK(reply.getType()==2,'peer reply is a plain whisper message')
                    pn_reply=reply.serialize()
            await send(Node('ack',{'class':'message','id':n.attrs['id'],'t':str(int(time.time()))}))
            await asyncio.sleep(0.3)
            await send(Node('message',{'from':J('999','lid',0,0),'id':'PNREPLY1','t':str(int(time.time())),'notify':'PN Peer','type':'text','sender_pn':J('15550001111','s.whatsapp.net')},[Node('enc',{'v':'2','type':'msg'},pn_reply)]))
        elif tag=='iq' and xmlns=='w:m':
            await send(Node('iq',{'from':SRV,'type':'result','id':n.attrs['id']},[Node('media_conn',{'auth':'AUTH+/=1','ttl':'300','auth_ttl':'3600','max_buckets':'12'},[Node('host',{'hostname':'media-xyz.cdn.whatsapp.net'})])]))
        elif tag=='message':
            is_media=n.attrs['type']=='media'
            CHECK(str(n.attrs['to'])=='777@lid' and n.attrs['type'] in ('text','media'),'outgoing message addressing: '+repr({k:str(v) for k,v in n.attrs.items()}))
            parts=n.child('participants').content
            seen=set(); sent_image=None; sent_audio=None; sent_video=None; sent_doc=None
            for p in parts:
                jid=str(p.attrs['jid']); enc=p.child('enc'); seen.add(jid)
                peer=jid.startswith('777@')
                if peer:
                    st=alice
                    cipher=SessionCipher(st,st,st,st,'client',1)
                else:
                    st=bob_for(jid)[0]; cipher=SessionCipher(st,st,st,st,'client',1)
                if enc.attrs['type']=='pkmsg': raw=cipher.decryptPkmsg(PreKeyWhisperMessage(serialized=enc.content))
                else: raw=cipher.decryptMsg(WhisperMessage(serialized=enc.content))
                f=pb_parse(unpad(raw))
                if not peer:
                    dsm=pb_parse(pb_get(f,31)); CHECK(pb_get(dsm,1)==b'777@lid','own other device got a DeviceSentMessage: '+jid); f=pb_parse(pb_get(dsm,2))
                if is_media and pb_get(f,7) is not None:
                    CHECK(enc.attrs.get('mediatype')=='document','document enc carries mediatype=document ('+jid+')')
                    if peer: sent_doc=pb_parse(pb_get(f,7))
                elif is_media and pb_get(f,9) is not None:
                    CHECK(enc.attrs.get('mediatype')=='video','video enc carries mediatype=video ('+jid+')')
                    if peer: sent_video=pb_parse(pb_get(f,9))
                elif is_media and pb_get(f,8) is not None:
                    CHECK(enc.attrs.get('mediatype')=='ptt','voice note enc carries mediatype=ptt ('+jid+')')
                    if peer: sent_audio=pb_parse(pb_get(f,8))
                elif is_media:
                    CHECK(enc.attrs.get('mediatype')=='image','enc carries mediatype=image ('+jid+')')
                    im=pb_parse(pb_get(f,3))
                    if peer: sent_image=im
                else:
                    if peer: CHECK(pb_get(f,1)==b'reply from the java client','peer device decrypted our reply over the existing session')
            CHECK(seen=={'777@lid','99887766@lid'},'participants are exactly peer + own primary (not this device): '+str(seen))
            if n.child('device-identity') is not None: L('device-identity present')
            await send(Node('ack',{'class':'message','id':n.attrs['id'],'t':str(int(time.time()))}))
            if sent_image is not None:
                dpath=pb_get(sent_image,11).decode(); mk=pb_get(sent_image,8)
                plain=media_dec(mk,BLOBS[dpath])
                CHECK(plain==open('/tmp/test_img.jpg','rb').read(),'server downloaded + decrypted the image the client uploaded ('+str(len(plain))+' bytes)')
                CHECK(_hl.sha256(plain).digest()==pb_get(sent_image,4) and _hl.sha256(BLOBS[dpath]).digest()==pb_get(sent_image,9),'image hashes in the message are right')
                CHECK(pb_get(sent_image,3)==b'my caption' and pb_get(sent_image,16)==b'THUMB','caption and thumbnail carried')
                up=BLOBS['last_upload_path']; CHECK(up.startswith('/mms/image/') and 'auth=AUTH%2B%2F%3D1' in up,'upload URL shape: '+up[:70])
                # now deliver an incoming image
                pl=os.urandom(31337); open('/tmp/incoming_img_plain.bin','wb').write(pl)
                mk2,blob=media_enc(pl); BLOBS['/o1/v/in1?ccb=1']=blob
                imsg=pb_w((3,pb_w((1,b'https://mmg.whatsapp.net/o1/v/in1?ccb=1'),(2,b'image/jpeg'),(3,b'see this'),(4,_hl.sha256(pl).digest()),(5,len(pl)),(6,480),(7,640),(8,mk2),(9,_hl.sha256(blob).digest()),(11,b'/o1/v/in1?ccb=1'),(12,int(time.time())),(16,b'TH'))))
                ctm=SessionCipher(alice,alice,alice,alice,'client',1).encrypt(padmsg(imsg))
                await send(Node('message',{'from':J('777','lid',0,0),'id':'IMG1','t':str(int(time.time())),'notify':'Python Peer','type':'media'},[Node('enc',{'v':'2','type':'msg','mediatype':'image'},ctm.serialize())]))
                pl2=os.urandom(5000); open('/tmp/vo_plain.bin','wb').write(pl2); mk3,blob3=media_enc(pl2); BLOBS['/o1/v/vo1?ccb=1']=blob3
                inner=pb_w((3,pb_w((2,b'image/jpeg'),(4,_hl.sha256(pl2).digest()),(5,len(pl2)),(8,mk3),(9,_hl.sha256(blob3).digest()),(11,b'/o1/v/vo1?ccb=1'),(16,b'TH'),(25,1))))
                vmsg=pb_w((55,pb_w((1,inner))))
                ctv=SessionCipher(alice,alice,alice,alice,'client',1).encrypt(padmsg(vmsg))
                await send(Node('message',{'from':J('777','lid',0,0),'id':'VO1','t':str(int(time.time())),'notify':'Python Peer','type':'media'},[Node('enc',{'v':'2','type':'msg','mediatype':'image'},ctv.serialize())]))
            elif sent_video is not None:
                dpath=pb_get(sent_video,13).decode(); mk=pb_get(sent_video,6)
                plain=media_dec(mk,BLOBS[dpath],b'WhatsApp Video Keys')
                CHECK(plain==open('/tmp/test_vid.mp4','rb').read(),'server downloaded + decrypted the video ('+str(len(plain))+' bytes)')
                CHECK(pb_get(sent_video,2)==b'video/mp4' and pb_get(sent_video,5)==2 and pb_get(sent_video,10)==320 and pb_get(sent_video,9)==240 and pb_get(sent_video,7)==b'vid caption' and pb_get(sent_video,16)==b'VTH','video fields: mime/seconds/size/caption/thumb')
                CHECK(_hl.sha256(plain).digest()==pb_get(sent_video,3) and _hl.sha256(BLOBS[dpath]).digest()==pb_get(sent_video,11),'video hashes are right')
                _iv,_ck,_mk=_mkeys(mk,b'WhatsApp Video Keys'); CHECK(pb_get(sent_video,18)==ref_sidecar(_iv,_mk,BLOBS[dpath]),'video streamingSidecar matches the reference algorithm')
                CHECK(BLOBS['last_upload_path'].startswith('/mms/video/'),'video upload path: '+BLOBS['last_upload_path'][:30])
                pl=open('/tmp/test_vid.mp4','rb').read(); mk5,blob5=media_enc(pl,b'WhatsApp Video Keys'); BLOBS['/o1/v/vid1?ccb=1']=blob5
                vm=pb_w((9,pb_w((1,b'https://mmg.whatsapp.net/o1/v/vid1?ccb=1'),(2,b'video/mp4'),(3,_hl.sha256(pl).digest()),(4,len(pl)),(5,2),(6,mk5),(7,b'incoming vid'),(9,240),(10,320),(11,_hl.sha256(blob5).digest()),(13,b'/o1/v/vid1?ccb=1'),(14,int(time.time())),(16,b'INTH'))))
                ctv2=SessionCipher(alice,alice,alice,alice,'client',1).encrypt(padmsg(vm))
                await send(Node('message',{'from':J('777','lid',0,0),'id':'VID1','t':str(int(time.time())),'notify':'Python Peer','type':'media'},[Node('enc',{'v':'2','type':'msg','mediatype':'video'},ctv2.serialize())]))
            elif sent_doc is not None:
                dpath=pb_get(sent_doc,10).decode(); mk=pb_get(sent_doc,7)
                plain=media_dec(mk,BLOBS[dpath],b'WhatsApp Document Keys')
                CHECK(plain==open('/tmp/test_doc.pdf','rb').read(),'server downloaded + decrypted the document ('+str(len(plain))+' bytes)')
                CHECK(_hl.sha256(plain).digest()==pb_get(sent_doc,4) and _hl.sha256(BLOBS[dpath]).digest()==pb_get(sent_doc,9),'document hashes are right')
                CHECK(pb_get(sent_doc,2)==b'application/pdf' and pb_get(sent_doc,5)==len(plain),'document mime + length')
                CHECK(pb_get(sent_doc,8).decode('utf-8')==u'\u062a\u0642\u0631\u064a\u0631 2026.pdf' and pb_get(sent_doc,3)==pb_get(sent_doc,8),'document fileName/title carry the Arabic name intact')
                CHECK(pb_get(sent_doc,20)==b'doc caption','document caption is field 20')
                CHECK(BLOBS['last_upload_path'].startswith('/mms/document/'),'document upload path: '+BLOBS['last_upload_path'][:30])
                # incoming 1: documentWithCaptionMessage wrapper, hostile file name
                pl=open('/tmp/test_app.apk','rb').read(); mk6,blob6=media_enc(pl,b'WhatsApp Document Keys'); BLOBS['/o1/v/doc1?ccb=1']=blob6
                dm=pb_w((1,b'https://mmg.whatsapp.net/o1/v/doc1?ccb=1'),(2,b'application/vnd.android.package-archive'),(3,b'evil'),(4,_hl.sha256(pl).digest()),(5,len(pl)),(7,mk6),(8,b'../../evil.apk'),(9,_hl.sha256(blob6).digest()),(10,b'/o1/v/doc1?ccb=1'),(11,int(time.time())),(20,b'see attached'))
                wrapped=pb_w((53,pb_w((1,pb_w((7,dm))))))
                ctd=SessionCipher(alice,alice,alice,alice,'client',1).encrypt(padmsg(wrapped))
                await send(Node('message',{'from':J('777','lid',0,0),'id':'DOC1','t':str(int(time.time())),'notify':'Python Peer','type':'media'},[Node('enc',{'v':'2','type':'msg','mediatype':'document'},ctd.serialize())]))
            elif sent_audio is not None:
                dpath=pb_get(sent_audio,9).decode(); mk=pb_get(sent_audio,7)
                plain=media_dec(mk,BLOBS[dpath],b'WhatsApp Audio Keys')
                CHECK(plain==open('/tmp/test_voice.ogg','rb').read(),'server downloaded + decrypted the voice note ('+str(len(plain))+' bytes)')
                CHECK(pb_get(sent_audio,2)==b'audio/ogg; codecs=opus' and pb_get(sent_audio,6)==1 and pb_get(sent_audio,5)==7 and len(pb_get(sent_audio,19))==64,'audio fields: mime/ptt/seconds/waveform')
                CHECK(_hl.sha256(plain).digest()==pb_get(sent_audio,3) and _hl.sha256(BLOBS[dpath]).digest()==pb_get(sent_audio,8),'audio hashes are right')
                CHECK(BLOBS['last_upload_path'].startswith('/mms/audio/'),'audio upload path: '+BLOBS['last_upload_path'][:30])
                pl=open('/tmp/a_java.ogg','rb').read(); mk4,blob4=media_enc(pl,b'WhatsApp Audio Keys'); BLOBS['/o1/v/aud1?ccb=1']=blob4
                am=pb_w((8,pb_w((1,b'https://mmg.whatsapp.net/o1/v/aud1?ccb=1'),(2,b'audio/ogg; codecs=opus'),(3,_hl.sha256(pl).digest()),(4,len(pl)),(5,4),(6,1),(7,mk4),(8,_hl.sha256(blob4).digest()),(9,b'/o1/v/aud1?ccb=1'),(10,int(time.time())),(19,bytes(range(64))))))
                cta=SessionCipher(alice,alice,alice,alice,'client',1).encrypt(padmsg(am))
                await send(Node('message',{'from':J('777','lid',0,0),'id':'AUD1','t':str(int(time.time())),'notify':'Python Peer','type':'media'},[Node('enc',{'v':'2','type':'msg','mediatype':'ptt'},cta.serialize())]))
            else:
                await asyncio.sleep(0.2)
                await send(Node('receipt',{'from':J('777','lid',0,0),'id':n.attrs['id'],'t':str(int(time.time()))}))
                await asyncio.sleep(0.2)
                await send(Node('receipt',{'from':J('777','lid',0,0),'id':n.attrs['id'],'type':'read','t':str(int(time.time()))}))

async def main():
    async with websockets.serve(handler,'127.0.0.1',18081,max_size=None):
        L('listening'); await asyncio.sleep(120)
if __name__=='__main__': asyncio.run(main())
