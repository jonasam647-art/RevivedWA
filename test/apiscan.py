import struct,sys
d=open('build/apk/classes.dex','rb').read()
def u32(o): return struct.unpack_from('<I',d,o)[0]
so=u32(0x3C); to=u32(0x44); ms,mo=u32(0x58),u32(0x5C); fs,fo=u32(0x50),u32(0x54)
def mutf(off):
    while d[off]&0x80: off+=1
    off+=1; e=d.index(b'\0',off); return d[off:e].decode('utf8','replace')
def string(i): return mutf(u32(so+4*i))
def tname(i): return string(u32(to+4*i))
out=set()
for i in range(ms):
    c,p,n=struct.unpack_from('<HHI',d,mo+8*i); cn=tname(c)
    if cn.startswith(('Ljava/','Ljavax/','Landroid/')): out.add(cn[1:-1].replace('/','.')+'.'+string(n))
for x in sorted(out): print(x)
