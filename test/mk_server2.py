s=open('fakeserver_base.py').read()
a=s.index("    else:\n        L('login payload")
b=s.index("async def main():")
new='''    else:
        L('login payload: username',pb_get(cp,1),'device',pb_get(cp,18))
        await send(Node('success',{'t':str(int(time.time())),'lid':J('99887766','lid',0,7)}))
        await stage2(read,send)

'''
s=s[:a]+new+s[b:]
stage2=open('stage2_part.py').read()
s=s.replace("async def main():",stage2+"\nasync def main():",1)
open('fakeserver2.py','w').write(s)
