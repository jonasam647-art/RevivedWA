import re, subprocess, sys, glob, os
import xml.etree.ElementTree as ET
LIMIT=int(sys.argv[1]); classes_dir=sys.argv[2]
root=ET.parse('/home/claude/sdk/av.xml').getroot()
C={}
for c in root.findall('class'):
    d={'since':int(c.get('since','1')),'ext':None,'impl':[],'m':{},'f':{}}
    e=c.find('extends')
    if e is not None: d['ext']=e.get('name')
    d['impl']=[i.get('name') for i in c.findall('implements')]
    for m in c.findall('method'): d['m'][m.get('name')]=int(m.get('since',d['since']))
    for f in c.findall('field'): d['f'][f.get('name')]=int(f.get('since',d['since']))
    C[c.get('name')]=d
def find(cls,key,kind):
    seen=set(); st=[cls]
    while st:
        n=st.pop()
        if n in seen or n not in C: continue
        seen.add(n); d=C[n]
        if key in d[kind]: return d[kind][key]
        if d['ext']: st.append(d['ext'])
        st+=d['impl']
    return None
files=[f for f in glob.glob(classes_dir+'/**/*.class',recursive=True) if '/com/revivedwa/' in f and not any(x in f for x in ('/zx/','com/google/zxing','/concentus/'))]
if '--all' in sys.argv: files=glob.glob(classes_dir+'/**/*.class',recursive=True)
only=[a[7:] for a in sys.argv if a.startswith('--only=')]
if only: files=[f for f in files if any(o in f for o in only)]
hits={}
H={}
hx=re.compile(r'^(?:public |final |abstract |private |protected |static )*(?:class|interface) (\S+?)(?: extends ([^{]+?))?(?: implements ([^{]+?))?(?: \{|$)')
for f in files:
    out=subprocess.run(['/usr/lib/jvm/java-8-openjdk-amd64/bin/javap','-p',f],capture_output=True,text=True).stdout.split('\n')
    for line in out:
        m=hx.match(line.strip())
        if m:
            n=m.group(1).replace('.','/'); sup=[x.strip().replace('.','/') for x in (m.group(2) or '').split(',') if x.strip()]
            imp=[x.strip().replace('.','/') for x in (m.group(3) or '').split(',') if x.strip()]
            H[n]=sup+imp; break
def platform_owner(o):
    seen=set(); st=[o]
    while st:
        n=st.pop(0)
        if n in seen: continue
        seen.add(n)
        if n in C: return n
        st+=H.get(n,[])
    return None
rx=re.compile(r'= (Methodref|InterfaceMethodref|Fieldref|Class)\s+#[\d.#]+\s+// (.+)$')
for f in files:
    out=subprocess.run(['/usr/lib/jvm/java-8-openjdk-amd64/bin/javap','-v','-p',f],capture_output=True,text=True).stdout
    me=os.path.relpath(f,classes_dir)
    for line in out.split('\n'):
        m=rx.search(line)
        if not m: continue
        kind,ref=m.group(1),m.group(2).strip()
        if kind=='Class':
            cn=ref.strip('"').lstrip('[')
            if cn.startswith('L') and cn.endswith(';'): cn=cn[1:-1]
            if cn in C and C[cn]['since']>LIMIT: hits.setdefault(('class',cn,C[cn]['since']),set()).add(me)
            continue
        try: owner,rest=ref.split('.',1); name,desc=rest.split(':',1); name=name.strip('"')
        except ValueError: continue
        owner=owner.strip('"')
        if owner not in C:
            po=platform_owner(owner)
            if po is None: continue
            owner=po
        if kind=='Fieldref':
            s=find(owner,name,'f'); k='field'; key=name
        else:
            key=name+desc; s=find(owner,key,'m'); k='method'
        if s is None:
            if '--unknown' in sys.argv and owner.startswith(('android/','java/','javax/')): hits.setdefault(('UNRESOLVED',owner+'.'+key,0),set()).add(me)
            s=C[owner]['since'] if C[owner]['since']>LIMIT else None
        if s is not None and s>LIMIT: hits.setdefault((k,owner+'.'+key,s),set()).add(me)
for (k,n,s),fs in sorted(hits.items(),key=lambda x:(-x[0][2],x[0][1])):
    print('API %d  %s %s   <- %s'%(s,k,n,', '.join(sorted(x.replace('com/revivedwa/','') for x in fs)[:3])))
print('checked',len(files),'classes; hits',len(hits))
