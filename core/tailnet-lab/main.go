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
		netmon.UpdateLastKnownDefaultRouteInterface(name)
	}
	s := &tsnet.Server{Dir: dir, Hostname: "phoneapp", ControlURL: control, AuthKey: key, Logf: func(f string, a ...any) { fmt.Printf("log "+f+"\n", a...) }}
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
	adb, err := s.Listen("tcp", ":5577")
	if err != nil {
		fmt.Println("FAILED", err)
		os.Exit(1)
	}
	go func() {
		for {
			c, err := adb.Accept()
			if err != nil {
				return
			}
			go func() {
				defer c.Close()
				d, err := net.Dial("tcp", "127.0.0.1:5577")
				if err != nil {
					return
				}
				defer d.Close()
				go io.Copy(d, c)
				io.Copy(c, d)
			}()
		}
	}()
	for {
		c, err := hello.Accept()
		if err != nil {
			return
		}
		fmt.Fprintln(c, "hello from inside the app")
		c.Close()
	}
}
