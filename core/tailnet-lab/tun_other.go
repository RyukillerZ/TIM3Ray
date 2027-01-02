//go:build !android

package main

import (
	"errors"

	"github.com/tailscale/wireguard-go/tun"
)

func tunFrom(string) (tun.Device, error) { return nil, errors.New("phones only") }
