"""Sender-key interop: our Java GroupCipher against python-axolotl (a libsignal port)."""
import subprocess, os
os.environ['PROTOCOL_BUFFERS_PYTHON_IMPLEMENTATION']='python'
from axolotl.groups.groupcipher import GroupCipher
from axolotl.groups.groupsessionbuilder import GroupSessionBuilder
from axolotl.groups.senderkeyname import SenderKeyName
from axolotl.groups.state.senderkeyrecord import SenderKeyRecord
from axolotl.protocol.senderkeydistributionmessage import SenderKeyDistributionMessage
from axolotl.protocol.senderkeymessage import SenderKeyMessage
from axolotl.axolotladdress import AxolotlAddress
J='/usr/lib/jvm/java-8-openjdk-amd64/bin/java'
def java(*a): return subprocess.check_output([J,'-cp','../build/jvm','GroupTool',*a],text=True).split('\n')[:-1]
class Store:
    def __init__(s): s.d={}
    def storeSenderKey(s,name,rec): s.d[name.serialize()]=rec
    def loadSenderKey(s,name): return s.d.setdefault(name.serialize(), SenderKeyRecord())
fails=0
def check(c,m):
    global fails
    print(('ok   ' if c else 'FAIL ')+m)
    if not c: fails+=1
name=SenderKeyName('123@g.us', AxolotlAddress('555',1))

# 1. Java encrypts, python decrypts (in order, then out of order)
out=java('enc','6')
skdm=bytes.fromhex(out[0]); cts=[bytes.fromhex(x) for x in out[1:]]
st=Store(); GroupSessionBuilder(st).process(name, SenderKeyDistributionMessage(serialized=skdm))
gc=GroupCipher(st,name)
got=[gc.decrypt(cts[i]).decode() for i in (0,1)]
check(got==['java message 0','java message 1'],'python decrypts Java messages 0,1: %r'%got)
got=[gc.decrypt(cts[i]).decode() for i in (5,3,2,4)]
check(got==['java message 5','java message 3','java message 2','java message 4'],'python decrypts Java messages out of order: %r'%got)

# 2. python encrypts, Java decrypts (in order and out of order, with a duplicate and a tampered one)
st2=Store(); b=GroupSessionBuilder(st2); skm=b.create(name)
gc2=GroupCipher(st2,name)
pc=[gc2.encrypt(('py message %d'%i).encode()) for i in range(5)]
cts=[bytes(c.serialize()).hex() if hasattr(c,'serialize') else bytes(c).hex() for c in pc]
res=java('dec', bytes(skm.serialize()).hex(), cts[0], cts[1], cts[4], cts[2], cts[2], cts[3])
check(res[:4]==['py message 0','py message 1','py message 4','py message 2'],'Java decrypts python messages incl. skipped ahead: %r'%res[:4])
check(res[4].startswith('ERR:') and 'duplicate' in res[4],'Java rejects a replayed message: %r'%res[4])
check(res[5]=='py message 3','Java still decrypts the skipped message later: %r'%res[5])
bad=bytearray.fromhex(cts[0]); bad[10]^=1
res=java('dec', bytes(skm.serialize()).hex(), bad.hex())
check(res[0].startswith('ERR:'),'Java rejects a tampered message: %r'%res[0])
print('FAILURES:',fails)
