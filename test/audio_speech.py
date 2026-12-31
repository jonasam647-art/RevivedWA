import subprocess, numpy as np, wave, os
exec(open('audio_test.py').read().split('# speech-like test signal')[0])
def corr(a,b):
    n=min(len(a),len(b)); a=a[:n]; b=b[:n]; best=0
    for lag in range(-400,401,2):
        x,y=(a[lag:],b[:n-lag]) if lag>=0 else (a[:n+lag],b[-lag:]); m=min(len(x),len(y)); best=max(best,np.corrcoef(x[:m],y[:m])[0,1])
    return best
sp,_=read_wav('/tmp/sp.wav')
def logspec_dist(a,b):
    n=min(len(a),len(b)); a=a[:n]; b=b[:n]; N=512; H=256; d=[]
    win=np.hanning(N)
    for i in range(0,n-N,H):
        A=np.log10(np.abs(np.fft.rfft(a[i:i+N]*win))+50); B=np.log10(np.abs(np.fft.rfft(b[i:i+N]*win))+50)
        d.append(np.sqrt(np.mean((A-B)**2)))
    return float(np.mean(d))
def snr(a,b):
    n=min(len(a),len(b)); a=a[:n]; b=b[:n]
    best=-99
    for lag in range(-200,201,2):
        x,y=(a[lag:],b[:n-lag]) if lag>=0 else (a[:n+lag],b[-lag:]); m=min(len(x),len(y)); x=x[:m]; y=y[:m]
        best=max(best,10*np.log10(np.sum(x**2)/np.sum((x-y)**2)))
    return best
# Java encoder (20 kbps / complexity 0 and 4)
for cx in (0,4):
    out=subprocess.check_output([J,'-Dgwa.opus.complexity=%d'%cx,'-cp',CP,'AudioTool','enc','/tmp/sp.wav','/tmp/sp_j.ogg'],text=True).strip().split(';')[0]
    java('dec','/tmp/sp_j.ogg','/tmp/sp_jd.wav'); d,_=read_wav('/tmp/sp_jd.wav')
    print('Concentus encoder (cx=%d, 20kbps): %s | size %d | corr %.3f | SNR %.1f dB | logspec dist %.3f'%(cx,out,os.path.getsize('/tmp/sp_j.ogg'),corr(sp,d),snr(sp,d),logspec_dist(sp,d)))
subprocess.check_call(['opusenc','--quiet','--bitrate','20','--speech','--downmix-mono','/tmp/sp.wav','/tmp/sp_o.opus'])
subprocess.check_call(['opusdec','--quiet','--rate','16000','/tmp/sp_o.opus','/tmp/sp_od.wav']); d,_=read_wav('/tmp/sp_od.wav')
print('libopus opusenc (20kbps)              : size %d | corr %.3f | SNR %.1f dB | logspec dist %.3f'%(os.path.getsize('/tmp/sp_o.opus'),corr(sp,d),snr(sp,d),logspec_dist(sp,d)))
