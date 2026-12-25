// Package tailnet is the app's Tailscale node: the official tailscale.com tsnet library, with
// the few hooks Android needs, behind an API gomobile can bind.
//
// The node runs in userspace (gVisor netstack), so it needs neither VpnService nor the
// Tailscale app. The app reaches the tailnet through a SOCKS5 proxy on loopback, which dials
// through the node; tailnet names are MagicDNS names the node resolves itself.
package tailnet

import (
	"context"
	"crypto/rand"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"golang.org/x/sys/unix"
	"tailscale.com/ipn"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/net/netmon"
	"tailscale.com/net/socks5"
	"tailscale.com/tailcfg"
	"tailscale.com/tsnet"
	"tailscale.com/types/logger"
)

// Platform is what the app provides: what Go cannot find out on Android by itself, and where the
// node's news goes. Implemented in Kotlin.
type Platform interface {
	// Interfaces describes the phone's network interfaces as a JSON array of
	// {"name", "index", "mtu", "up", "loopback", "pointToPoint", "multicast", "addrs": ["ip/len"]}.
	// Go cannot list them itself: Android keeps netlink from apps.
	Interfaces() string

	// BindUDP binds a UDP socket the node is about to use to the network under any VPN on the
	// phone, so its holes are punched from the phone's own address. An error leaves the socket on
	// the default route.
	BindUDP(fd int32) error

	// Log receives one line of the node's own log.
	Log(line string)

	// StateChanged is told the node's state changed; it then asks [Node.State].
	StateChanged()
}

// The platform hooks are process-wide in tailscale.com, so they read the registered platform
// shared by the built-in Tailscale node and pairing tunnels.
var platformHook atomic.Pointer[Platform]

func registerPlatform(p Platform) {
	if p == nil {
		platformHook.Store(nil)
		return
	}
	platformHook.Store(&p)
}

func activePlatform() Platform {
	if p := platformHook.Load(); p != nil {
		return *p
	}
	return nil
}

var installOnce sync.Once

// netnsMu serializes tailcat's engine-init window (where tailcat calls process-wide
// netns.SetEnabled(false) before wgengine.NewUserspaceEngine re-enables it) against
// other tailcat dials and tsnet socket setup/rebind.
var netnsMu sync.RWMutex

func install() {
	installOnce.Do(func() {
		netmon.RegisterInterfaceGetter(interfaces)
		installSocketHook()
	})
}

// Node is one running Tailscale node and its local SOCKS5 proxy.
type Node struct {
	platform      Platform
	server        *tsnet.Server
	proxy         net.Listener
	proxyPassword string
	ctx           context.Context
	cancel        context.CancelFunc
	closed        atomic.Bool
	verbose       bool
}

// Start brings the node up with its state in dir - the login lives there, so it survives a
// restart - and opens the proxy. The node asks for an interactive login when needed, whose URL
// [Node.State] reports. controlURL may be empty to use Tailscale's control plane.
func Start(dir, hostname, controlURL string, platform Platform, verbose bool) (*Node, error) {
	if platform == nil {
		return nil, errors.New("tailnet: no platform")
	}
	registerPlatform(platform)
	install()
	if err := useAppDirs(dir); err != nil {
		return nil, err
	}
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return nil, err
	}
	ctx, cancel := context.WithCancel(context.Background())
	n := &Node{
		platform:      platform,
		proxy:         ln,
		proxyPassword: rand.Text(),
		ctx:           ctx,
		cancel:        cancel,
		verbose:       verbose,
	}
	logf := logger.Discard
	if verbose {
		logf = func(format string, args ...any) { platform.Log(fmt.Sprintf(format, args...)) }
	}
	n.server = &tsnet.Server{
		Dir:        dir,
		Hostname:   hostname,
		ControlURL: controlURL,
		Logf:       logf,
		UserLogf:   logf,
	}
	netnsMu.RLock()
	err = n.server.Start()
	netnsMu.RUnlock()
	if err != nil {
		n.Close()
		return nil, err
	}
	proxy := n.socksServer()
	go proxy.Serve(ln)

	go n.watch(n.ctx)
	return n, nil
}

// ProxyPassword authenticates app sockets to this running node.
func (n *Node) ProxyPassword() string { return n.proxyPassword }

func (n *Node) socksServer() *socks5.Server {
	logf := logger.Discard
	if n.verbose {
		logf = func(format string, args ...any) { n.platform.Log("socks: " + fmt.Sprintf(format, args...)) }
	}
	return newLoopbackSocksServer(n.proxyPassword, logf, &n.closed, "tailnet: node closed", n.ctx, n.server.Dial)
}

func newLoopbackSocksServer(password string, logf logger.Logf, closed *atomic.Bool, closedMsg string, parentCtx context.Context, dial func(context.Context, string, string) (net.Conn, error)) *socks5.Server {
	return &socks5.Server{
		Username: "rexpocket",
		Password: password,
		Logf:     logf,
		Dialer: func(ctx context.Context, network, addr string) (net.Conn, error) {
			if closed.Load() {
				return nil, errors.New(closedMsg)
			}
			dialCtx, release, err := bindContext(ctx, parentCtx)
			if err != nil {
				return nil, err
			}
			defer release()
			return dial(dialCtx, network, addr)
		},
	}
}

func listenerPort(ln net.Listener) int32 {
	if ln == nil {
		return 0
	}
	return int32(ln.Addr().(*net.TCPAddr).Port)
}

var (
	appDirsMu      sync.Mutex
	managedAppDirs = map[string]string{}
)

// useAppDirs gives the node somewhere to write besides its state file. An Android app process has
// no $HOME or $TMPDIR and runs in "/", so tailscale.com's own fallbacks for its log state -
// the user cache, the working directory, a temp directory - all fail, and it panics. Everything
// goes under the app's private state directory instead.
func useAppDirs(dir string) error {
	appDirsMu.Lock()
	defer appDirsMu.Unlock()
	if dir != "" {
		if err := os.MkdirAll(dir, 0o700); err != nil {
			return fmt.Errorf("tailnet: dir: %w", err)
		}
	}
	for env, sub := range map[string]string{"TS_LOGS_DIR": "logs", "TMPDIR": "tmp", "HOME": "home"} {
		cur := os.Getenv(env)
		if cur != "" && cur != managedAppDirs[env] {
			continue
		}
		path := filepath.Join(dir, sub)
		if err := os.MkdirAll(path, 0o700); err != nil {
			return fmt.Errorf("tailnet: %s: %w", env, err)
		}
		os.Setenv(env, path)
		managedAppDirs[env] = path
	}
	return nil
}

// ProxyPort is the loopback port of the SOCKS5 proxy into the tailnet.
func (n *Node) ProxyPort() int32 { return listenerPort(n.proxy) }

func bindContext(ctx, parent context.Context) (context.Context, func(), error) {
	if parent == nil {
		return ctx, func() {}, nil
	}
	if err := parent.Err(); err != nil {
		return nil, nil, err
	}
	bound, cancel := context.WithCancel(ctx)
	stop := context.AfterFunc(parent, cancel)
	return bound, func() {
		stop()
		cancel()
	}, nil
}

func sleepCtx(ctx context.Context, d time.Duration) bool {
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return false
	case <-timer.C:
		return true
	}
}

// State is the node's state as JSON: {"backendState", "authUrl", "tailnet",
// "peers": [{"dnsName", "hostName", "ips": [...]}]}.
func (n *Node) State() (string, error) {
	if n.closed.Load() {
		return "", errors.New("tailnet: node closed")
	}
	lc, err := n.server.LocalClient()
	if err != nil {
		return "", err
	}
	ctx, cancel := context.WithTimeout(n.ctx, 5*time.Second)
	defer cancel()
	st, err := lc.Status(ctx)
	if err != nil {
		return "", err
	}
	out := state{BackendState: st.BackendState, AuthURL: st.AuthURL}
	if st.CurrentTailnet != nil {
		out.Tailnet = st.CurrentTailnet.Name
	}
	if len(st.Peer) > 0 {
		out.Peers = make([]peer, 0, len(st.Peer))
		for _, p := range st.Peer {
			out.Peers = append(out.Peers, peer{
				DNSName:  strings.TrimSuffix(p.DNSName, "."),
				HostName: p.HostName,
				IPs:      addrs(p.TailscaleIPs),
			})
		}
	}
	b, err := json.Marshal(out)
	return string(b), err
}

// Ping sends one disco ping to ip and reports how it went as JSON: {"latencyMs", "endpoint",
// "peerRelay", "derpRegionId", "derpRegionCode", "error"}. The path the ping took - direct, a peer
// relay, or a DERP server - is the path traffic takes.
func (n *Node) Ping(ip string, timeoutMillis int32) (string, error) {
	if n.closed.Load() {
		return "", errors.New("tailnet: node closed")
	}
	if timeoutMillis <= 0 {
		timeoutMillis = 1000
	}
	addr, err := netip.ParseAddr(ip)
	if err != nil {
		return "", err
	}
	lc, err := n.server.LocalClient()
	if err != nil {
		return "", err
	}
	ctx, cancel := context.WithTimeout(n.ctx, time.Duration(timeoutMillis)*time.Millisecond)
	defer cancel()
	res, err := lc.Ping(ctx, addr, tailcfg.PingDisco)
	if err != nil {
		return "", err
	}
	b, err := json.Marshal(pingResult(res))
	return string(b), err
}

// NetworkChanged tells the node the phone's network changed under it. Android gives apps no
// netlink, so the node's own monitor only polls every few minutes; without this a switch from
// Wi-Fi to mobile data would leave it on dead sockets until then.
func (n *Node) NetworkChanged() {
	if n.closed.Load() || n.server == nil {
		return
	}
	sys := n.server.Sys()
	if sys == nil {
		return
	}
	if nm, ok := sys.NetMon.GetOK(); ok && nm != nil {
		done := make(chan struct{}, 1)
		unreg := nm.RegisterChangeCallback(func(*netmon.ChangeDelta) {
			select {
			case done <- struct{}{}:
			default:
			}
		})
		nm.InjectEvent()
		timer := time.NewTimer(1500 * time.Millisecond)
		select {
		case <-done:
		case <-timer.C:
		case <-n.ctx.Done():
			timer.Stop()
			unreg()
			return
		}
		timer.Stop()
		unreg()
	}
	if n.closed.Load() {
		return
	}
	// Rebind gives magicsock fresh sockets on the new network and drops DERP TCP streams bound to
	// vanished interface IPs; ReSTUN finds the new endpoints.
	if mc, ok := sys.MagicSock.GetOK(); ok && mc != nil {
		netnsMu.RLock()
		mc.Rebind()
		mc.ReSTUN("network-changed")
		netnsMu.RUnlock()
	}
}

// Close stops the proxy and the node.
func (n *Node) Close() {
	if n.closed.Swap(true) {
		return
	}
	if n.cancel != nil {
		n.cancel()
	}
	if n.proxy != nil {
		n.proxy.Close()
	}
	if n.server != nil {
		n.server.Close()
	}
}

// watch tells the platform whenever the IPN bus says something changed: the state, a login URL,
// a new netmap.
func (n *Node) watch(ctx context.Context) {
	lc, err := n.server.LocalClient()
	if err != nil {
		return
	}
	for ctx.Err() == nil {
		w, err := lc.WatchIPNBus(ctx, ipn.NotifyInitialState|ipn.NotifyPeerChanges)
		if err == nil {
			for {
				note, err := w.Next()
				if err != nil {
					break
				}
				// The state, a login URL, the node itself, or the peers it can reach: each is a reason
				// to read the status again. Engine counters are left out; they tick constantly.
				if !n.closed.Load() && (note.State != nil || note.BrowseToURL != nil || note.LoginFinished != nil ||
					note.SelfChange != nil || len(note.PeersChanged) > 0 || len(note.PeersRemoved) > 0) {
					n.platform.StateChanged()
				}
			}
			w.Close()
		}
		if !sleepCtx(ctx, time.Second) {
			return
		}
	}
}

type state struct {
	BackendState string `json:"backendState"`
	AuthURL      string `json:"authUrl"`
	Tailnet      string `json:"tailnet"`
	Peers        []peer `json:"peers"`
}

type peer struct {
	DNSName  string   `json:"dnsName"`
	HostName string   `json:"hostName"`
	IPs      []string `json:"ips"`
}

type ping struct {
	LatencyMs      float64 `json:"latencyMs"`
	Endpoint       string  `json:"endpoint"`
	PeerRelay      string  `json:"peerRelay"`
	DERPRegionID   int64   `json:"derpRegionId"`
	DERPRegionCode string  `json:"derpRegionCode"`
	Error          string  `json:"error"`
}

func pingResult(r *ipnstate.PingResult) ping {
	return ping{
		LatencyMs:      r.LatencySeconds * 1000,
		Endpoint:       r.Endpoint,
		PeerRelay:      r.PeerRelay,
		DERPRegionID:   int64(r.DERPRegionID),
		DERPRegionCode: r.DERPRegionCode,
		Error:          r.Err,
	}
}

func addrs(list []netip.Addr) []string {
	out := make([]string, 0, len(list))
	for _, a := range list {
		out = append(out, a.String())
	}
	return out
}

// interfaces is netmon's interface getter: the platform's description, turned into what Go's
// net package would have returned had Android let it look.
func interfaces() ([]netmon.Interface, error) {
	p := activePlatform()
	if p == nil {
		return nil, errors.New("tailnet: no platform")
	}
	var described []struct {
		Name         string   `json:"name"`
		Index        int      `json:"index"`
		MTU          int      `json:"mtu"`
		Up           bool     `json:"up"`
		Default      bool     `json:"default"`
		Loopback     bool     `json:"loopback"`
		PointToPoint bool     `json:"pointToPoint"`
		Multicast    bool     `json:"multicast"`
		Addrs        []string `json:"addrs"`
	}
	if err := json.Unmarshal([]byte(p.Interfaces()), &described); err != nil {
		return nil, err
	}
	var defaultIf string
	out := make([]netmon.Interface, 0, len(described))
	for _, d := range described {
		if d.Default && defaultIf == "" {
			defaultIf = d.Name
		}
		var flags net.Flags
		if d.Up {
			flags |= net.FlagUp | net.FlagRunning
		}
		if d.Loopback {
			flags |= net.FlagLoopback
		}
		if d.PointToPoint {
			flags |= net.FlagPointToPoint
		}
		if d.Multicast {
			flags |= net.FlagMulticast
		}
		alt := make([]net.Addr, 0, len(d.Addrs))
		for _, s := range d.Addrs {
			p, err := netip.ParsePrefix(s)
			if err != nil {
				continue
			}
			alt = append(alt, &net.IPNet{IP: p.Addr().AsSlice(), Mask: net.CIDRMask(p.Bits(), p.Addr().BitLen())})
		}
		out = append(out, netmon.Interface{
			Interface: &net.Interface{Name: d.Name, Index: d.Index, MTU: d.MTU, Flags: flags},
			AltAddrs:  alt,
		})
	}
	updateDefaultRouteInterface(defaultIf)
	return out, nil
}

// bindUDP is netns's Android hook, called for every socket the node opens. Only UDP is bound to
// the network under a VPN: a hole punched through a proxy VPN opens on the proxy's address and
// every packet falls back to DERP. TCP - the control plane, DERP itself - keeps the default
// route, because where tailscale.com is blocked, the VPN is what reaches it at all.
func bindUDP(fd int) error {
	p := activePlatform()
	if p == nil {
		return nil
	}
	kind, err := unix.GetsockoptInt(fd, unix.SOL_SOCKET, unix.SO_TYPE)
	if err != nil || kind != unix.SOCK_DGRAM {
		return nil
	}
	if err := p.BindUDP(int32(fd)); err != nil {
		// Not fatal: the socket keeps the default route, which still works through DERP.
		p.Log("a UDP socket stays on the default route: " + err.Error())
	}
	return nil
}
