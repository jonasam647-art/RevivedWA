import subprocess, os, random, sys
from PIL import Image, ImageDraw, ImageFilter
J='/usr/lib/jvm/java-8-openjdk-amd64/bin/java'
def sample(w,h,seed,alpha=False,palette=False):
    random.seed(seed)
    im=Image.new('RGBA',(w,h),(random.randrange(256),random.randrange(256),random.randrange(256),255 if not alpha else 0))
    d=ImageDraw.Draw(im)
    for _ in range(25):
        x0,y0=random.randrange(w),random.randrange(h); x1,y1=x0+random.randrange(5,w//2+6),y0+random.randrange(5,h//2+6)
        col=tuple(random.randrange(256) for _ in range(3))+((random.choice([0,60,128,255]) if alpha else 255),)
        (d.ellipse if random.random()<.5 else d.rectangle)([x0,y0,x1,y1],fill=col)
    if not palette:
        im=im.filter(ImageFilter.GaussianBlur(0.8))
        px=im.load()
        for _ in range(w*h//20):
            x,y=random.randrange(w),random.randrange(h); px[x,y]=tuple(random.randrange(256) for _ in range(3))+(px[x,y][3],)
    return im
emo=Image.open('../assets/emoji/emoji_5.png').convert('RGBA')
bad=0;n=0
def run(webp,ref_rgba,label):
    global bad,n
    n+=1
    r=subprocess.run([J,'-cp','../build/jvm','WebpFull',webp,'/tmp/f.rgba'],capture_output=True,text=True)
    if r.returncode!=0:
        bad+=1; print('CRASH',label,r.stderr[-300:]); return
    got=open('/tmp/f.rgba','rb').read()
    if got!=ref_rgba:
        bad+=1; diff=sum(1 for a,b in zip(got,ref_rgba) if a!=b) if len(got)==len(ref_rgba) else -1
        print('MISMATCH',label,'differing bytes',diff,'of',len(ref_rgba))
def dw(webp):
    subprocess.run(['dwebp','-quiet','-nodither','-pam',webp,'-o','/tmp/f.pam'],check=True)
    data=open('/tmp/f.pam','rb').read(); i=data.index(b'ENDHDR\n')+7; return data[i:]
cases=[('s1',sample(64,64,1,True)),('s2',sample(201,137,2,True)),('s3',sample(300,300,3,False)),('s4',sample(33,17,4,True)),('s5',sample(1,1,5,True)),('pal',sample(120,90,6,False,True)),('pal2',sample(77,41,7,True,True)),('emo',emo.crop((0,0,320,240))),('emo_a',emo.crop((40,80,500,400)))]
# the alpha channel of fully transparent pixels: cwebp -exact keeps colour, default zeroes it; dwebp output decides what we compare against
for name,im in cases:
    im.save('/tmp/c.png')
    for opts in (['-lossless'],['-lossless','-z','0'],['-lossless','-z','9','-exact'],['-lossless','-q','100','-m','6'],['-q','60'],['-q','90','-alpha_q','100'],['-q','50','-alpha_q','30','-alpha_filter','best'],['-q','70','-alpha_method','0'],['-q','70','-alpha_filter','fast'],['-q','75','-exact']):
        if subprocess.run(['cwebp','-quiet']+opts+['/tmp/c.png','-o','/tmp/c.webp'],capture_output=True).returncode!=0: continue
        run('/tmp/c.webp',dw('/tmp/c.webp'),name+' '+' '.join(opts))
# animated: first frame (canvas)
frames=[sample(160,120,20+i,True) for i in range(3)]
for lossless in (True,False):
    frames[0].save('/tmp/a.webp',save_all=True,append_images=frames[1:],duration=100,loop=0,lossless=lossless,quality=70)
    # reference: first frame decoded by PIL
    ref=Image.open('/tmp/a.webp'); ref.seek(0); r=ref.convert('RGBA').tobytes()
    run('/tmp/a.webp',r,'animated lossless=%s'%lossless)
print('cases',n,'bad',bad)
