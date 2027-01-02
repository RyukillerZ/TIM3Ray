// Research only: a small Tailscale node (tsnet) as a separate program inside an app, without Android's VPN slot.
// Used to measure what it adds to an APK and whether it can be reached while the screen is off.
package main

import (
	"context"
	"fmt"
	"io"
	"net"
	"os"
	"strings"
	"time"

	"tailscale.com/net/netmon"
	"tailscale.com/tsnet"
)

func main() {
	dir, control, key := os.Args[1], os.Args[2], os.Args[3]
	if links := os.Getenv("LINKS"); links != "" { // an app may not list the phone's networks itself: "wlan0=10.0.2.15/24 ..."
		netmon.RegisterInterfaceGetter(func() (out []netmon.Interface, err error) {
			for i, l := range strings.Fields(links) {
				name, addr, _ := strings.Cut(l, "=")
				ip, n, err := net.ParseCIDR(addr)
				if err != nil {
					continue
				}
				n.IP = ip
				out = append(out, netmon.Interface{Interface: &net.Interface{Index: i + 1, MTU: 1500, Name: name, Flags: net.FlagUp | net.FlagRunning}, AltAddrs: []net.Addr{n}})
			}
			return out, nil
		})
		name, _, _ := strings.Cut(links, "=")
		defaultRoute(name)
	}
	s := &tsnet.Server{Dir: dir, Hostname: "phoneapp", ControlURL: control, AuthKey: key, Logf: func(f string, a ...any) { fmt.Printf("log "+f+"\n", a...) }}
	if name := os.Getenv("TUN"); name != "" { // the phone's VPN slot, used only for the Tailscale addresses
		t, err := tunFrom(name)
		if err != nil {
			fmt.Println("FAILED tun", err)
			os.Exit(1)
		}
		s.Tun = t
	}
	ctx, stop := context.WithTimeout(context.Background(), 90*time.Second)
	defer stop()
	if _, err := s.Up(ctx); err != nil {
		fmt.Println("FAILED", err)
		os.Exit(1)
	}
	hello, err := s.Listen("tcp", ":8123")
	if err != nil {
		fmt.Println("FAILED", err)
		os.Exit(1)
	}
	if os.Getenv("BRIDGE") != "" { // a local door for the VPN core: what it sends here goes to the Tailscale network
		addr, cred, _, err := s.Loopback()
		fmt.Println("BRIDGE", addr, cred, err)
	}
	a4, _ := s.TailscaleIPs()
	fmt.Println("UP", a4)
	for _, port := range []string{"5577", "7777"} { // what listens on the phone itself
		l, err := s.Listen("tcp", ":"+port)
		if err != nil {
			fmt.Println("FAILED", err)
			os.Exit(1)
		}
		go forward(l, "127.0.0.1:"+port)
	}
	for {
		c, err := hello.Accept()
		if err != nil {
			return
		}
		fmt.Fprintln(c, "hello from inside the app")
		c.Close()
	}
}

func forward(l net.Listener, to string) {
	for {
		c, err := l.Accept()
		if err != nil {
			return
		}
		go func() {
			defer c.Close()
			d, err := net.Dial("tcp", to)
			if err != nil {
				return
			}
			defer d.Close()
			go func() { io.Copy(d, c); d.(*net.TCPConn).CloseWrite() }()
			io.Copy(c, d)
		}()
	}
}
