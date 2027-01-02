package main

import (
	"errors"
	"net"

	"github.com/tailscale/wireguard-go/tun"
	"golang.org/x/sys/unix"
)

// tunFrom takes the interface that the app opened, handed over on a local socket.
func tunFrom(name string) (tun.Device, error) {
	c, err := net.DialUnix("unix", nil, &net.UnixAddr{Name: "@" + name, Net: "unix"})
	if err != nil {
		return nil, err
	}
	defer c.Close()
	b, oob := make([]byte, 1), make([]byte, unix.CmsgSpace(4))
	_, n, _, _, err := c.ReadMsgUnix(b, oob)
	if err != nil {
		return nil, err
	}
	m, err := unix.ParseSocketControlMessage(oob[:n])
	if err != nil || len(m) == 0 {
		return nil, errors.New("no interface came")
	}
	f, err := unix.ParseUnixRights(&m[0])
	if err != nil {
		return nil, err
	}
	d, _, err := tun.CreateUnmonitoredTUNFromFD(f[0])
	return d, err
}
