"""Check our hand-written waE2E encoders/decoders against the real schema (compiled from whatsmeow's .proto)."""
import sys, subprocess, os
sys.path.insert(0,'/tmp/pbgen')
os.environ['PROTOCOL_BUFFERS_PYTHON_IMPLEMENTATION']='python'
from waE2E import WAWebProtobufsE2E_pb2 as E
J='/usr/lib/jvm/java-8-openjdk-amd64/bin/java'
def java(*a): return subprocess.run([J,'-cp','../build/jvm','ProtoTool',*a],capture_output=True,text=True,check=True).stdout.strip().split('\n')
fails=0
def check(c,m):
    global fails
    print(('ok   ' if c else 'FAIL ')+m)
    if not c: fails+=1
# 1. Java encodes, real schema parses
out=java('enc','sticker'); msg=E.Message(); msg.ParseFromString(bytes.fromhex(out[0])); s=msg.stickerMessage
key,sha,enc=[bytes.fromhex(x) for x in out[1].split()]
check(s.mimetype=='image/webp' and s.width==512 and s.height==512 and s.isAnimated and s.fileLength==12345,'sticker: mime/size/animated/length parse in the real schema')
check(s.mediaKey==key and s.fileSHA256==sha and s.fileEncSHA256==enc and s.directPath=='/v/t62/abc' and s.URL.startswith('https://'),'sticker: key/hashes/path/url in the right fields')
out=java('enc','document'); msg=E.Message(); msg.ParseFromString(bytes.fromhex(out[0])); d=msg.documentMessage
key,sha,enc=[bytes.fromhex(x) for x in out[1].split()]
check(d.mimetype=='application/pdf' and d.fileName=='r\u00e9sum\u00e9 \u062a\u0642\u0631\u064a\u0631.pdf' and d.title==d.fileName and d.pageCount==3 and d.caption=='hello doc','document: name/title/pages/caption parse in the real schema')
check(d.mediaKey==key and d.fileSHA256==sha and d.fileEncSHA256==enc and d.fileLength==12345,'document: key/hashes/length')
# 2. real schema encodes, Java parses
m=E.Message(); st=m.stickerMessage; st.URL='https://u'; st.fileSHA256=b'\x01'*32; st.fileEncSHA256=b'\x02'*32; st.mediaKey=b'\x03'*32; st.mimetype='image/webp'; st.height=512; st.width=512; st.directPath='/dp'; st.fileLength=999; st.isAnimated=True
r=java('dec',m.SerializeToString().hex())[0]
check('kind=sticker' in r and 'mime=image/webp' in r and 'w=512' in r and 'h=512' in r and 'len=999' in r and 'anim=true' in r and 'dp=/dp' in r,'Java decodes a sticker built by the real schema: '+r[:110])
# wrapped document with caption (what official apps send)
inner=E.Message(); dm=inner.documentMessage; dm.URL='https://d'; dm.mimetype='application/pdf'; dm.fileName='a.pdf'; dm.caption='cap'; dm.mediaKey=b'\x05'*32; dm.fileLength=77
outer=E.Message(); outer.documentWithCaptionMessage.message.CopyFrom(inner)
r=java('dec',outer.SerializeToString().hex())[0]
check('kind=document' in r and 'name=a.pdf' in r and 'cap=cap' in r and 'len=77' in r,'Java decodes documentWithCaptionMessage: '+r[:100])
# 3. replies
r=java('reply')[0]; msg=E.Message(); msg.ParseFromString(bytes.fromhex(r)); x=msg.extendedTextMessage
check(x.text=='my answer' and x.contextInfo.stanzaID=='ABC123' and x.contextInfo.participant=='15551234567@s.whatsapp.net' and x.contextInfo.quotedMessage.conversation=='the original','reply: text/stanzaID/participant/quoted text parse in the real schema')
m=E.Message(); e=m.extendedTextMessage; e.text='hi back'; e.contextInfo.stanzaID='Q1'; e.contextInfo.participant='222@lid'; e.contextInfo.quotedMessage.imageMessage.caption='sunset'
r=java('dec',m.SerializeToString().hex())[0]
check(r.startswith('reply=Q1|222@lid|Photo: sunset') and 'text=hi back' in r,'Java decodes a reply that quotes a photo: '+r[:80])
m=E.Message(); im=m.imageMessage; im.URL='https://x'; im.mimetype='image/jpeg'; im.caption='look'; im.contextInfo.stanzaID='Q2'; im.contextInfo.quotedMessage.conversation='what did you see?'
r=java('dec',m.SerializeToString().hex())[0]
check(r.startswith('reply=Q2|null|what did you see?') and 'kind=image' in r,'Java decodes a photo that is a reply: '+r[:80])
# 4. revoke
r=java('revoke')[0]; msg=E.Message(); msg.ParseFromString(bytes.fromhex(r)); pm=msg.protocolMessage
check(pm.type==E.ProtocolMessage.REVOKE and pm.key.ID=='TARGET1' and pm.key.fromMe and pm.key.remoteJID=='1203@g.us','revoke: parses as a REVOKE protocol message with the right key in the real schema')
m=E.Message(); m.protocolMessage.type=E.ProtocolMessage.REVOKE; m.protocolMessage.key.ID='GONE9'; m.protocolMessage.key.remoteJID='x@s.whatsapp.net'; m.protocolMessage.key.fromMe=False
r=java('dec',m.SerializeToString().hex())[0]
check('kind=revoke' in r,'Java recognises a revoke built by the real schema: '+r[:60])
print('FAILURES:',fails)
