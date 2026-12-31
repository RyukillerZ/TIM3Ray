"""What idle app connections cost on the way to the server, for several timer settings of the core. Research.

usage: core-lab.py <minutes> <client xray> <server xray> (root: it reads packets from lo)"""
import json,subprocess,socket,threading,time,random,struct,collections,sys
MIN=float(sys.argv[1]); N=12; U='11111111-2222-3333-4444-555555555555'
# name: client keepalive sockopt, client connIdle, server connIdle
V={'A sekarang':(None,300,300),'F isyarat 150s':(150,300,300),'B tiada isyarat':(-1,300,300),'G isyarat 5 min, telefon 30 min':(300,1800,300),'H tiada isyarat, server 30 min':(-1,300,1800)}
random.seed(7); t0=time.time(); procs=[]; conns=collections.Counter(); P={}
def push():
    s=socket.create_server(('127.0.0.1',9100),backlog=500)
    keep=[]
    while True: c,_=s.accept(); keep.append(c)
threading.Thread(target=push,daemon=True).start()
def app(name,port,start):
    time.sleep(start)
    while True:
        try:
            c=socket.create_connection(('127.0.0.1',port)); c.sendall(b'\5\1\0'); c.recv(2)
            c.sendall(b'\5\1\0\1'+socket.inet_aton('127.0.0.1')+struct.pack('>H',9100)); c.recv(10); c.sendall(b'hello'*20)
            conns[name]+=1; c.recv(1)
        except OSError: pass
        c.close(); time.sleep(2)
for i,(n,(ka,ci,si)) in enumerate(V.items()):
    sp,cp=9001+i,10801+i; P[sp]=n
    pol=lambda k,l:{"levels":{k:{"handshake":4,"connIdle":l,"uplinkOnly":1,"downlinkOnly":1}}}
    srv={"log":{"loglevel":"error"},"policy":pol("0",si),"inbounds":[{"port":sp,"listen":"127.0.0.1","protocol":"vless","settings":{"clients":[{"id":U}],"decryption":"none"},"streamSettings":{"network":"httpupgrade","httpupgradeSettings":{"path":"/x"}}}],"outbounds":[{"protocol":"freedom","streamSettings":{"sockopt":{"tcpKeepAliveIdle":-1}}}]}
    ss={"network":"httpupgrade","httpupgradeSettings":{"path":"/x","host":"a.test"}}
    if ka: ss["sockopt"]={"tcpKeepAliveIdle":ka, **({"tcpKeepAliveInterval":ka} if ka>0 else {})}
    cl={"log":{"loglevel":"error"},"policy":pol("8",ci),"inbounds":[{"port":cp,"listen":"127.0.0.1","protocol":"socks","settings":{"udp":True,"userLevel":8}}],"outbounds":[{"protocol":"vless","settings":{"vnext":[{"address":"127.0.0.1","port":sp,"users":[{"id":U,"encryption":"none","level":8}]}]},"streamSettings":ss}]}
    for k,j in (('s',srv),('c',cl)):
        f=f'{k}{i}.json'; json.dump(j,open(f,'w')); procs.append(subprocess.Popen([(sys.argv[2] if k=='c' else sys.argv[3]),'run','-c',f],stdout=open(f'{k}{i}.log','w'),stderr=subprocess.STDOUT))
time.sleep(3)
raw=socket.socket(socket.AF_PACKET,socket.SOCK_RAW,socket.htons(3)); raw.bind(('lo',0)); raw.settimeout(1)
pk=collections.defaultdict(list)
starts=[random.uniform(0,40) for _ in range(N)]
for i,n in enumerate(V):
    for s in starts: threading.Thread(target=app,args=(n,10801+i,s),daemon=True).start()
end=time.time()+MIN*60
while time.time()<end:
    try: d,a=raw.recvfrom(200)
    except socket.timeout: continue
    if a[2]==4 or len(d)<54 or d[12:14]!=b'\x08\x00' or d[23]!=6: continue
    h=14+(d[14]&15)*4; s,p=struct.unpack('>HH',d[h:h+4]); q=p if p in P else s if s in P else 0
    if q: pk[P[q]].append((time.time(),len(d)))
print(f'{N} sambungan senyap, {MIN:g} minit (kiraan selepas minit pertama)')
for n in V:
    t=[x for x,_ in pk[n] if x>end-(MIN-1)*60]; b=0; last=0
    for x in t:
        if x-last>10: b+=1
        last=x
    # radio awake: 10 s tail after each packet
    aw=0; e=0
    for x in t: aw+=max(0,min(x+10,end)-max(x,e)); e=max(e,x+10)
    print(f'{n:28s} paket={len(t):5d}  sambungan dibuka={conns[n]:3d}  kali bangun={b:3d}  radio hidup={100*aw/((MIN-1)*60):5.1f}%')
for p in procs: p.kill()
