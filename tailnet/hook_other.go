//go:build !android

package tailnet

import "sync/atomic"

var (
	socketHookEnables  atomic.Int64
	lastDefaultRouteIf atomic.Pointer[string]
)

// installSocketHook does nothing off Android, where the package only runs its tests.
func installSocketHook() {}

func enableSocketHook() { socketHookEnables.Add(1) }

func updateDefaultRouteInterface(ifName string) {
	lastDefaultRouteIf.Store(&ifName)
}
