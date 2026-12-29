package datapath

import (
	"io"
	"net"
	"strconv"
	"sync"
	"sync/atomic"
	"time"

	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/waiter"
)

const (
	// maxInFlightTCP bounds half-open connections, to cap memory under a SYN flood.
	maxInFlightTCP = 512

	// rcvWnd of 0 lets netstack pick its default receive window.
	defaultRcvWnd = 0

	// dialTimeout bounds how long a client waits for an unreachable host.
	dialTimeout = 10 * time.Second

	// udpFlowTimeout closes an idle UDP association.
	udpFlowTimeout = 60 * time.Second

	// tcpIdleLimit ends a connection nothing has crossed for this long. A phone that leaves the
	// hotspot never closes its connections; push services speak at least every 28 minutes.
	tcpIdleLimit = 60 * time.Minute

	// halfClosedLimit is the same once one side has finished sending.
	halfClosedLimit = 2 * time.Minute

	// reapInterval is how often idle connections are looked for, and only while there are any.
	// Go's timers stop while the phone sleeps, so this never wakes it.
	reapInterval = 5 * time.Minute

	relayBufferSize = 32 << 10
)

// Stats counts payload bytes, seen from the clients.
type Stats struct {
	up, down atomic.Int64
}

func (s *Stats) Up() int64   { return s.up.Load() }
func (s *Stats) Down() int64 { return s.down.Load() }

// halfCloser is a stream whose sending side can finish on its own.
type halfCloser interface {
	net.Conn
	CloseWrite() error
}

// tcpRelay is one client connection and the socket that carries it.
type tcpRelay struct {
	client, upstream halfCloser
	lastActive       atomic.Int64
	halfClosed       atomic.Bool
}

func (r *tcpRelay) touch() { r.lastActive.Store(time.Now().UnixNano()) }

func (r *tcpRelay) isStale(now time.Time) bool {
	limit := tcpIdleLimit
	if r.halfClosed.Load() {
		limit = halfClosedLimit
	}
	return now.Sub(time.Unix(0, r.lastActive.Load())) > limit
}

func (r *tcpRelay) close() {
	r.client.Close()
	r.upstream.Close()
}

// tcpRelays owns every open TCP connection of a session.
type tcpRelays struct {
	dialer *net.Dialer
	stats  *Stats
	pool   sync.Pool

	mu       sync.Mutex
	open     map[*tcpRelay]struct{}
	epoch    uint64 // raised by closeAll, so a dial that began before it is dropped
	reaper   *time.Timer
	isClosed bool
}

func newTCPRelays(dialer *net.Dialer, stats *Stats) *tcpRelays {
	return &tcpRelays{
		dialer: dialer,
		stats:  stats,
		pool:   sync.Pool{New: func() any { b := make([]byte, relayBufferSize); return &b }},
		open:   make(map[*tcpRelay]struct{}),
	}
}

func (t *tcpRelays) install(netStack *stack.Stack) {
	forwarder := tcp.NewForwarder(netStack, defaultRcvWnd, maxInFlightTCP, t.forward)
	netStack.SetTransportProtocolHandler(tcp.ProtocolNumber, forwarder.HandlePacket)
}

// forward dials the destination before answering the client, so an unreachable host gives the client
// a reset instead of a connection that dies.
func (t *tcpRelays) forward(request *tcp.ForwarderRequest) {
	t.mu.Lock()
	epoch, isClosed := t.epoch, t.isClosed
	t.mu.Unlock()
	if isClosed {
		request.Complete(true)
		return
	}
	upstream, err := t.dialer.Dial("tcp", destinationOf(request.ID()))
	if err != nil {
		request.Complete(true)
		return
	}
	var queue waiter.Queue
	endpoint, tcpipErr := request.CreateEndpoint(&queue)
	if tcpipErr != nil {
		upstream.Close()
		request.Complete(true)
		return
	}
	request.Complete(false)

	relay := &tcpRelay{client: gonet.NewTCPConn(&queue, endpoint), upstream: upstream.(*net.TCPConn)}
	relay.touch()
	if !t.add(relay, epoch) {
		relay.close()
		return
	}
	go t.run(relay)
}

// run copies both ways. One side finishing only ends that direction: a client may close its sending
// side and still wait for the answer.
func (t *tcpRelays) run(relay *tcpRelay) {
	defer t.remove(relay)
	done := make(chan struct{})
	go func() {
		defer close(done)
		t.pump(relay, relay.upstream, relay.client, &t.stats.up)
	}()
	t.pump(relay, relay.client, relay.upstream, &t.stats.down)
	<-done
}

func (t *tcpRelays) pump(relay *tcpRelay, to, from halfCloser, count *atomic.Int64) {
	buffer := t.pool.Get().(*[]byte)
	defer t.pool.Put(buffer)
	for {
		read, err := from.Read(*buffer)
		if read > 0 {
			relay.touch()
			if _, writeErr := to.Write((*buffer)[:read]); writeErr != nil {
				relay.close()
				return
			}
			count.Add(int64(read))
		}
		if err == io.EOF {
			relay.halfClosed.Store(true)
			if to.CloseWrite() != nil {
				relay.close()
			}
			return
		}
		if err != nil {
			relay.close()
			return
		}
	}
}

func (t *tcpRelays) add(relay *tcpRelay, epoch uint64) bool {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.isClosed || t.epoch != epoch {
		return false
	}
	t.open[relay] = struct{}{}
	if t.reaper == nil {
		t.reaper = time.AfterFunc(reapInterval, t.reap)
	}
	return true
}

func (t *tcpRelays) remove(relay *tcpRelay) {
	relay.close()
	t.mu.Lock()
	defer t.mu.Unlock()
	delete(t.open, relay)
	if len(t.open) == 0 && t.reaper != nil {
		t.reaper.Stop()
		t.reaper = nil
	}
}

func (t *tcpRelays) reap() {
	t.reapAt(time.Now())
	t.mu.Lock()
	defer t.mu.Unlock()
	if len(t.open) > 0 && t.reaper != nil {
		t.reaper.Reset(reapInterval)
	}
}

func (t *tcpRelays) reapAt(now time.Time) {
	t.mu.Lock()
	var stale []*tcpRelay
	for relay := range t.open {
		if relay.isStale(now) {
			stale = append(stale, relay)
		}
	}
	t.mu.Unlock()
	for _, relay := range stale {
		relay.close()
	}
}

// closeAll drops every connection, including those still being dialled.
func (t *tcpRelays) closeAll() {
	t.mu.Lock()
	t.epoch++
	open := make([]*tcpRelay, 0, len(t.open))
	for relay := range t.open {
		open = append(open, relay)
	}
	t.mu.Unlock()
	for _, relay := range open {
		relay.close()
	}
}

func (t *tcpRelays) close() {
	t.mu.Lock()
	t.isClosed = true
	t.mu.Unlock()
	t.closeAll()
}

func (t *tcpRelays) count() int {
	t.mu.Lock()
	defer t.mu.Unlock()
	return len(t.open)
}

// maxDatagramSize covers what crosses a 1500-byte link, reassembled fragments included, without
// holding 64 KB for every flow.
const maxDatagramSize = 16 << 10

// destinationOf renders the address the client dialled, which is the local one to this stack.
func destinationOf(id stack.TransportEndpointID) string {
	return net.JoinHostPort(addressString(id.LocalAddress), strconv.Itoa(int(id.LocalPort)))
}

func addressString(address tcpip.Address) string { return net.IP(address.AsSlice()).String() }
