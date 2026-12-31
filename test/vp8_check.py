import subprocess, os, sys, random
from PIL import Image, ImageDraw, ImageFilter
J='/usr/lib/jvm/java-8-openjdk-amd64/bin/java'
random.seed(7)
def sample(w,h,seed):
    random.seed(seed)
    im=Image.new('RGB',(w,h),(random.randrange(256),random.randrange(256),random.randrange(256)))
    d=ImageDraw.Draw(im)
    for _ in range(25):
        x0,y0=random.randrange(w),random.randrange(h)
        x1,y1=x0+random.randrange(5,w//2+6),y0+random.randrange(5,h//2+6)
        col=tuple(random.randrange(256) for _ in range(3))
        (d.ellipse if random.random()<.5 else d.rectangle)([x0,y0,x1,y1],fill=col)
    for _ in range(300):
        x,y=random.randrange(w),random.randrange(h); d.point((x,y),fill=tuple(random.randrange(256) for _ in range(3)))
    return im.filter(ImageFilter.GaussianBlur(0.7))
emo=Image.open('../assets/emoji/emoji_3.png').convert('RGBA'); bg=Image.new('RGBA',emo.size,(120,160,200,255)); bg.alpha_composite(emo); emo=bg.convert('RGB')
cases=[]
for (w,h,seed) in [(64,64,1),(201,137,2),(512,512,3),(33,17,4),(16,16,5),(1,1,6),(300,3,7),(2,200,8)]:
    cases.append(('syn%dx%d'%(w,h),sample(w,h,seed)))
cases.append(('emoji',emo.crop((0,0,320,320)))); cases.append(('emoji2',emo.crop((10,20,630,500))))
opts=[[],['-q','10'],['-q','95'],['-q','50','-sns','100','-segments','4'],['-q','60','-nostrong'],['-q','40','-f','80','-sharpness','5'],['-q','70','-partitions','3'],['-q','30','-f','0'],['-q','50','-sharpness','7','-strong'],['-q','80','-m','6','-segments','1']]
bad=0; n=0
for name,im in cases:
    im.save('/tmp/v.png')
    for o in opts:
        cmd=['cwebp','-quiet','-lossless' if False else '-q','75']+o+['/tmp/v.png','-o','/tmp/v.webp']
        # later -q overrides the default one
        if subprocess.run(cmd,capture_output=True).returncode!=0: continue
        for fancy in ('0','1'):
            subprocess.run(['dwebp','-quiet','-nodither']+(['-nofancy'] if fancy=='0' else [])+['-pam','/tmp/v.webp','-o','/tmp/v.pam'],check=True)
            data=open('/tmp/v.pam','rb').read(); i=data.index(b'ENDHDR\n')+7; ref=data[i:]
            subprocess.run([J,'-cp','../build/jvm','WebpTool','vp8','/tmp/v.webp','/tmp/v.rgba',fancy],check=True,capture_output=True)
            got=open('/tmp/v.rgba','rb').read()
            n+=1
            if got[:len(ref)]!=ref or len(got)!=len(ref):
                bad+=1
                diff=sum(1 for a,b in zip(got,ref) if a!=b) if len(got)==len(ref) else -1
                print('MISMATCH',name,o,'fancy' if fancy=='1' else 'nofancy','differing bytes:',diff,'of',len(ref))
print('cases',n,'mismatches',bad)
