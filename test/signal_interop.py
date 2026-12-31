import os, subprocess, sys, time
os.environ['PROTOCOL_BUFFERS_PYTHON_IMPLEMENTATION']='python'
from axolotl.sessionbuilder import SessionBuilder
from axolotl.sessioncipher import SessionCipher
from axolotl.ecc.curve import Curve
from axolotl.protocol.ciphertextmessage import CiphertextMessage
from axolotl.protocol.whispermessage import WhisperMessage
from axolotl.protocol.prekeywhispermessage import PreKeyWhisperMessage
from axolotl.state.prekeybundle import PreKeyBundle
from axolotl.tests.inmemoryaxolotlstore import InMemoryAxolotlStore
from axolotl.state.prekeyrecord import PreKeyRecord
from axolotl.state.signedprekeyrecord import SignedPreKeyRecord
from axolotl.ecc.djbec import DjbECPublicKey
from axolotl.identitykey import IdentityKey

JAVA='/usr/lib/jvm/java-8-openjdk-amd64/bin/java'
def start_peer():
    p=subprocess.Popen([JAVA,'-cp','../build/jvm:.','SignalPeer'],stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True,bufsize=1)
    def cmd(*a):
        p.stdin.write(' '.join(str(x) for x in a)+'\n'); p.stdin.flush()
        return p.stdout.readline().strip().split(' ')
    return p,cmd
def pub(raw32): return DjbECPublicKey(raw32)
def pairs(rid): return (rid,1)

def sc(store, rid): return SessionCipher(store,store,store,store,rid,1)

ok=0
def check(c,msg):
    global ok
    if not c: print('FAIL',msg); sys.exit(1)
    ok+=1

# ---------- Scenario 1: Java = Bob (receiver), Python = Alice
p,cmd=start_peer()
r=cmd('init'); assert r[0]=='IDENT',r
_,idpub,reg,spkid,spk,sig,opkid,opk=r
alice=InMemoryAxolotlStore()
bundle=PreKeyBundle(int(reg),1,int(opkid),pub(bytes.fromhex(opk)),int(spkid),pub(bytes.fromhex(spk)),bytes.fromhex(sig),IdentityKey(pub(bytes.fromhex(idpub))))
SessionBuilder(alice,alice,alice,alice,7,1).processPreKeyBundle(bundle)   # verifies Java's signature
check(True,'python verified java signed-prekey signature')
ac=sc(alice,7)
m1=ac.encrypt(b'hello from python alice')
check(m1.getType()==CiphertextMessage.PREKEY_TYPE,'first is prekey')
r=cmd('dec',3,m1.serialize().hex() if isinstance(m1.serialize(),bytes) else m1.serialize()); check(r[0]=='DEC' and bytes.fromhex(r[1])==b'hello from python alice','java decrypts pkmsg: '+str(r))
m2=ac.encrypt(b'second before reply')
check(m2.getType()==CiphertextMessage.PREKEY_TYPE,'still prekey before ack')
r=cmd('dec',3,m2.serialize().hex()); check(r[0]=='DEC' and bytes.fromhex(r[1])==b'second before reply','java decrypts 2nd pkmsg: '+str(r))
r=cmd('enc',b'java reply 1'.hex()); check(r[0]=='ENC' and r[1]=='2','java reply is msg')
pt=ac.decryptMsg(WhisperMessage(serialized=bytes.fromhex(r[2]))); check(pt==b'java reply 1','python decrypts java reply')
# ping-pong with ratchet steps
for i in range(4):
    m=ac.encrypt(b'py %d'%i); check(m.getType()==CiphertextMessage.WHISPER_TYPE,'whisper after ack')
    r=cmd('dec',2,m.serialize().hex()); check(r[0]=='DEC' and bytes.fromhex(r[1])==b'py %d'%i,'java dec %d %s'%(i,r))
    r=cmd('enc',(b'java %d'%i).hex()); check(ac.decryptMsg(WhisperMessage(serialized=bytes.fromhex(r[2])))==b'java %d'%i,'py dec java %d'%i)
# out of order: python sends 3, java gets them 3,1,2 order
ms=[ac.encrypt(b'ooo %d'%i) for i in range(3)]
for i in (2,0,1):
    r=cmd('dec',2,ms[i].serialize().hex()); check(r[0]=='DEC' and bytes.fromhex(r[1])==b'ooo %d'%i,'ooo %d %s'%(i,r))
# duplicate must be rejected
r=cmd('dec',2,ms[1].serialize().hex()); check(r[0]=='ERR','duplicate rejected: '+str(r))
# big message
big=os.urandom(5000); mb=ac.encrypt(big); r=cmd('dec',2,mb.serialize().hex()); check(bytes.fromhex(r[1])==big,'big msg')
p.stdin.close(); p.wait()
print('scenario 1 (java=Bob) ok')

# ---------- Scenario 2: Java = Alice (sender), Python = Bob
p,cmd=start_peer()
bob=InMemoryAxolotlStore()
bpk=Curve.generateKeyPair(); bspk=Curve.generateKeyPair()
bsig=Curve.calculateSignature(bob.getIdentityKeyPair().getPrivateKey(),bspk.getPublicKey().serialize())
bob.storePreKey(31337,PreKeyRecord(31337,bpk)); bob.storeSignedPreKey(22,SignedPreKeyRecord(22,int(time.time()*1000),bspk,bsig))
bid=bob.getIdentityKeyPair().getPublicKey().getPublicKey().getPublicKey() if hasattr(bob.getIdentityKeyPair().getPublicKey().getPublicKey(),'getPublicKey') else None
idraw=bob.getIdentityKeyPair().getPublicKey().serialize()[1:]
r=cmd('bundle',bob.getLocalRegistrationId(),idraw.hex(),22,bspk.getPublicKey().serialize()[1:].hex(),bsig.hex(),31337,bpk.getPublicKey().serialize()[1:].hex()); check(r[0]=='OK','java accepted python bundle: '+str(r))
bc=sc(bob,9)
r=cmd('enc',b'hello from java'.hex()); check(r[1]=='3','java first is pkmsg')
pt=bc.decryptPkmsg(PreKeyWhisperMessage(serialized=bytes.fromhex(r[2]))); check(pt==b'hello from java','python decrypts java pkmsg')
r=cmd('enc',b'again'.hex()); check(r[1]=='3','java still pkmsg until reply')
pt=bc.decryptPkmsg(PreKeyWhisperMessage(serialized=bytes.fromhex(r[2]))); check(pt==b'again','python decrypts 2nd pkmsg')
m=bc.encrypt(b'python reply'); check(m.getType()==CiphertextMessage.WHISPER_TYPE,'py reply whisper')
r=cmd('dec',2,m.serialize().hex()); check(r[0]=='DEC' and bytes.fromhex(r[1])==b'python reply','java dec py reply '+str(r))
r=cmd('enc',b'after ack'.hex()); check(r[1]=='2','java switches to msg after ack')
check(bc.decryptMsg(WhisperMessage(serialized=bytes.fromhex(r[2])))==b'after ack','py dec msg')
for i in range(3):
    m=bc.encrypt(b'p%d'%i); r=cmd('dec',2,m.serialize().hex()); check(bytes.fromhex(r[1])==b'p%d'%i,'pingpong py->java %d'%i)
    r=cmd('enc',(b'j%d'%i).hex()); check(bc.decryptMsg(WhisperMessage(serialized=bytes.fromhex(r[2])))==b'j%d'%i,'pingpong java->py %d'%i)
p.stdin.close(); p.wait()
print('scenario 2 (java=Alice) ok')
print('all',ok,'interop checks passed')
