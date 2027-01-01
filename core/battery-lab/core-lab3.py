"""Shared connections (mux) under real conditions: weak mobile lines, a line that drops, a server that restarts,
payload transports, QUIC, and the radio with the phone's own and a hotspot's silent connections. Research.

usage (root): core-lab3.py lines|radio <client xray> <server xray>
Two network namespaces, "ph" (phone) and "sv" (server), joined by a line whose delay, loss and speed tc sets."""
import json,subprocess,socket,threading,time,random,struct,collections,sys,os,statistics as st
U='11111111-2222-3333-4444-555555555555'; me=os.path.abspath(__file__)
sh=lambda c,ok=True:subprocess.run(c,shell=True,check=ok,capture_output=not ok)
# name: (mux or None, keepalive s)
M=lambda t,u,q:{"enabled":True,"concurrency":t,"xudpConcurrency":u,"xudpProxyUDP443":q}
V={'sekarang':(None,150),'DNS sahaja':(M(-1,8,"skip"),150),'penuh 8':(M(8,8,"reject"),150),'penuh 4':(M(4,8,"reject"),150),'penuh 2':(M(2,8,"reject"),150)}
SEC={"ws":9001,"hup":9002,"tcp":9003,"front":9004}
def server(path):
    def serve(port,fn):
        s=socket.create_server(('127.0.0.1',port),backlog=900)
        def loop():
            while True: c,_=s.accept(); threading.Thread(target=fn,args=(c,),daemon=True).start()
        threading.Thread(target=loop,daemon=True).start()
    keep=[]; serve(9100,keep.append)
    def web(c):
        try:
            with c:
                q=c.recv(4096); n=int(q.split()[1][1:] or 0); c.sendall(b'HTTP/1.1 200 OK\r\nContent-Length: %d\r\nConnection: close\r\n\r\n'%n)
                while n>0: c.sendall(b'x'*min(n,65536)); n-=65536
        except OSError: pass
    serve(9102,web)
    # what Cloudflare and the server make of a payload: the decoy gets a 200, the odd method becomes an upgrade
    s=socket.create_server(('10.9.0.2',9004),backlog=300)
    def front(c):
        try:
            b=b''
            while True:
                while b'\r\n\r\n' not in b:
                    d=c.recv(4096)
                    if not d: return
                    b+=d
                h,b=b.split(b'\r\n\r\n',1)
                if b'pgrade' in h: break
                c.sendall(b'HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: keep-alive\r\n\r\n')
            o=socket.create_connection(('10.9.0.2',9002)); o.sendall(b'GET /x HTTP/1.1\r\nHost: a.test\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n'+b)
            def pipe(a,z):
                try:
                    while d:=a.recv(65536): z.sendall(d)
                except OSError: pass
                for x in(a,z):
                    try: x.shutdown(2)
                    except OSError: pass
            threading.Thread(target=pipe,args=(c,o),daemon=True).start(); pipe(o,c)
        except OSError: pass
    def floop():
        while True: c,_=s.accept(); threading.Thread(target=front,args=(c,),daemon=True).start()
    threading.Thread(target=floop,daemon=True).start()
    for p in (9101,443):
        u=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); u.bind(('127.0.0.1',p))
        def echo(u=u):
            while True: d,a=u.recvfrom(2000); u.sendto(d,a)
        threading.Thread(target=echo,daemon=True).start()
    while True: time.sleep(99)
if sys.argv[1]=='server': server(None)
what,CX,SX=sys.argv[1],os.path.abspath(sys.argv[2]),os.path.abspath(sys.argv[3])
if what in('lines','radio'):   # set up, then run ourselves inside the phone's namespace
    sh('ip netns del ph; ip netns del sv',False)
    sh('modprobe sch_netem',False)
    sh('ip netns add ph; ip netns add sv; ip link add p0 netns ph type veth peer name s0 netns sv; for n in ph sv; do ip -n $n link set lo up; done; '
       'ip -n ph addr add 10.9.0.1/24 dev p0; ip -n sv addr add 10.9.0.2/24 dev s0; ip -n ph link set p0 up; ip -n sv link set s0 up; for x in "ph p0" "sv s0"; do set -- $x; ip netns exec $1 ethtool -K $2 tso off gso off gro off >/dev/null 2>&1 || true; done')
    if os.environ.get('CC'): sh('modprobe tcp_'+os.environ['CC'],False); sh('ip netns exec sv sysctl -w net.ipv4.tcp_congestion_control='+os.environ['CC'])   # how the server sends; TIM3VPN uses bbr
    print('server sends with',subprocess.run('ip netns exec sv sysctl -n net.ipv4.tcp_congestion_control',shell=True,capture_output=True,text=True).stdout.strip(),flush=True)
    inb=lambda port,net,ss:{"port":port,"listen":"10.9.0.2","protocol":"vless","settings":{"clients":[{"id":U}],"decryption":"none"},"streamSettings":{"network":net,**ss}}
    json.dump({"log":{"loglevel":"error"},"inbounds":[inb(9001,"ws",{"wsSettings":{"path":"/x"}}),inb(9002,"httpupgrade",{"httpupgradeSettings":{"path":"/x"}}),inb(9003,"tcp",{})],
      "outbounds":[{"protocol":"freedom","streamSettings":{"sockopt":{"tcpKeepAliveIdle":-1}}}]},open('srv.json','w'))
    w=subprocess.Popen(['ip','netns','exec','sv','python3',me,'server'])
    r=subprocess.run(['ip','netns','exec','ph','python3',me,'in-'+what,CX,SX]).returncode
    w.kill(); sh('ip netns del ph; ip netns del sv; pkill -f srv.json',False); sys.exit(r)
# ---- inside "ph" ----
sv=None
def start_server():
    global sv; sv=subprocess.Popen(['ip','netns','exec','sv',SX,'run','-c','srv.json'],stdout=open('srv.log','a'),stderr=subprocess.STDOUT); time.sleep(1.5)
def line(ms=0,loss=0,mbit=0):
    for n,d in(('ph','p0'),('sv','s0')):
        sh(f'ip netns exec {n} tc qdisc del dev {d} root',False)
        if ms: sh(f'ip netns exec {n} tc qdisc add dev {d} root netem delay {ms/2}ms {ms/10}ms loss {loss}% rate {mbit}mbit limit 400')
def client(i,mux,ka,net="httpupgrade",ss=None,port=9002):
    ss=ss or {"httpupgradeSettings":{"path":"/x","host":"a.test"}}
    o={"protocol":"vless","settings":{"vnext":[{"address":"10.9.0.2","port":port,"users":[{"id":U,"encryption":"none","level":8}]}]},"streamSettings":{"network":net,**ss,"sockopt":{"tcpKeepAliveIdle":ka,"tcpKeepAliveInterval":ka}}}
    if mux: o["mux"]=mux
    json.dump({"log":{"loglevel":"error"},"policy":{"levels":{"8":{"handshake":4,"connIdle":300,"uplinkOnly":1,"downlinkOnly":1}}},"inbounds":[{"port":10800+i,"listen":"127.0.0.1","protocol":"socks","settings":{"udp":True,"userLevel":8}}],"outbounds":[o]},open(f'c{i}.json','w'))
    q=subprocess.Popen([CX,'run','-c',f'c{i}.json'],stdout=open(f'c{i}.log','w'),stderr=subprocess.STDOUT); time.sleep(1); return q
def socks(port,dst,cmd=1,t=30):
    c=socket.create_connection(('127.0.0.1',port),timeout=t); c.sendall(b'\5\1\0'); c.recv(2)
    c.sendall(b'\5'+bytes([cmd])+b'\0\1'+socket.inet_aton('127.0.0.1')+struct.pack('>H',dst)); return c,c.recv(10)
def get(p,n,t=30):
    t0=time.time()
    try:
        c,_=socks(p,9102,t=t); c.sendall(b'GET /%d HTTP/1.1\r\nHost: a.test\r\n\r\n'%n); got=0
        while got<n+60 and (d:=c.recv(262144)):   # done when the page is there, as a browser is; not when the server hangs up
            got+=len(d)
            if time.time()-t0>t: break
        c.close()
    except OSError: got=0
    return (time.time()-t0) if got>=n+60 else None
def udp(p,dst=9101,t=4):
    t0=time.time()
    try:
        c,r=socks(p,0,3,t); q=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); q.settimeout(t)
        q.sendto(b'\0\0\0\1'+socket.inet_aton('127.0.0.1')+struct.pack('>H',dst)+b'q'*40,('127.0.0.1',struct.unpack('>H',r[8:10])[0])); q.recv(2000); q.close(); c.close(); return time.time()-t0
    except OSError: return None
ms=lambda l:(f'{1000*st.median([x for x in l if x]):5.0f}' if any(l) else '    -')+(f' ({sum(x is None for x in l)} gagal)' if None in l else '')
start_server()
if what=='in-lines':
    print('A) Setiap jenis sambungan, laman 20 KB / DNS / UDP 443 (QUIC)')
    pay='POST /cdn-cgi/trace HTTP/1.1[crlf]Host: decoy.test[crlf][crlf][split]CF-RAY /x HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]'
    line(50,0,40)
    for t,(net,ss,port) in {'ws':("ws",{"wsSettings":{"path":"/x","host":"a.test"}},9001),'httpupgrade':("httpupgrade",None,9002),'tcp':("tcp",{},9003),
        'payload (httpupgrade)':("httpupgrade",{"httpupgradeSettings":{"path":pay,"host":"a.test"}},9004),'payload (ws)':("ws",{"wsSettings":{"path":pay,"host":"strx-payload://a.test/"}},9004)}.items():
        for n in('sekarang','DNS sahaja','penuh 8'):
            mx,ka=V[n]; q=client(50,mx,ka,net,ss or None if net!="tcp" else {"tcpSettings":{}},port); p=10850
            a=[get(p,20000,8) for _ in range(6)]; b=[udp(p) for _ in range(6)]; c=[udp(p,443,3) for _ in range(2)]
            print(f'  {t:22s} {n:12s} laman {6-a.count(None)}/6  DNS {6-b.count(None)}/6  QUIC {"lalu" if any(c) else "ditolak"}',flush=True); q.kill(); q.wait()
    cl={}
    for i,(n,(mx,ka)) in enumerate(list(V.items())): cl[n]=client(i,mx,ka)
    for name,arg,big in(('4G baik (50 ms, 40 Mbps)',(50,0,40),12_000_000),('4G lemah (80 ms, 10 Mbps, hilang 1%)',(80,1,10),4_000_000),('Line teruk (150 ms, 3 Mbps, hilang 3%)',(150,3,3),1_200_000)):
        line(*arg); print('B)',name)
        for i,n in enumerate(V):
            p=10800+i; get(p,1000)
            a=[get(p,20000) for _ in range(15)]; b=[udp(p) for _ in range(15)]
            d=[x for x in(get(p,big,60) for _ in range(3)) if x]; dl=f'{big*8/1e6/st.median(d):5.1f} Mbps' if d else 'gagal'
            # six at once, as a web page or a feed loads
            R=[]; S=[]
            for _ in range(7):
                T=[threading.Thread(target=lambda:R.append(get(p,150000,40))) for _ in range(6)]; t0=time.time(); [x.start() for x in T]; [x.join() for x in T]; S.append(time.time()-t0)
            six=st.median(S)
            # small pages while something big downloads
            D=[]; x=threading.Thread(target=lambda:D.append(get(p,big,60))); x.start(); time.sleep(.7); c=[]
            while x.is_alive() and len(c)<12: c.append(get(p,20000,20)); time.sleep(.2)
            x.join()
            print(f'  {n:24s} laman {ms(a)} ms  DNS {ms(b)} ms  download {dl}  6 gambar serentak {six:4.1f} s ({min(S):.1f}-{max(S):.1f}){" (ada gagal)" if None in R else ""}  laman semasa download {ms(c)} ms',flush=True)
    line(50,0,40); print('C) Line putus 20 saat, kemudian server restart: berapa saat selepas pulih baru laman lalu (had cuba 5 s)')
    for i,n in enumerate(V):
        p=10800+i; out=[]
        for kind in('line','server'):
            hold=[]
            for _ in range(6):
                try: hold.append(socks(p,9100)[0]); hold[-1].sendall(b'hi')
                except OSError: pass
            get(p,20000)
            if kind=='line': sh('ip -n sv link set s0 down'); get(p,20000,4); time.sleep(16); sh('ip -n sv link set s0 up')
            else: sv.kill(); sv.wait(); get(p,20000,4); time.sleep(3); start_server()
            t0=time.time(); tries=0
            while time.time()-t0<90:
                tries+=1
                if get(p,20000,5): break
                time.sleep(.5)
            out.append(f'{kind}: {time.time()-t0:4.1f} s, {tries} cubaan'); [h.close() for h in hold]
        print(f'  {n:24s} '+'   '.join(out),flush=True)
else:
    line(50,0,40); cl={}; P={}; keys=[(n,k) for k in(12,36) for n in V]
    # one server port per setting, so that packets can be told apart: through the client's own source address
    pk=collections.defaultdict(list); opened=collections.Counter()
    for i,(n,k) in enumerate(keys):
        a=f'10.9.0.{10+i}'; sh(f'ip -n ph addr add {a}/24 dev p0'); P[a]=(n,k); mx,ka=V[n]; cl[n,k]=client(i,mx,ka)
        c=json.load(open(f'c{i}.json')); cl[n,k].kill(); cl[n,k].wait(); c["outbounds"][0]["sendThrough"]=a; json.dump(c,open(f'c{i}.json','w')); cl[n,k]=subprocess.Popen([CX,'run','-c',f'c{i}.json'],stdout=open(f'c{i}.log','w'),stderr=subprocess.STDOUT)
    time.sleep(2); random.seed(7)
    def sniff():
        raw=socket.socket(socket.AF_PACKET,socket.SOCK_RAW,socket.htons(3)); raw.bind(('p0',0))
        while True:
            d,_=raw.recvfrom(200)
            if d[12:14]!=b'\x08\x00': continue
            for x in(d[26:30],d[30:34]):
                q=P.get(socket.inet_ntoa(x))
                if q: pk[q].append(time.time())
    threading.Thread(target=sniff,daemon=True).start()
    def app(key,p,start):
        time.sleep(start)
        while True:
            c=None
            try: c,_=socks(p,9100); c.settimeout(None); c.sendall(b'hello'*20); opened[key]+=1; c.recv(1)
            except OSError: pass
            if c: c.close()
            time.sleep(2)
    for i,(n,k) in enumerate(keys):
        for _ in range(k): threading.Thread(target=app,args=((n,k),10800+i,random.uniform(0,90)),daemon=True).start()
    MIN=26; time.sleep(MIN*60); end=time.time(); print(f'D) Sambungan senyap, {MIN} minit (12 = satu telefon, 36 = telefon + 2 peranti hotspot)')
    for key in keys:
        t=[x for x in list(pk[key]) if end-(MIN-2)*60<x<=end]; b=last=aw=e=0
        for x in t: b+=x-last>10; last=x; aw+=max(0,min(x+10,end)-max(x,e)); e=max(e,x+10)
        print(f'  {key[1]} sambungan  {key[0]:24s} paket={len(t):5d}  dibuka={opened[key]:3d}  kali bangun={b:3d}  radio hidup={100*aw/((MIN-2)*60):5.1f}%')
for q in cl.values(): q.kill()
sv.kill()
