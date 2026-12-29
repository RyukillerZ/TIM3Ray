package datapath

import (
	"errors"
	"math"
	"sync/atomic"
	"syscall"
)

const (
	// unbound is NETWORK_UNSPECIFIED: dial over the process default. Only tests use it; on a phone
	// the default could be the wrong network.
	unbound = 0

	// blocked refuses every dial. Not a value Android gives a network.
	blocked = math.MaxUint64
)

var errBlocked = errors.New("no network to use")

// networkBinding is the network every new socket is pinned to, swapped live.
type networkBinding struct {
	handle atomic.Uint64
}

// newNetworkBinding starts blocked, so nothing leaves before a network is chosen.
func newNetworkBinding() *networkBinding {
	b := &networkBinding{}
	b.handle.Store(blocked)
	return b
}

// control pins each new socket before it connects. An error fails the dial, which is the point: a
// socket that could not be pinned must not leave over another network.
func (b *networkBinding) control(network, address string, conn syscall.RawConn) error {
	handle := b.handle.Load()
	if handle == blocked {
		return errBlocked
	}
	if handle == unbound {
		return nil
	}
	var bindErr error
	if err := conn.Control(func(fd uintptr) { bindErr = bindToNetwork(handle, fd) }); err != nil {
		return err
	}
	return bindErr
}

// set reports whether the network changed.
func (b *networkBinding) set(handle uint64) bool { return b.handle.Swap(handle) != handle }
