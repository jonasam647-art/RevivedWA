import subprocess, numpy as np, wave, sys
exec(open('audio_test.py').read().split('# 1. Java encode')[0])
for br,cx in [(20000,4),(20000,0),(24000,0),(24000,2),(16000,0),(24000,5),(32000,0)]:
    out=subprocess.check_output([J,'-Dgwa.opus.bitrate=%d'%br,'-Dgwa.opus.complexity=%d'%cx,'-cp',CP,'AudioTool','enc','/tmp/a_in.wav','/tmp/a_t.ogg'],text=True).strip()
    java('dec','/tmp/a_t.ogg','/tmp/a_t.wav'); d,_=read_wav('/tmp/a_t.wav'); size=os.path.getsize('/tmp/a_t.ogg')
    print('bitrate',br,'complexity',cx,'->',out.split(';')[0],'| size',size,'B | corr',round(corr(sig,d),3))
