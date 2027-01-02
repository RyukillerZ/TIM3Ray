// Size probe only: what a small Tailscale bridge (tsnet, as a separate program) adds to an APK.
package main

import (
	"io"
	"net"
	"os"

	"tailscale.com/tsnet"
)

func main() {
	s := &tsnet.Server{Dir: os.Args[1], Hostname: "probe"}
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		panic(err)
	}
	for {
		c, err := l.Accept()
		if err != nil {
			return
		}
		go func() {
			d, err := s.Dial(nil, "tcp", "100.64.0.1:80")
			if err == nil {
				go io.Copy(d, c)
				io.Copy(c, d)
			}
		}()
	}
}
