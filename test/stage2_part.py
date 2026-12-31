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
