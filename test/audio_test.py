import subprocess, wave, struct, math, os, random, numpy as np
J='/usr/lib/jvm/java-8-openjdk-amd64/bin/java'
CP='../build/jvm:../build/opus'
def java(*a): return subprocess.check_output([J,'-cp',CP,'AudioTool',*a],text=True).strip()
def write_wav(path,x,rate=16000):
    w=wave.open(path,'wb'); w.setnchannels(1); w.setsampwidth(2); w.setframerate(rate); w.writeframes(np.asarray(x,dtype='<i2').tobytes()); w.close()
def read_wav(path):
    w=wave.open(path,'rb'); n=w.getnframes(); d=np.frombuffer(w.readframes(n),dtype='<i2').astype(float); return d,w.getframerate()
# speech-like test signal: harmonic voice with changing pitch + syllable envelope, 4.3 s
rate=16000; t=np.arange(int(4.3*rate))/rate
f0=140+30*np.sin(2*np.pi*0.7*t); ph=2*np.pi*np.cumsum(f0)/rate
sig=sum(np.sin(k*ph)/k for k in range(1,12))*(0.5+0.5*np.sin(2*np.pi*3*t))**2
sig=sig/np.abs(sig).max()*12000
write_wav('/tmp/a_in.wav',sig)
def corr(a,b):
    n=min(len(a),len(b)); a=a[:n]; b=b[:n]
    best=0
    for lag in range(-400,401,1):
        if lag>=0: x,y=a[lag:],b[:n-lag]
        else: x,y=a[:n+lag],b[-lag:]
        m=min(len(x),len(y)); c=np.corrcoef(x[:m],y[:m])[0,1]; best=max(best,c)
    return best
# 1. Java encode -> official opusdec
print(java('enc','/tmp/a_in.wav','/tmp/a_java.ogg'))
info=subprocess.run(['opusinfo','/tmp/a_java.ogg'],capture_output=True,text=True); print([l for l in (info.stdout+info.stderr).split('\n') if 'Playback length' in l or 'ERROR' in l.upper() or 'WARN' in l.upper() or 'Channels' in l or 'Pre-skip' in l])
assert subprocess.run(['opusdec','--rate','16000','/tmp/a_java.ogg','/tmp/a_ref_dec.wav'],capture_output=True).returncode==0
ref,_=read_wav('/tmp/a_ref_dec.wav'); print('reference decoder length',len(ref)/16000,'s; correlation with source',round(corr(sig,ref),3))
# 2. Java decode of Java-encoded
print(java('dec','/tmp/a_java.ogg','/tmp/a_jdec.wav'))
jd,r=read_wav('/tmp/a_jdec.wav'); print('java decoder length',len(jd)/16000,'s; corr vs source',round(corr(sig,jd),3),'; corr vs reference decode',round(corr(ref,jd),4))
# 3. official opusenc file -> Java decode
subprocess.check_call(['opusenc','--quiet','--bitrate','24','--speech','/tmp/a_in.wav','/tmp/a_ref.opus'])
print(java('dec','/tmp/a_ref.opus','/tmp/a_jdec2.wav'))
jd2,_=read_wav('/tmp/a_jdec2.wav'); print('opusenc->java: length',len(jd2)/16000,'s; corr vs source',round(corr(sig,jd2),3))
assert corr(sig,jd)>0.9 and corr(sig,jd2)>0.9 and corr(sig,ref)>0.9 and abs(len(ref)-len(sig))<800
print('AUDIO INTEROP OK')
