// Package datapath carries hotspot clients' traffic in userspace.
//
// Android's tethering routes the clients into a TUN that the shell helper owns. This package reads
// the packets, ends TCP and UDP in a gVisor netstack and opens an ordinary socket for each flow,
// pinned to the network the helper names: the VPN, or the phone's own connection.
//
// Derived from Shizzi (https://github.com/carlelieser/shizzi, MIT, see ../LICENSE-shizzi). TIM3Ray's
// changes: traffic is refused until a network is set and whenever there is none (it never falls back
// to another network), open connections are dropped when the network changes, TCP half-close is kept,
// idle connections are reaped without per-connection timers, and no TCP keepalives are sent, as they
// would wake the radio for every idle connection.
package datapath

import (
	"fmt"
	"net"
	"runtime"
	"runtime/debug"
	"sync"

	"golang.org/x/sys/unix"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/fdbased"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/icmp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
)

const (
	// nicID identifies the single TUN-backed interface in the stack.
	nicID tcpip.NICID = 1

	// maxProcs keeps a few phones' traffic from waking every core.
	maxProcs = 4

	// memoryLimit makes the collector work harder rather than let the helper grow.
	memoryLimit = 96 << 20
)

// Session is a running netstack bound to one TUN file descriptor.
type Session struct {
	mu      sync.Mutex
	stack   *stack.Stack
	binding *networkBinding
	ping    *pingForwarder
	udp     *udpMapper
	tcp     *tcpRelays
	stats   *Stats
}

// Start attaches a netstack to tunFD, which stays the caller's. All traffic is refused until
// SetNetwork names a network.
func Start(tunFD int, mtu int) (*Session, error) {
	runtime.GOMAXPROCS(min(runtime.NumCPU(), maxProcs))
	debug.SetMemoryLimit(memoryLimit)

	endpoint, err := fdbased.New(&fdbased.Options{FDs: []int{tunFD}, MTU: uint32(mtu)})
	if err != nil {
		return nil, fmt.Errorf("link endpoint over fd %d: %w", tunFD, err)
	}
	return start(endpoint, func(packet []byte) error {
		_, err := unix.Write(tunFD, packet)
		return err
	})
}

// start builds the session over any link, so tests can use one in memory. writePacket sends a whole
// IP packet to the clients.
func start(link stack.LinkEndpoint, writePacket func(packet []byte) error) (*Session, error) {
	netStack, err := newNetStack(link)
	if err != nil {
		return nil, err
	}
	session := &Session{stack: netStack, binding: newNetworkBinding(), stats: &Stats{}}
	dialer := &net.Dialer{
		Timeout: dialTimeout,
		// Go sends a keepalive every 15 s per connection by default.
		KeepAlive: -1,
		Control:   session.binding.control,
	}
	session.tcp = newTCPRelays(dialer, session.stats)
	session.udp = newUDPMapper(dialer, udpFlowTimeout, session.binding.handle.Load, session.stats)
	session.tcp.install(netStack)
	udpForwarder := udp.NewForwarder(netStack, session.udp.forward)
	netStack.SetTransportProtocolHandler(udp.ProtocolNumber, udpForwarder.HandlePacket)

	session.ping = newPingForwarder(session.binding.echo, writePacket)
	session.ping.install(netStack)
	return session, nil
}

// SetNetwork pins every new flow to a handle from Network.getNetworkHandle and drops the flows of the
// network before, so clients reconnect at once instead of waiting on dead connections.
//
// int64 because Java has no unsigned type: a handle is routinely negative there, and the conversion
// keeps its bits.
func (s *Session) SetNetwork(handle int64) { s.pin(uint64(handle)) }

// Block refuses all traffic until the next SetNetwork.
func (s *Session) Block() { s.pin(blocked) }

func (s *Session) pin(handle uint64) {
	if !s.binding.set(handle) {
		return
	}
	s.udp.retireAll()
	s.tcp.closeAll()
}

// Stats reports what the session has carried.
func (s *Session) Stats() *Stats { return s.stats }

// Connections reports the open TCP connections.
func (s *Session) Connections() int { return s.tcp.count() }

// Stop ends every flow and the netstack. It does not close the TUN fd. Safe to call twice.
func (s *Session) Stop() {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.stack == nil {
		return
	}
	s.binding.set(blocked)
	// First: echo replies go to the raw TUN fd, which the caller closes as soon as this returns.
	s.ping.close()
	s.udp.close()
	s.tcp.close()
	s.stack.Close()
	s.stack = nil
}

// newNetStack builds a stack that accepts packets for every destination on one link.
func newNetStack(link stack.LinkEndpoint) (*stack.Stack, error) {
	netStack := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol, ipv6.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol, icmp.NewProtocol4, icmp.NewProtocol6},
	})
	// Selective acknowledgements: without them one lost Wi-Fi frame stalls a whole download.
	sack := tcpip.TCPSACKEnabled(true)
	if err := netStack.SetTransportProtocolOption(tcp.ProtocolNumber, &sack); err != nil {
		netStack.Close()
		return nil, fmt.Errorf("enable SACK: %v", err)
	}
	if err := netStack.CreateNIC(nicID, link); err != nil {
		netStack.Close()
		return nil, fmt.Errorf("create NIC: %v", err)
	}
	// Forwarded flows, not packets for this host: do not filter by address.
	netStack.SetPromiscuousMode(nicID, true)
	netStack.SetSpoofing(nicID, true)
	netStack.SetRouteTable([]tcpip.Route{
		{Destination: header.IPv4EmptySubnet, NIC: nicID},
		{Destination: header.IPv6EmptySubnet, NIC: nicID},
	})
	return netStack, nil
}
