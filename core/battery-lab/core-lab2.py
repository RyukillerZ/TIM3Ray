"""What else could save battery in the core: fewer connections (mux) and longer quiet times. Research.

usage: core-lab2.py <minutes> <client xray> <server xray> (root: it reads packets from lo)"""
import json,subprocess,socket,threading,time,random,struct,collections,sys,os
MIN=float(sys.argv[1]); N=12; U='11111111-2222-3333-4444-555555555555'
# keepalive s, client connIdle, server connIdle, mux (tcp concurrency, udp concurrency) or None
V={'1.1.1 sekarang':(150,300,300,None),'mux 8':(150,300,300,(8,8)),'mux UDP sahaja':(150,300,300,(-1,8)),
   'server+app senyap 30 min':(150,1800,1800,None),'sama, isyarat 5 min':(300,1800,1800,None),'mux 8 + senyap 30 min':(150,1800,1800,(8,8))}
random.seed(7); procs=[]; conns=collections.Counter(); P={}; pid={}
def serve(port,fn):
    s=socket.create_server(('127.0.0.1',port),backlog=500)
    def loop():
        while True: c,_=s.accept(); threading.Thread(target=fn,args=(c,),daemon=True).start()
    threading.Thread(target=loop,daemon=True).start()
keep=[]; serve(9100,keep.append)
def web(c):
    with c:
        q=c.recv(4096); n=int(q.split()[1][1:] or 0); b=b'x'*65536; c.sendall(b'HTTP/1.1 200 OK\r\nContent-Length: %d\r\nConnection: close\r\n\r\n'%n)
        while n>0: c.sendall(b[:n]); n-=65536
serve(9102,web)
u=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); u.bind(('127.0.0.1',9101))
def dns():
    while True: d,a=u.recvfrom(2000); u.sendto(d+b'y'*60,a)
threading.Thread(target=dns,daemon=True).start()
def socks(port,dst,cmd=1):
    c=socket.create_connection(('127.0.0.1',port),timeout=60); c.sendall(b'\5\1\0'); c.recv(2)
    c.sendall(b'\5'+bytes([cmd])+b'\0\1'+socket.inet_aton('127.0.0.1')+struct.pack('>H',dst)); return c,c.recv(10)
def app(name,port,start):
    time.sleep(start)
    while True:
        c=None
        try: c,_=socks(port,9100); c.settimeout(None); c.sendall(b'hello'*20); conns[name]+=1; c.recv(1)
        except OSError: pass
        if c: c.close()
        time.sleep(2)
def get(port,n):
    c,_=socks(port,9102); c.sendall(b'GET /%d HTTP/1.1\r\nHost: a.test\r\n\r\n'%n); got=0
    while d:=c.recv(262144): got+=len(d)
    c.close(); return got
def query(port):
    c,r=socks(port,0,3); q=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); q.settimeout(3)
    q.sendto(b'\0\0\0\1'+socket.inet_aton('127.0.0.1')+struct.pack('>H',9101)+b'q'*40,('127.0.0.1',struct.unpack('>H',r[8:10])[0]))
    try: q.recv(2000); ok=1
    except OSError: ok=0
    q.close(); c.close(); return ok
cpu=lambda p:sum(map(int,open(f'/proc/{p}/stat').read().rsplit(')',1)[1].split()[11:13]))*10
for i,(n,(ka,ci,si,mx)) in enumerate(V.items()):
    sp,cp=9001+i,10801+i; P[sp]=n
    pol=lambda k,l:{"levels":{k:{"handshake":4,"connIdle":l,"uplinkOnly":1,"downlinkOnly":1}}}
    srv={"log":{"loglevel":"error"},"policy":pol("0",si),"inbounds":[{"port":sp,"listen":"127.0.0.1","protocol":"vless","settings":{"clients":[{"id":U}],"decryption":"none"},"streamSettings":{"network":"httpupgrade","httpupgradeSettings":{"path":"/x"}}}],"outbounds":[{"protocol":"freedom","streamSettings":{"sockopt":{"tcpKeepAliveIdle":-1}}}]}
    o={"protocol":"vless","settings":{"vnext":[{"address":"127.0.0.1","port":sp,"users":[{"id":U,"encryption":"none","level":8}]}]},"streamSettings":{"network":"httpupgrade","httpupgradeSettings":{"path":"/x","host":"a.test"},"sockopt":{"tcpKeepAliveIdle":ka,"tcpKeepAliveInterval":ka}}}
    if mx: o["mux"]={"enabled":True,"concurrency":mx[0],"xudpConcurrency":mx[1],"xudpProxyUDP443":"reject"}
    cl={"log":{"loglevel":"error"},"policy":pol("8",ci),"inbounds":[{"port":cp,"listen":"127.0.0.1","protocol":"socks","settings":{"udp":True,"userLevel":8}}],"outbounds":[o]}
    for k,j in (('s',srv),('c',cl)):
        f=f'{k}{i}.json'; json.dump(j,open(f,'w')); q=subprocess.Popen([(sys.argv[2] if k=='c' else sys.argv[3]),'run','-c',f],stdout=open(f'{k}{i}.log','w'),stderr=subprocess.STDOUT); procs.append(q)
        if k=='c': pid[n]=q.pid
time.sleep(3)
pk=collections.defaultdict(list)
def sniff():
    raw=socket.socket(socket.AF_PACKET,socket.SOCK_RAW,socket.htons(3)); raw.bind(('lo',0))
    while True:
        d,a=raw.recvfrom(200)
        if a[2]==4 or len(d)<54 or d[12:14]!=b'\x08\x00' or d[23]!=6: continue
        h=14+(d[14]&15)*4; s,p=struct.unpack('>HH',d[h:h+4]); q=p if p in P else s if s in P else 0
        if q: pk[P[q]].append(time.time())
threading.Thread(target=sniff,daemon=True).start()
print('1) 40 laman kecil (20 KB) dan 40 soalan DNS, satu demi satu, kemudian muat turun 300 MB')
for i,n in enumerate(V):
    p=10801+i; get(p,1000); time.sleep(1); a=len(pk[n]); c0=cpu(pid[n])
    for _ in range(40): get(p,20000)
    time.sleep(1.5); b=len(pk[n]); ok=0
    for _ in range(40): ok+=query(p)
    time.sleep(1.5); c=len(pk[n]); c1=cpu(pid[n]); t=time.time(); g=get(p,300_000_000); t=time.time()-t; c2=cpu(pid[n])
    print(f'{n:28s} paket/laman={(b-a)/40:5.1f}  paket/DNS={(c-b)/40:5.1f} (dijawab {ok}/40)  CPU 80 permintaan={c1-c0:4d} ms  300 MB: {g/1e6:.0f} MB, {g*8/1e6/t:6.0f} Mbps, CPU {c2-c1} ms',flush=True)
time.sleep(70)
for v in pk.values(): v.clear()
starts=[random.uniform(0,40) for _ in range(N)]
for i,n in enumerate(V):
    for s in starts: threading.Thread(target=app,args=(n,10801+i,s),daemon=True).start()
end=time.time()+MIN*60
time.sleep(MIN*60)
print(f'2) {N} sambungan senyap, {MIN:g} minit (kiraan selepas minit pertama)')
for n in V:
    t=[x for x in list(pk[n]) if end-(MIN-1)*60<x<=end]; b=last=aw=e=0
    for x in t:
        b+=x-last>10; last=x; aw+=max(0,min(x+10,end)-max(x,e)); e=max(e,x+10)
    print(f'{n:28s} paket={len(t):5d}  sambungan app dibuka={conns[n]:3d}  kali bangun={b:3d}  radio hidup={100*aw/((MIN-1)*60):5.1f}%')
for q in procs: q.kill()
