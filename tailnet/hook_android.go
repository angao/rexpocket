//go:build android

package tailnet

import (
	"tailscale.com/net/netmon"
	"tailscale.com/net/netns"
)

// installSocketHook hands every socket the node opens to bindUDP before it connects.
func installSocketHook() { netns.SetAndroidBindToNetworkFunc(bindUDP) }

// enableSocketHook re-enables netns after tailcat's engine setup disables it process-wide, so
// UDP hole-punch sockets opened by paired tunnels and the built-in node still run through bindUDP.
func enableSocketHook() { netns.SetEnabled(true) }

// updateDefaultRouteInterface records Android's active underlying interface for netmon.DefaultRoute.
func updateDefaultRouteInterface(ifName string) {
	netmon.UpdateLastKnownDefaultRouteInterface(ifName)
}
