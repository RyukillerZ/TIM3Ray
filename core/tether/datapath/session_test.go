package datapath

import (
	"bytes"
	"context"
	"crypto/rand"
	"io"
	"net"
	"runtime"
	"testing"
	"time"

	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/pipe"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
)

// These tests put a second netstack, the hotspot client, at the other end of the session's link and
// let real sockets on this machine be the internet.

type bench struct {
	session *Session
	client  *stack.Stack
	host    string // an address of this machine that is not loopback
}

func newBench(t *testing.T) *bench {
	t.Helper()
	phoneEnd, clientEnd := pipe.New("\x02\x00\x00\x00\x00\x01", "\x02\x00\x00\x00\x00\x02", testMTU)
	session, err := start(phoneEnd, func([]byte) error { return nil })
	if err != nil {
		t.Fatal(err)
	}
	client := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol},
	})
	if err := client.CreateNIC(nicID, clientEnd); err != nil {
		t.Fatalf("client NIC: %v", err)
	}
	address := tcpip.ProtocolAddress{
		Protocol:          ipv4.ProtocolNumber,
		AddressWithPrefix: tcpip.AddrFrom4([4]byte{192, 168, 49, 10}).WithPrefix(),
	}
	if err := client.AddProtocolAddress(nicID, address, stack.AddressProperties{}); err != nil {
		t.Fatalf("client address: %v", err)
	}
	client.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: nicID}})
	t.Cleanup(func() {
		session.Stop()
		client.Close()
	})
	return &bench{session: session, client: client, host: hostAddress(t)}
}

func hostAddress(t *testing.T) string {
	t.Helper()
	addresses, err := net.InterfaceAddrs()
	if err != nil {
		t.Fatal(err)
	}
	for _, a := range addresses {
		if ip, ok := a.(*net.IPNet); ok && ip.IP.To4() != nil && !ip.IP.IsLoopback() {
			return ip.IP.String()
		}
	}
	t.Skip("this machine has no IPv4 address besides loopback")
	return ""
}

func (b *bench) full(port int) tcpip.FullAddress {
	return tcpip.FullAddress{NIC: nicID, Addr: tcpip.AddrFromSlice(net.ParseIP(b.host).To4()), Port: uint16(port)}
}

func (b *bench) dial(port int, timeout time.Duration) (*gonet.TCPConn, error) {
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	return gonet.DialContextTCP(ctx, b.client, b.full(port), ipv4.ProtocolNumber)
}

func (b *bench) mustDial(t *testing.T, port int) *gonet.TCPConn {
	t.Helper()
	conn, err := b.dial(port, 5*time.Second)
	if err != nil {
		t.Fatalf("dial through the session: %v", err)
	}
	t.Cleanup(func() { conn.Close() })
	return conn
}

func serveTCP(t *testing.T, handle func(*net.TCPConn)) int {
	t.Helper()
	listener, err := net.Listen("tcp4", "0.0.0.0:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { listener.Close() })
	go func() {
		for {
			conn, err := listener.Accept()
			if err != nil {
				return
			}
			go func() {
				defer conn.Close()
				handle(conn.(*net.TCPConn))
			}()
		}
	}()
	return listener.Addr().(*net.TCPAddr).Port
}

func echoTCP(c *net.TCPConn) { io.Copy(c, c) }

func ping(t *testing.T, conn net.Conn) error {
	t.Helper()
	conn.SetDeadline(time.Now().Add(5 * time.Second))
	if _, err := conn.Write([]byte("hello")); err != nil {
		return err
	}
	got := make([]byte, 5)
	if _, err := io.ReadFull(conn, got); err != nil {
		return err
	}
	if string(got) != "hello" {
		t.Fatalf("got %q", got)
	}
	return nil
}

func TestDownload_isIntact_andCounted(t *testing.T) {
	b := newBench(t)
	b.session.SetNetwork(unbound)
	payload := make([]byte, 8<<20)
	rand.Read(payload)
	port := serveTCP(t, func(c *net.TCPConn) { c.Write(payload) })

	conn := b.mustDial(t, port)
	conn.SetDeadline(time.Now().Add(60 * time.Second))
	started := time.Now()
	got, err := io.ReadAll(conn)
	if err != nil {
		t.Fatalf("read: %v", err)
	}
	if !bytes.Equal(got, payload) {
		t.Fatalf("download damaged: %d of %d bytes", len(got), len(payload))
	}
	t.Logf("8 MB in %v", time.Since(started))
	if down := b.session.Stats().Down(); down != int64(len(payload)) {
		t.Errorf("counted %d bytes down, want %d", down, len(payload))
	}
}

// A client may finish sending and still wait for the answer; HTTP/1.0 tools and some games do.
func TestHalfClose_theAnswerStillArrives(t *testing.T) {
	b := newBench(t)
	b.session.SetNetwork(unbound)
	port := serveTCP(t, func(c *net.TCPConn) {
		request, _ := io.ReadAll(c)
		time.Sleep(200 * time.Millisecond)
		c.Write(append([]byte("answer to "), request...))
	})
	conn := b.mustDial(t, port)
	conn.Write([]byte("question"))
	if err := conn.CloseWrite(); err != nil {
		t.Fatal(err)
	}
	conn.SetReadDeadline(time.Now().Add(5 * time.Second))
	got, err := io.ReadAll(conn)
	if err != nil || string(got) != "answer to question" {
		t.Fatalf("got %q, %v", got, err)
	}
}

func TestNothingLeaves_beforeANetworkIsSet(t *testing.T) {
	b := newBench(t)
	hits := make(chan struct{}, 1)
	port := serveTCP(t, func(c *net.TCPConn) { hits <- struct{}{} })
	if conn, err := b.dial(port, 3*time.Second); err == nil {
		conn.Close()
		t.Error("connected although no network was set")
	}
	select {
	case <-hits:
		t.Error("the server was reached although no network was set")
	default:
	}
}

// Off Android no socket can be pinned, which stands for a VPN that refuses the helper.
func TestSocketThatCannotBePinned_doesNotLeaveUnpinned(t *testing.T) {
	b := newBench(t)
	b.session.SetNetwork(0x64000f00d)
	hits := make(chan struct{}, 1)
	port := serveTCP(t, func(c *net.TCPConn) { hits <- struct{}{} })
	if conn, err := b.dial(port, 3*time.Second); err == nil {
		conn.Close()
		t.Error("connected although the socket could not be pinned")
	}
	if len(hits) != 0 {
		t.Error("the server was reached over an unpinned socket")
	}
}

func TestLosingTheNetwork_dropsOpenConnections_andItsReturnServesAgain(t *testing.T) {
	b := newBench(t)
	b.session.SetNetwork(unbound)
	port := serveTCP(t, echoTCP)
	conn := b.mustDial(t, port)
	if err := ping(t, conn); err != nil {
		t.Fatal(err)
	}
	if n := b.session.Connections(); n != 1 {
		t.Fatalf("%d open connections, want 1", n)
	}

	b.session.Block()
	if err := ping(t, conn); err == nil {
		t.Error("an old connection still works after the network was lost")
	}
	if c, err := b.dial(port, 2*time.Second); err == nil {
		c.Close()
		t.Error("a new connection was made while there is no network")
	}
	waitFor(t, "connections to end", func() bool { return b.session.Connections() == 0 })

	b.session.SetNetwork(unbound)
	if err := ping(t, b.mustDial(t, port)); err != nil {
		t.Errorf("after the network came back: %v", err)
	}
}

func TestSameNetworkAgain_keepsConnections(t *testing.T) {
	b := newBench(t)
	b.session.SetNetwork(unbound)
	conn := b.mustDial(t, serveTCP(t, echoTCP))
	b.session.SetNetwork(unbound)
	if err := ping(t, conn); err != nil {
		t.Errorf("a repeated network notice cut the connection: %v", err)
	}
}

func TestUnreachableHost_isRefusedQuickly(t *testing.T) {
	b := newBench(t)
	b.session.SetNetwork(unbound)
	listener, _ := net.Listen("tcp4", "0.0.0.0:0")
	port := listener.Addr().(*net.TCPAddr).Port
	listener.Close()
	started := time.Now()
	if conn, err := b.dial(port, 5*time.Second); err == nil {
		conn.Close()
		t.Fatal("connected to a closed port")
	}
	if took := time.Since(started); took > 3*time.Second {
		t.Errorf("took %v to say no", took)
	}
}

func TestUDP_goesThereAndBack_andIsCounted(t *testing.T) {
	b := newBench(t)
	b.session.SetNetwork(unbound)
	server, err := net.ListenPacket("udp4", "0.0.0.0:0")
	if err != nil {
		t.Fatal(err)
	}
	defer server.Close()
	go func() {
		buffer := make([]byte, 2048)
		for {
			n, from, err := server.ReadFrom(buffer)
			if err != nil {
				return
			}
			server.WriteTo(append([]byte("echo:"), buffer[:n]...), from)
		}
	}()
	remote := b.full(server.LocalAddr().(*net.UDPAddr).Port)
	conn, err := gonet.DialUDP(b.client, nil, &remote, ipv4.ProtocolNumber)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	for _, word := range []string{"one", "three"} {
		conn.SetDeadline(time.Now().Add(5 * time.Second))
		conn.Write([]byte(word))
		buffer := make([]byte, 64)
		n, err := conn.Read(buffer)
		if err != nil || string(buffer[:n]) != "echo:"+word {
			t.Fatalf("got %q, %v", buffer[:n], err)
		}
	}
	if up, down := b.session.Stats().Up(), b.session.Stats().Down(); up != 8 || down != 18 {
		t.Errorf("counted up %d, down %d; want 8, 18", up, down)
	}
}

func TestIdleConnections_areReaped_activeOnesAreNot(t *testing.T) {
	b := newBench(t)
	b.session.SetNetwork(unbound)
	conn := b.mustDial(t, serveTCP(t, echoTCP))
	if err := ping(t, conn); err != nil {
		t.Fatal(err)
	}
	b.session.tcp.reapAt(time.Now().Add(tcpIdleLimit / 2))
	if err := ping(t, conn); err != nil {
		t.Fatalf("reaped too early: %v", err)
	}
	b.session.tcp.reapAt(time.Now().Add(tcpIdleLimit + time.Minute))
	waitFor(t, "the idle connection to end", func() bool { return b.session.Connections() == 0 })
	b.session.tcp.mu.Lock()
	defer b.session.tcp.mu.Unlock()
	if b.session.tcp.reaper != nil {
		t.Error("the reaper keeps running with no connections")
	}
}

func TestStop_isRepeatable_andLeavesNothingRunning(t *testing.T) {
	before := runtime.NumGoroutine()
	b := newBench(t)
	b.session.SetNetwork(unbound)
	port := serveTCP(t, echoTCP)
	for range 20 {
		if err := ping(t, b.mustDial(t, port)); err != nil {
			t.Fatal(err)
		}
	}
	b.session.Stop()
	b.session.Stop()
	b.session.SetNetwork(unbound)
	b.client.Close()
	b.client.Wait()
	waitFor(t, "goroutines to end", func() bool { return runtime.NumGoroutine() <= before+25 })
	if n := b.session.Connections(); n != 0 {
		t.Errorf("%d connections left", n)
	}
}

func waitFor(t *testing.T, what string, done func() bool) {
	t.Helper()
	deadline := time.Now().Add(10 * time.Second)
	for !done() {
		if time.Now().After(deadline) {
			t.Fatalf("timed out waiting for %s (goroutines: %d)", what, runtime.NumGoroutine())
		}
		time.Sleep(20 * time.Millisecond)
	}
}
