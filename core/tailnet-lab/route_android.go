package main

import "tailscale.com/net/netmon"

func defaultRoute(name string) { netmon.UpdateLastKnownDefaultRouteInterface(name) }
