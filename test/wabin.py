import re, ast
src=open('/home/claude/ref/whatsmeow/binary/token/token.go').read()
def parse_list(s):
    out=[];i=0
    while i<len(s):
        if s[i]=='"':
            j=i+1
            while s[j]!='"':
                if s[j]=='\\': j+=1
                j+=1
            out.append(ast.literal_eval(s[i:j+1])); i=j+1
        else: i+=1
    return out
SINGLE=parse_list(re.search(r'SingleByteTokens = \[\.\.\.\]string\{(.*?)\}\n\tDoubleByteTokens',src,re.S).group(1))
DOUBLE=[parse_list(l.strip()) for l in re.search(r'DoubleByteTokens = \[\.\.\.\]\[\]string\{(.*?)\n\t\}\n\)',src,re.S).group(1).split('\n') if l.strip().startswith('{')]
class J:
    def __init__(s,user,server,agent=0,device=0): s.user,s.server,s.agent,s.device=user,server,agent,device
    def __str__(s):
        if not s.user: return s.server
        return s.user+('.%d'%s.agent if s.agent else '')+(':%d'%s.device if s.device else '')+'@'+s.server
class Node:
    def __init__(s,tag,attrs=None,content=None): s.tag,s.attrs,s.content=tag,attrs or {},content
    def child(s,t):
        for c in (s.content if isinstance(s.content,list) else []):
            if c.tag==t: return c
    def __repr__(s): return '<%s %s %r>'%(s.tag,{k:str(v) for k,v in s.attrs.items()},s.content if not isinstance(s.content,bytes) else '[%d bytes]'%len(s.content))
def _str(w,s):
    if s in SINGLE and s!='': w.append(SINGLE.index(s)); return
    for d,l in enumerate(DOUBLE):
        if s in l: w.append(236+d); w.append(l.index(s)); return
    if len(s)<=127 and all(c in '0123456789-.' for c in s): _packed(w,s,255); return
    if len(s)<=127 and all(c in '0123456789ABCDEF' for c in s): _packed(w,s,251); return
    b=s.encode(); _blen(w,len(b)); w.extend(b)
def _packed(w,s,t):
    def p(c):
        if t==255: return {'-':10,'.':11}.get(c, int(c) if c!='\0' else 15)
        return int(c,16) if c!='\0' else 15
    w.append(t); w.append((len(s)+1)//2 | (128 if len(s)%2 else 0))
    s2=s+('\0' if len(s)%2 else '')
    for i in range(0,len(s2),2): w.append((p(s2[i])<<4)|p(s2[i+1]))
def _blen(w,n):
    if n<256: w.append(252); w.append(n)
    elif n<1<<20: w.append(253); w.extend([(n>>16)&15,(n>>8)&255,n&255])
    else: w.append(254); w.extend(n.to_bytes(4,'big'))
def _lstart(w,n):
    if n==0: w.append(0)
    elif n<256: w.append(248); w.append(n)
    else: w.append(249); w.extend(n.to_bytes(2,'big'))
def _val(w,v):
    if v is None: w.append(0)
    elif isinstance(v,J):
        if v.device>0 or v.server in('hosted','hosted.lid'):
            w.append(247); w.append({'lid':1,'hosted':128,'hosted.lid':129}.get(v.server,v.agent)); w.append(v.device); _str(w,v.user)
        else:
            w.append(250)
            if not v.user: w.append(0)
            else: _str(w,v.user)
            _str(w,v.server)
    elif isinstance(v,str): _str(w,v)
    elif isinstance(v,int): _str(w,str(v))
    elif isinstance(v,bytes): _blen(w,len(v)); w.extend(v)
    elif isinstance(v,list):
        _lstart(w,len(v))
        for n in v: _node(w,n)
def _node(w,n):
    attrs={k:v for k,v in n.attrs.items() if v not in (None,'')}
    _lstart(w,2*len(attrs)+1+(1 if n.content is not None else 0)); _str(w,n.tag)
    for k,v in attrs.items(): _str(w,k); _val(w,v)
    if n.content is not None: _val(w,n.content)
def encode(n):
    w=bytearray([0]); _node(w,n); return bytes(w)
class R:
    def __init__(s,d): s.d=d; s.i=0
    def u8(s): v=s.d[s.i]; s.i+=1; return v
    def raw(s,n): v=s.d[s.i:s.i+n]; s.i+=n; return v
    def read(s,as_str):
        t=s.u8()
        if t==0: return None
        if t in(248,249): return s.rlist(t)
        if t==252: n=s.u8(); b=s.raw(n); return b.decode() if as_str else b
        if t==253: b3=s.raw(3); n=((b3[0]&15)<<16)|(b3[1]<<8)|b3[2]; b=s.raw(n); return b.decode() if as_str else b
        if 236<=t<=239: return DOUBLE[t-236][s.u8()]
        if t==250:
            u=s.read(True); sv=s.read(True); return J(u or '',sv)
        if t==247:
            a=s.u8(); d=s.u8(); u=s.read(True)
            return J(u,{1:'lid',128:'hosted',129:'hosted.lid'}.get(a,'s.whatsapp.net'),0 if a in(1,128,129) else a,d)
        if t in(255,251):
            st=s.u8(); out=''
            for _ in range(st&127):
                b=s.u8()
                for nib in (b>>4,b&15):
                    if t==255: out+='0123456789-.'[nib] if nib<12 else '\0'
                    else: out+='0123456789ABCDEF'[nib] if nib<16 else '\0'
            return out[:-1] if st>>7 else out
        return SINGLE[t]
    def rlist(s,t):
        n=s.u8() if t==248 else int.from_bytes(s.raw(2),'big')
        return [s.node() for _ in range(n)]
    def node(s):
        t=s.u8(); size=0 if t==0 else s.u8() if t==248 else int.from_bytes(s.raw(2),'big')
        tag=s.read(True); n=Node(tag)
        for _ in range((size-1)>>1):
            k=s.read(True); n.attrs[k]=s.read(True)
        if size%2==0: n.content=s.read(False)
        return n
def decode(b): return R(b).node()
