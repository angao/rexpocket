package tailnet

import (
	"context"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"slices"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"tailscale.com/health"
	"tailscale.com/net/netmon"
	"tailscale.com/net/tsdial"
	"tailscale.com/util/eventbus"
	"tailscale.com/util/usermetric"
	"tailscale.com/wgengine"
)

const sampleRexAddr = "rxAQEg4E09oEuWEvxt_7zdgXP_yfUkMAMkxplVOr4NRJF49hsCIPa0sCgAqnfYX4pO_yASf65h8agfdq50kj8s1TTe6iUMAyA_tQ4Im7Aj5AkiDsZK-9EW43lb4ezrU4gQPV7sfcjwcAQEA-sD_A"

func TestParseAndEncodeRexAddress(t *testing.T) {
	addr, err := parseRexAddress(sampleRexAddr)
	if err != nil {
		t.Fatalf("parseRexAddress failed: %v", err)
	}
	serverBytes, err := addr.ServerKey.MarshalBinary()
	if err != nil {
		t.Fatal(err)
	}
	if got, want := hex.EncodeToString(serverBytes), "e04d3da04b9612fc6dffbcdd8173ffc9f524300324c699553abe0d449178f61b"; got != want {
		t.Errorf("serverKey = %s, want %s", got, want)
	}
	discoBytes, err := addr.DiscoKey.MarshalBinary()
	if err != nil {
		t.Fatal(err)
	}
	if got, want := hex.EncodeToString(discoBytes), "f6b4b02800aa77d85f8a4eff20127fae61f1a81f76ae74923f2cd534deea250c"; got != want {
		t.Errorf("discoKey = %s, want %s", got, want)
	}
	pskBytes, err := addr.PresharedKey.MarshalBinary()
	if err != nil {
		t.Fatal(err)
	}
	if got, want := hex.EncodeToString(pskBytes), "3fb50e089bb023e409220ec64afbd116e3795be1eceb5388103d5eec7dc8f070"; got != want {
		t.Errorf("psk = %s, want %s", got, want)
	}
	if !slices.Equal(addr.Relays, []uint16{1003, 1020}) {
		t.Errorf("relays = %v, want [1003 1020]", addr.Relays)
	}

	reencoded, err := encodeRexAddress(addr)
	if err != nil {
		t.Fatalf("encodeRexAddress failed: %v", err)
	}
	if reencoded != sampleRexAddr {
		t.Errorf("round-trip mismatch:\n got: %s\nwant: %s", reencoded, sampleRexAddr)
	}
}

func TestParseRexAddressRejectsInvalid(t *testing.T) {
	for _, bad := range []string{
		"",
		"tc1234",
		"rx",
		"rx!!!",
		"rxAg", // version 2
	} {
		if _, err := parseRexAddress(bad); err == nil {
			t.Errorf("expected error for %q", bad)
		}
	}
}

func TestRelayStoreFetchAndCache(t *testing.T) {
	hits := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits++
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(relayListResponse{
			MaxAgeSeconds: 3600,
			Relays: []relayEntry{
				{ID: 1003, Name: "Singapore", Host: "derp3e.tailscale.com", State: "active"},
				{ID: 1020, Name: "Hong Kong", Host: "derp20b.tailscale.com", State: "active"},
			},
		})
	}))
	defer srv.Close()

	dir := t.TempDir()
	store := &relayStore{url: srv.URL, dir: dir, http: srv.Client()}

	relays, err := store.resolve(context.Background(), []uint16{1003, 1020})
	if err != nil {
		t.Fatalf("resolve failed: %v", err)
	}
	if len(relays) != 2 || relays[0].Host != "derp3e.tailscale.com" || relays[1].Host != "derp20b.tailscale.com" {
		t.Fatalf("unexpected relays: %+v", relays)
	}
	if hits != 1 {
		t.Fatalf("hits = %d, want 1", hits)
	}

	// Second call hits memory cache.
	if _, err := store.resolve(context.Background(), []uint16{1003}); err != nil {
		t.Fatal(err)
	}
	if hits != 1 {
		t.Fatalf("hits after cache = %d, want 1", hits)
	}

	// Fresh store reads disk cache without network.
	srv.Close()
	store2 := &relayStore{url: srv.URL, dir: dir, http: srv.Client()}
	relays2, err := store2.resolve(context.Background(), []uint16{1020})
	if err != nil {
		t.Fatalf("disk cache fallback failed: %v", err)
	}
	if len(relays2) != 1 || relays2[0].ID != 1020 {
		t.Fatalf("unexpected disk relays: %+v", relays2)
	}
}

func TestPairLogfFiltersVerboseLines(t *testing.T) {
	var got []string
	logf := pairLogf(true, func(line string) { got = append(got, line) })
	logf("[v1] Accept: TCP{a > b} 72 tcp non-syn")
	logf("wg: [v2] peer(4E09) - Receiving keepalive packet")
	logf("netcheck: [v1] report: udp=true")
	logf("NetworkMap: {SelfNode: ...}")
	logf("magicsock: disco: node [4E09o] now using 10.4.32.164:62594 via=direct")
	if !slices.Equal(got, []string{"magicsock: disco: node [4E09o] now using 10.4.32.164:62594 via=direct"}) {
		t.Fatalf("got %q", got)
	}
}

func TestResolveRelaysSkipsSecondFetchAfterFreshNetworkFetch(t *testing.T) {
	hits := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits++
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(relayListResponse{
			MaxAgeSeconds: 3600,
			Relays:        []relayEntry{{ID: 1003, Name: "Singapore", Host: "derp3e.tailscale.com", State: "active"}},
		})
	}))
	defer srv.Close()

	store := &relayStore{url: srv.URL, dir: t.TempDir(), http: srv.Client()}
	relays, err := store.resolve(context.Background(), []uint16{1003, 9999})
	if err != nil {
		t.Fatalf("resolve failed: %v", err)
	}
	if len(relays) != 1 || relays[0].ID != 1003 {
		t.Fatalf("unexpected relays: %+v", relays)
	}
	if hits != 1 {
		t.Fatalf("hits = %d, want 1 (no immediate duplicate refresh)", hits)
	}
}

type fakeTunnelClient struct {
	dialFn func(ctx context.Context, port uint16) (net.Conn, error)
	closed atomic.Int32
}

func (f *fakeTunnelClient) DialTCPPort(ctx context.Context, port uint16) (net.Conn, error) {
	if f.dialFn != nil {
		return f.dialFn(ctx, port)
	}
	return nil, errors.New("dial not stubbed")
}

func (f *fakeTunnelClient) Close() error {
	f.closed.Add(1)
	return nil
}

func TestPairedTunnelSingleFlightAndCallerTimeoutDecoupling(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	var connects atomic.Int32
	started := make(chan struct{})
	release := make(chan struct{})
	fake := &fakeTunnelClient{
		dialFn: func(ctx context.Context, port uint16) (net.Conn, error) {
			return nil, errors.New("port 81 ignored")
		},
	}

	tun := &PairedTunnel{
		ctx:    ctx,
		cancel: cancel,
		connectFn: func(bootCtx context.Context, addr rexAddress) (tunnelClient, error) {
			if connects.Add(1) == 1 {
				close(started)
			}
			select {
			case <-release:
				return fake, nil
			case <-bootCtx.Done():
				return nil, bootCtx.Err()
			}
		},
	}
	defer tun.Close()

	// Caller 1 has a short timeout (simulating socks5's 5s limit) and times out while
	// bootstrap is still running; bootstrap must NOT be cancelled.
	shortCtx, shortCancel := context.WithTimeout(context.Background(), 30*time.Millisecond)
	defer shortCancel()
	if _, err := tun.ensureClient(shortCtx); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("caller 1 err = %v, want DeadlineExceeded", err)
	}
	<-started

	// Two concurrent callers share the exact same in-flight bootstrap.
	var wg sync.WaitGroup
	errs := make(chan error, 2)
	clients := make(chan tunnelClient, 2)
	for range 2 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			c, err := tun.ensureClient(context.Background())
			if err != nil {
				errs <- err
				return
			}
			clients <- c
		}()
	}

	close(release)
	wg.Wait()
	close(errs)
	close(clients)

	for err := range errs {
		t.Fatalf("concurrent ensureClient failed: %v", err)
	}
	for c := range clients {
		if c != fake {
			t.Fatalf("got unexpected client instance")
		}
	}
	if got := connects.Load(); got != 1 {
		t.Fatalf("connectFn called %d times, want 1", got)
	}
}

func TestPairedTunnelDialErrorPreservesSharedClientUntilReset(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	var connects atomic.Int32
	var port80Calls atomic.Int32
	fake1 := &fakeTunnelClient{
		dialFn: func(ctx context.Context, port uint16) (net.Conn, error) {
			if port == rexRelayUpdatePort {
				return nil, errors.New("no relay updates")
			}
			if port80Calls.Add(1) == 1 {
				return nil, context.DeadlineExceeded
			}
			c1, c2 := net.Pipe()
			_ = c2.Close()
			return c1, nil
		},
	}
	fake2 := &fakeTunnelClient{}

	tun := &PairedTunnel{
		ctx:           ctx,
		cancel:        cancel,
		proxyPassword: "secret",
		connectFn: func(bootCtx context.Context, addr rexAddress) (tunnelClient, error) {
			if connects.Add(1) == 1 {
				return fake1, nil
			}
			return fake2, nil
		},
	}
	defer tun.Close()

	dialer := tun.socksServer().Dialer
	if _, err := dialer(context.Background(), "tcp", "rex.paired:80"); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("first dial err = %v, want DeadlineExceeded", err)
	}
	if fake1.closed.Load() != 0 {
		t.Fatalf("single dial error closed shared client (closed=%d)", fake1.closed.Load())
	}

	conn, err := dialer(context.Background(), "tcp", "rex.paired:80")
	if err != nil {
		t.Fatalf("second dial failed: %v", err)
	}
	_ = conn.Close()
	if connects.Load() != 1 {
		t.Fatalf("connectFn called %d times, want 1", connects.Load())
	}

	tun.Reset()
	deadline := time.Now().Add(time.Second)
	for fake1.closed.Load() != 1 && time.Now().Before(deadline) {
		time.Sleep(time.Millisecond)
	}
	if fake1.closed.Load() != 1 {
		t.Fatalf("Reset did not close client (closed=%d)", fake1.closed.Load())
	}
	got, err := tun.ensureClient(context.Background())
	if err != nil {
		t.Fatalf("ensureClient after Reset failed: %v", err)
	}
	if got != fake2 || connects.Load() != 2 {
		t.Fatalf("expected fresh client after Reset, connects=%d", connects.Load())
	}
}

type testPairingCallback struct {
	mu     sync.Mutex
	states []pairingStatePayload
	notify chan pairingStatePayload
}

func (c *testPairingCallback) OnState(stateJSON string) {
	var p pairingStatePayload
	if err := json.Unmarshal([]byte(stateJSON), &p); err != nil {
		return
	}
	c.mu.Lock()
	c.states = append(c.states, p)
	c.mu.Unlock()
	select {
	case c.notify <- p:
	default:
	}
}

func (c *testPairingCallback) Log(string) {}

func TestPairSessionExchangeAndCancel(t *testing.T) {
	t.Run("waiting_to_allowed", func(t *testing.T) {
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			w.Header().Set("Content-Type", "application/json")
			switch r.Method {
			case http.MethodPost:
				_ = json.NewEncoder(w).Encode(exchangeReply{State: "waiting", Code: "123456"})
			case http.MethodGet:
				_ = json.NewEncoder(w).Encode(exchangeReply{State: "allowed"})
			}
		}))
		defer srv.Close()

		ctx, cancel := context.WithCancel(context.Background())
		defer cancel()
		cb := &testPairingCallback{notify: make(chan pairingStatePayload, 8)}
		ps := &PairSession{ctx: ctx, cancel: cancel, cb: cb}
		ps.runExchange(srv.Client(), nil, srv.URL+"/pair", sampleRexAddr, "privkey:test", "tok12345678", "Pixel")

		cb.mu.Lock()
		defer cb.mu.Unlock()
		if len(cb.states) != 2 || cb.states[0].State != "waiting" || cb.states[0].Code != "123456" {
			t.Fatalf("unexpected states: %+v", cb.states)
		}
		if cb.states[1].State != "allowed" || cb.states[1].ClientKey != "privkey:test" || cb.states[1].Address != sampleRexAddr {
			t.Fatalf("unexpected allowed payload: %+v", cb.states[1])
		}
	})

	t.Run("cancel_while_waiting_sends_delete", func(t *testing.T) {
		deleted := make(chan struct{})
		releaseGet := make(chan struct{})
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			w.Header().Set("Content-Type", "application/json")
			switch r.Method {
			case http.MethodPost:
				_ = json.NewEncoder(w).Encode(exchangeReply{State: "waiting", Code: "654321"})
			case http.MethodGet:
				select {
				case <-releaseGet:
				case <-r.Context().Done():
				}
			case http.MethodDelete:
				close(deleted)
				close(releaseGet)
				w.WriteHeader(http.StatusNoContent)
			}
		}))
		defer srv.Close()

		ctx, cancel := context.WithCancel(context.Background())
		defer cancel()
		cb := &testPairingCallback{notify: make(chan pairingStatePayload, 8)}
		ps := &PairSession{ctx: ctx, cancel: cancel, cb: cb}
		done := make(chan struct{})
		go func() {
			defer close(done)
			ps.runExchange(srv.Client(), nil, srv.URL+"/pair", sampleRexAddr, "privkey:test", "tok12345678", "Pixel")
		}()

		select {
		case st := <-cb.notify:
			if st.State != "waiting" {
				t.Fatalf("state = %q, want waiting", st.State)
			}
		case <-time.After(2 * time.Second):
			t.Fatal("timed out waiting for waiting state")
		}

		ps.Cancel()
		select {
		case <-deleted:
		case <-time.After(2 * time.Second):
			t.Fatal("Cancel did not send DELETE /pair")
		}
		select {
		case <-done:
		case <-time.After(2 * time.Second):
			t.Fatal("runExchange did not exit after Cancel")
		}
	})

	t.Run("cancel_closes_conn_at_most_once", func(t *testing.T) {
		releaseGet := make(chan struct{})
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			w.Header().Set("Content-Type", "application/json")
			switch r.Method {
			case http.MethodPost:
				_ = json.NewEncoder(w).Encode(exchangeReply{State: "waiting", Code: "111222"})
			case http.MethodGet:
				select {
				case <-releaseGet:
					_ = json.NewEncoder(w).Encode(exchangeReply{State: "none"})
				case <-r.Context().Done():
				}
			case http.MethodDelete:
				close(releaseGet)
				w.WriteHeader(http.StatusNoContent)
			}
		}))
		defer srv.Close()

		ctx, cancel := context.WithCancel(context.Background())
		defer cancel()
		cb := &testPairingCallback{notify: make(chan pairingStatePayload, 8)}
		ps := &PairSession{ctx: ctx, cancel: cancel, cb: cb}
		var closes atomic.Int32
		done := make(chan struct{})
		go func() {
			defer close(done)
			ps.runExchange(srv.Client(), func() error {
				closes.Add(1)
				return nil
			}, srv.URL+"/pair", sampleRexAddr, "privkey:test", "tok12345678", "Pixel")
		}()

		select {
		case <-cb.notify:
		case <-time.After(2 * time.Second):
			t.Fatal("timed out waiting for waiting state")
		}
		ps.Cancel()
		select {
		case <-done:
		case <-time.After(2 * time.Second):
			t.Fatal("runExchange did not exit")
		}
		// Allow Cancel's DELETE goroutine to finish too.
		time.Sleep(50 * time.Millisecond)
		if got := closes.Load(); got != 1 {
			t.Fatalf("closeConn called %d times, want 1", got)
		}
	})
}

func TestRelayStoreSingleFlightCoalescesConcurrentFetches(t *testing.T) {
	var hits atomic.Int32
	gate := make(chan struct{})
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		<-gate
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(relayListResponse{
			MaxAgeSeconds: 3600,
			Relays:        []relayEntry{{ID: 1003, Name: "SG", Host: "derp3e.tailscale.com", State: "active"}},
		})
	}))
	defer srv.Close()

	store := &relayStore{url: srv.URL, dir: t.TempDir(), http: srv.Client()}
	var wg sync.WaitGroup
	errs := make(chan error, 4)
	for range 4 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			relays, err := store.resolve(context.Background(), []uint16{1003})
			if err != nil || len(relays) != 1 {
				errs <- errors.New("unexpected resolve result")
			}
		}()
	}
	time.Sleep(30 * time.Millisecond)
	close(gate)
	wg.Wait()
	close(errs)
	for err := range errs {
		t.Fatal(err)
	}
	if got := hits.Load(); got != 1 {
		t.Fatalf("hits = %d, want 1", got)
	}
}

type testRelayCallback struct {
	updates chan string
}

func (c *testRelayCallback) OnRelaysUpdated(addr string) {
	select {
	case c.updates <- addr:
	default:
	}
}

func (c *testRelayCallback) Log(string) {}

func TestPairedTunnelWatchRelayUpdatesReconnectsAfterEOF(t *testing.T) {
	addr, err := parseRexAddress(sampleRexAddr)
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	cb := &testRelayCallback{updates: make(chan string, 4)}
	var dials atomic.Int32
	fake := &fakeTunnelClient{
		dialFn: func(ctx context.Context, port uint16) (net.Conn, error) {
			n := dials.Add(1)
			c1, c2 := net.Pipe()
			go func() {
				defer c2.Close()
				if n == 1 {
					_, _ = c2.Write([]byte("{\"relays\":[1004]}\n"))
				} else {
					_, _ = c2.Write([]byte("{\"relays\":[1005]}\n"))
					<-ctx.Done()
				}
			}()
			return c1, nil
		},
	}
	tun := &PairedTunnel{ctx: ctx, cancel: cancel, addr: addr, cb: cb}
	go tun.watchRelayUpdates(ctx, fake)

	for _, want := range []uint16{1004, 1005} {
		select {
		case raw := <-cb.updates:
			got, err := parseRexAddress(raw)
			if err != nil || !slices.Equal(got.Relays, []uint16{want}) {
				t.Fatalf("got relays %v (err=%v), want [%d]", got.Relays, err, want)
			}
		case <-time.After(3 * time.Second):
			t.Fatalf("timed out waiting for relay %d", want)
		}
	}
	tun.Close()
}

func TestPairedTunnelWatchRelayUpdatesBacksOffOnImmediateEOF(t *testing.T) {
	addr, err := parseRexAddress(sampleRexAddr)
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	var timestamps []time.Time
	var mu sync.Mutex
	reached := make(chan struct{})
	fake := &fakeTunnelClient{
		dialFn: func(ctx context.Context, port uint16) (net.Conn, error) {
			mu.Lock()
			timestamps = append(timestamps, time.Now())
			n := len(timestamps)
			mu.Unlock()
			if n == 3 {
				close(reached)
			}
			c1, c2 := net.Pipe()
			_ = c2.Close() // immediate EOF with no updates
			return c1, nil
		},
	}
	tun := &PairedTunnel{ctx: ctx, cancel: cancel, addr: addr}
	go tun.watchRelayUpdates(ctx, fake)

	select {
	case <-reached:
	case <-time.After(5 * time.Second):
		t.Fatal("timed out waiting for 3 reconnect attempts")
	}
	tun.Close()

	mu.Lock()
	defer mu.Unlock()
	gap1 := timestamps[1].Sub(timestamps[0])
	gap2 := timestamps[2].Sub(timestamps[1])
	if gap1 < 800*time.Millisecond || gap2 < 1600*time.Millisecond {
		t.Fatalf("expected exponential backoff (~1s then ~2s) on immediate EOF, got gap1=%v gap2=%v", gap1, gap2)
	}
}

func TestRaceTailcatReturnsWinnerWithoutWaitingForSlowRelay(t *testing.T) {
	relays := []relayEntry{
		{ID: 1003, Host: "fast.example"},
		{ID: 1020, Host: "slow.example"},
	}
	fastClient := &fakeTunnelClient{}
	slowClient := &fakeTunnelClient{}
	slowStarted := make(chan struct{})
	slowCanceled := make(chan struct{})
	releaseSlow := make(chan struct{})

	start := time.Now()
	winner, err := raceTailcat(context.Background(), relays, func(ctx context.Context, r relayEntry) (tunnelClient, error) {
		if r.ID == 1003 {
			return fastClient, nil
		}
		close(slowStarted)
		<-ctx.Done()
		close(slowCanceled)
		<-releaseSlow
		// Simulate a client that finished connecting right as raceCtx cancelled.
		return slowClient, nil
	})
	elapsed := time.Since(start)
	if err != nil {
		t.Fatalf("raceTailcat failed: %v", err)
	}
	if winner != fastClient {
		t.Fatalf("got unexpected winner")
	}
	if elapsed > 200*time.Millisecond {
		t.Fatalf("raceTailcat blocked on slow relay (%v)", elapsed)
	}

	select {
	case <-slowStarted:
	case <-time.After(time.Second):
		t.Fatal("slow relay goroutine did not start")
	}
	select {
	case <-slowCanceled:
	case <-time.After(time.Second):
		t.Fatal("slow relay context was not cancelled after winner returned")
	}

	close(releaseSlow)
	deadline := time.Now().Add(time.Second)
	for slowClient.closed.Load() != 1 && time.Now().Before(deadline) {
		time.Sleep(5 * time.Millisecond)
	}
	if got := slowClient.closed.Load(); got != 1 {
		t.Fatalf("losing client closed %d times, want 1", got)
	}
	if got := fastClient.closed.Load(); got != 0 {
		t.Fatalf("winning client closed %d times, want 0", got)
	}
}

func TestRaceTailcatCancelsImmediatelyAndClosesLateClients(t *testing.T) {
	relays := []relayEntry{{ID: 1003, Host: "stuck.example"}}
	lateClient := &fakeTunnelClient{}
	release := make(chan struct{})

	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Millisecond)
	defer cancel()

	start := time.Now()
	client, err := raceTailcat(ctx, relays, func(dialCtx context.Context, r relayEntry) (tunnelClient, error) {
		<-release
		return lateClient, nil
	})
	if !errors.Is(err, context.DeadlineExceeded) || client != nil {
		t.Fatalf("got (%v, %v), want (nil, DeadlineExceeded)", client, err)
	}
	if elapsed := time.Since(start); elapsed > 200*time.Millisecond {
		t.Fatalf("raceTailcat blocked after ctx cancellation (%v)", elapsed)
	}

	close(release)
	deadline := time.Now().Add(time.Second)
	for lateClient.closed.Load() != 1 && time.Now().Before(deadline) {
		time.Sleep(5 * time.Millisecond)
	}
	if got := lateClient.closed.Load(); got != 1 {
		t.Fatalf("late client closed %d times, want 1", got)
	}
}

type panicStringer struct{}

func (panicStringer) String() string { panic("filtered log should not be formatted") }

func TestPairLogfSkipsFormattingFilteredFormat(t *testing.T) {
	var got []string
	logf := pairLogf(true, func(line string) { got = append(got, line) })
	logf("[v1] drop %v", panicStringer{})
	logf("wg: [v2] drop %v", panicStringer{})
	logf("NetworkMap: %v", panicStringer{})
	if len(got) != 0 {
		t.Fatalf("expected 0 logs, got %v", got)
	}
}

type blockingCloseClient struct {
	fakeTunnelClient
	closeStarted chan struct{}
	releaseClose chan struct{}
}

func (c *blockingCloseClient) Close() error {
	c.closed.Add(1)
	close(c.closeStarted)
	<-c.releaseClose
	return nil
}

func TestPairedTunnelResetDetachesSynchronouslyWithoutBlockingCaller(t *testing.T) {
	first := &blockingCloseClient{
		closeStarted: make(chan struct{}),
		releaseClose: make(chan struct{}),
	}
	second := &fakeTunnelClient{}
	var dials atomic.Int32
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	tunnel := &PairedTunnel{
		ctx:    ctx,
		cancel: cancel,
		connectFn: func(context.Context, rexAddress) (tunnelClient, error) {
			if dials.Add(1) == 1 {
				return first, nil
			}
			return second, nil
		},
	}

	c1, err := tunnel.ensureClient(context.Background())
	if err != nil || c1 != first {
		t.Fatalf("first ensureClient = (%v, %v), want first", c1, err)
	}

	// Reset must return immediately even while active.Close() is blocked, and immediately detach
	// first so the very next ensureClient() dials second instead of reusing first.
	doneReset := make(chan struct{})
	go func() {
		tunnel.Reset()
		close(doneReset)
	}()
	select {
	case <-doneReset:
	case <-time.After(time.Second):
		t.Fatal("Reset blocked waiting for active.Close()")
	}

	c2, err := tunnel.ensureClient(context.Background())
	if err != nil || c2 != second {
		t.Fatalf("post-reset ensureClient = (%v, %v), want second", c2, err)
	}
	<-first.closeStarted
	close(first.releaseClose)
}

func TestPairSessionCancelWaitsForDeleteBeforeClosingConn(t *testing.T) {
	pollReturned := make(chan struct{})
	deleteStarted := make(chan struct{})
	allowDeleteReply := make(chan struct{})
	var deleteSawClosedConn atomic.Bool
	var connClosed atomic.Bool

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.Method {
		case http.MethodPost:
			_ = json.NewEncoder(w).Encode(exchangeReply{State: "waiting", Code: "123456"})
		case http.MethodGet:
			// Return immediately once signaled so runExchange exits its loop right as Cancel runs.
			<-pollReturned
			_ = json.NewEncoder(w).Encode(exchangeReply{State: "waiting", Code: "123456"})
		case http.MethodDelete:
			close(deleteStarted)
			<-allowDeleteReply
			if connClosed.Load() {
				deleteSawClosedConn.Store(true)
			}
			w.WriteHeader(http.StatusOK)
		}
	}))
	defer srv.Close()

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	cb := &testPairingCallback{notify: make(chan pairingStatePayload, 8)}
	ps := &PairSession{ctx: ctx, cancel: cancel, cb: cb}
	exDone := make(chan struct{})
	go func() {
		defer close(exDone)
		ps.runExchange(srv.Client(), func() error {
			connClosed.Store(true)
			return nil
		}, srv.URL+"/pair", sampleRexAddr, "privkey:test", "tok", "Phone")
	}()

	select {
	case p := <-cb.notify:
		if p.State != "waiting" {
			t.Fatalf("state = %q, want waiting (err=%s)", p.State, p.Error)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for waiting state")
	}
	ps.Cancel()
	// Let doPairGet return immediately so runExchange reaches its defer while DELETE is in flight.
	close(pollReturned)
	<-deleteStarted
	time.Sleep(30 * time.Millisecond)
	if connClosed.Load() {
		t.Fatal("runExchange closed connection while Cancel's DELETE /pair was still in flight")
	}
	close(allowDeleteReply)
	<-exDone
	if deleteSawClosedConn.Load() {
		t.Fatal("DELETE /pair observed a closed connection")
	}
	if !connClosed.Load() {
		t.Fatal("expected connection to close after DELETE /pair finished")
	}
}

func TestRelayStoreStaleFallbackDoesNotRetryNetworkTwice(t *testing.T) {
	var hits atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		http.Error(w, "upstream down", http.StatusServiceUnavailable)
	}))
	defer srv.Close()

	stale := &cachedRelayList{
		FetchedAt: time.Now().Add(-2 * time.Hour),
		List: relayListResponse{
			MaxAgeSeconds: 3600,
			Relays:        []relayEntry{{ID: 1003, Name: "SG", Host: "derp3e.tailscale.com"}},
		},
	}
	stale.indexed = indexRelays(stale.List.Relays)

	store := &relayStore{url: srv.URL, http: srv.Client(), cached: stale}
	relays, err := store.resolve(context.Background(), []uint16{1003, 9999})
	if err != nil {
		t.Fatalf("resolve failed: %v", err)
	}
	if len(relays) != 1 || relays[0].ID != 1003 {
		t.Fatalf("unexpected relays: %+v", relays)
	}
	if got := hits.Load(); got != 1 {
		t.Fatalf("hits = %d, want 1", got)
	}
}

func TestRelayStoreResolveHonorsCanceledContext(t *testing.T) {
	stale := &cachedRelayList{
		FetchedAt: time.Now().Add(-2 * time.Hour),
		List: relayListResponse{
			MaxAgeSeconds: 3600,
			Relays:        []relayEntry{{ID: 1003, Name: "SG", Host: "derp3e.tailscale.com"}},
		},
	}
	stale.indexed = indexRelays(stale.List.Relays)

	store := &relayStore{url: "http://127.0.0.1:1/unused", http: http.DefaultClient, cached: stale}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()

	if _, err := store.resolve(ctx, []uint16{1003}); !errors.Is(err, context.Canceled) {
		t.Fatalf("err = %v, want context.Canceled", err)
	}
}

func TestPairedTunnelRunConnectDistinguishesResetFromClose(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	started := make(chan struct{})
	release := make(chan struct{})
	fake := &fakeTunnelClient{}

	tun := &PairedTunnel{
		ctx:    ctx,
		cancel: cancel,
		connectFn: func(context.Context, rexAddress) (tunnelClient, error) {
			close(started)
			<-release
			return fake, nil
		},
	}

	errCh := make(chan error, 1)
	go func() {
		_, err := tun.ensureClient(context.Background())
		errCh <- err
	}()

	<-started
	tun.Reset()
	close(release)

	err := <-errCh
	if err == nil || err.Error() != "pairing: tunnel reset" {
		t.Fatalf("err = %v, want pairing: tunnel reset", err)
	}
	if fake.closed.Load() != 1 {
		t.Fatalf("detached client closed %d times, want 1", fake.closed.Load())
	}
}

type cancelAfterReadConn struct {
	net.Conn
	cancel context.CancelFunc
}

func (c *cancelAfterReadConn) Read(p []byte) (int, error) {
	n, err := c.Conn.Read(p)
	if n > 0 {
		c.cancel()
	}
	return n, err
}

func TestPairedTunnelConsumeRelayUpdatesIgnoresAfterCtxCancel(t *testing.T) {
	addr, err := parseRexAddress(sampleRexAddr)
	if err != nil {
		t.Fatal(err)
	}
	cb := &testRelayCallback{updates: make(chan string, 2)}
	tun := &PairedTunnel{addr: addr, cb: cb}

	c1, c2 := net.Pipe()
	defer c2.Close()
	go func() {
		_, _ = c2.Write([]byte("{\"relays\":[1004]}\n"))
		_ = c2.Close()
	}()

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	// Cancel ctx right as scanner reads the line, exercising the post-scan ctx.Err() guard.
	tun.consumeRelayUpdates(ctx, &cancelAfterReadConn{Conn: c1, cancel: cancel})

	if !slices.Equal(tun.addr.Relays, addr.Relays) {
		t.Fatalf("addr relays mutated after cancel: got %v, want %v", tun.addr.Relays, addr.Relays)
	}
	select {
	case got := <-cb.updates:
		t.Fatalf("unexpected OnRelaysUpdated callback after cancel: %s", got)
	default:
	}
}

func TestPairSessionNonJSONErrorFailsImmediately(t *testing.T) {
	var gets atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == http.MethodPost {
			_ = json.NewEncoder(w).Encode(exchangeReply{State: "waiting", Code: "123456"})
			return
		}
		gets.Add(1)
		http.Error(w, "bad gateway", http.StatusBadGateway)
	}))
	defer srv.Close()

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	cb := &testPairingCallback{notify: make(chan pairingStatePayload, 4)}
	ps := &PairSession{ctx: ctx, cancel: cancel, cb: cb}
	ps.runExchange(srv.Client(), nil, srv.URL+"/pair", sampleRexAddr, "privkey:test", "tok", "Phone")

	if got := gets.Load(); got != 1 {
		t.Fatalf("GET attempts = %d, want 1", got)
	}
	cb.mu.Lock()
	defer cb.mu.Unlock()
	last := cb.states[len(cb.states)-1]
	if last.State != "error" || last.Error != "pairing rejected (HTTP 502)" {
		t.Fatalf("last state = %+v, want HTTP 502 error", last)
	}
}

func TestWrapTailcatLogfReenablesSocketHook(t *testing.T) {
	before := socketHookEnables.Load()
	var forwarded string
	wrapped := wrapTailcatLogf(func(format string, args ...any) {
		forwarded = format
	})
	wrapped("Creating WireGuard device...")
	if got := socketHookEnables.Load(); got != before+1 {
		t.Fatalf("socketHookEnables = %d, want %d", got, before+1)
	}
	if forwarded != "Creating WireGuard device..." {
		t.Fatalf("forwarded = %q", forwarded)
	}
}

func TestTailcatEngineGuardSerializesNetnsWindow(t *testing.T) {
	var inEngine atomic.Int32
	var overlaps atomic.Int32
	var readerSawDisabled atomic.Int32
	var netnsDisabled atomic.Bool

	const workers = 6
	var wg sync.WaitGroup
	stopReaders := make(chan struct{})
	wg.Add(1)
	go func() {
		defer wg.Done()
		for {
			select {
			case <-stopReaders:
				return
			default:
				netnsMu.RLock()
				if netnsDisabled.Load() {
					readerSawDisabled.Add(1)
				}
				netnsMu.RUnlock()
			}
		}
	}()

	var workerWG sync.WaitGroup
	for range workers {
		workerWG.Add(1)
		go func() {
			defer workerWG.Done()
			wrapped, release := acquireTailcatEngineGuard(nil)
			defer release()
			if inEngine.Add(1) > 1 {
				overlaps.Add(1)
			}
			// Simulate tailcat.go:2075 -> userspace.go:324 -> magicsock -> userspace.go:627.
			netnsDisabled.Store(true)
			wrapped("[v1] using fake (no-op) tun device")
			netnsDisabled.Store(false)
			time.Sleep(2 * time.Millisecond)
			inEngine.Add(-1)
			wrapped("Engine created.")
		}()
	}
	workerWG.Wait()
	close(stopReaders)
	wg.Wait()

	if got := overlaps.Load(); got != 0 {
		t.Fatalf("concurrent engine-init overlaps = %d, want 0", got)
	}
	if got := readerSawDisabled.Load(); got != 0 {
		t.Fatalf("tsnet reader observed disabled netns %d times, want 0", got)
	}
}

func TestTailcatEngineGuardReleasesWhenRealUserspaceEngineStarts(t *testing.T) {
	wrapped, release := acquireTailcatEngineGuard(nil)
	defer release()

	bus := eventbus.New()
	defer bus.Close()
	mon := netmon.NewStatic()
	defer mon.Close()
	dialer := &tsdial.Dialer{Logf: wrapped}
	dialer.SetBus(bus)
	conf := wgengine.Config{
		NetMon:        mon,
		Dialer:        dialer,
		Metrics:       new(usermetric.Registry),
		HealthTracker: health.NewTracker(bus),
		EventBus:      bus,
	}
	eng, err := wgengine.NewUserspaceEngine(wrapped, conf)
	if err != nil {
		t.Fatalf("NewUserspaceEngine failed: %v", err)
	}
	defer eng.Close()

	// NewUserspaceEngine must have triggered release() before returning so DERP I/O
	// and tsnet operations do not stay blocked behind netnsMu.
	if !netnsMu.TryRLock() {
		t.Fatal("netnsMu remained locked after wgengine.NewUserspaceEngine returned; upstream 'Engine created.' log likely changed")
	}
	netnsMu.RUnlock()
}

func TestRelayStoreTreatsFutureFetchedAtAsStale(t *testing.T) {
	var hits atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(relayListResponse{
			MaxAgeSeconds: 3600,
			Relays:        []relayEntry{{ID: 1003, Name: "SG", Host: "derp3e.tailscale.com", State: "active"}},
		})
	}))
	defer srv.Close()

	future := &cachedRelayList{
		FetchedAt: time.Now().Add(24 * time.Hour),
		List: relayListResponse{
			MaxAgeSeconds: 3600,
			Relays:        []relayEntry{{ID: 1003, Name: "Old", Host: "old.example"}},
		},
	}
	future.indexed = indexRelays(future.List.Relays)

	store := &relayStore{url: srv.URL, http: srv.Client(), cached: future}
	relays, err := store.resolve(context.Background(), []uint16{1003})
	if err != nil {
		t.Fatalf("resolve failed: %v", err)
	}
	if hits.Load() != 1 || len(relays) != 1 || relays[0].Host != "derp3e.tailscale.com" {
		t.Fatalf("expected network refresh on backward clock skew, hits=%d relays=%+v", hits.Load(), relays)
	}
}

func TestPairedTunnelRejectsNonTCPSocksNetwork(t *testing.T) {
	var connects atomic.Int32
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	tun := &PairedTunnel{
		ctx:    ctx,
		cancel: cancel,
		connectFn: func(context.Context, rexAddress) (tunnelClient, error) {
			connects.Add(1)
			return &fakeTunnelClient{}, nil
		},
	}
	defer tun.Close()

	if _, err := tun.socksServer().Dialer(context.Background(), "udp", "rex.paired:80"); err == nil {
		t.Fatal("expected error for non-TCP network")
	}
	if connects.Load() != 0 {
		t.Fatalf("connectFn called %d times for rejected UDP dial, want 0", connects.Load())
	}
}

func TestPairedTunnelDropActivePreservesBootstrapAndUnusedClient(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	var connects atomic.Int32
	started := make(chan struct{})
	releaseFirst := make(chan struct{})
	first := &fakeTunnelClient{
		dialFn: func(context.Context, uint16) (net.Conn, error) {
			return nil, errors.New("port 81 ignored")
		},
	}
	second := &fakeTunnelClient{
		dialFn: func(context.Context, uint16) (net.Conn, error) {
			return nil, errors.New("port 81 ignored")
		},
	}

	tun := &PairedTunnel{
		ctx:    ctx,
		cancel: cancel,
		connectFn: func(bootCtx context.Context, _ rexAddress) (tunnelClient, error) {
			if connects.Add(1) == 1 {
				close(started)
				select {
				case <-releaseFirst:
					return first, nil
				case <-bootCtx.Done():
					return nil, bootCtx.Err()
				}
			}
			return second, nil
		},
	}
	defer tun.Close()

	// 1. Short caller times out while bootstrap is still running; DropActive must NOT cancel it.
	shortCtx, shortCancel := context.WithTimeout(context.Background(), 20*time.Millisecond)
	defer shortCancel()
	if _, err := tun.ensureClient(shortCtx); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("short caller err = %v, want DeadlineExceeded", err)
	}
	<-started
	tun.DropActive()

	// 2. Bootstrap finishes just after the caller timed out (active.used == false); a late
	// DropActive from that timed-out dial must still preserve the unused active client.
	close(releaseFirst)
	deadline := time.Now().Add(time.Second)
	for {
		tun.mu.Lock()
		ready := tun.active != nil
		tun.mu.Unlock()
		if ready || !time.Now().Before(deadline) {
			break
		}
		time.Sleep(time.Millisecond)
	}
	tun.DropActive()
	if first.closed.Load() != 0 {
		t.Fatalf("DropActive closed unused newly-bootstrapped client")
	}

	// 3. Next retry acquires first immediately without a second connectFn call, marking it used.
	got1, err := tun.ensureClient(context.Background())
	if err != nil || got1 != first || connects.Load() != 1 {
		t.Fatalf("retry ensureClient = (%v, %v), connects=%d; want first, 1", got1, err, connects.Load())
	}

	// 4. Once used, a subsequent dial failure calling DropActive detaches and closes first.
	tun.DropActive()
	closeDeadline := time.Now().Add(time.Second)
	for first.closed.Load() != 1 && time.Now().Before(closeDeadline) {
		time.Sleep(time.Millisecond)
	}
	if first.closed.Load() != 1 {
		t.Fatalf("DropActive did not close used client (closed=%d)", first.closed.Load())
	}
	got2, err := tun.ensureClient(context.Background())
	if err != nil || got2 != second || connects.Load() != 2 {
		t.Fatalf("post-DropActive ensureClient = (%v, %v), connects=%d; want second, 2", got2, err, connects.Load())
	}
}

func TestPairedTunnelResetStopsStaleRelayWatcherAndEnforcesMonotonicity(t *testing.T) {
	addr, err := parseRexAddress(sampleRexAddr)
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	var emitted []uint16
	var mu sync.Mutex
	tun := &PairedTunnel{
		ctx:    ctx,
		cancel: cancel,
		addr:   addr,
		cb: &funcRelayCallback{onUpdate: func(raw string) {
			parsed, err := parseRexAddress(raw)
			if err == nil && len(parsed.Relays) == 1 {
				mu.Lock()
				emitted = append(emitted, parsed.Relays[0])
				mu.Unlock()
			}
		}},
	}

	// Pre-advance emittedSeq as if a newer generation already emitted seq=2 (relay 1005),
	// then verify an older seq=1 emission is suppressed by cbMu/emittedSeq ordering.
	tun.relaySeq = 1
	tun.emittedSeq = 2
	c1, c2 := net.Pipe()
	go func() {
		_, _ = c2.Write([]byte("{\"relays\":[1005]}\n"))
		_ = c2.Close()
	}()
	// seq becomes 2 (<= emittedSeq 2), so it is suppressed; next update seq=3 (> 2) is emitted.
	tun.consumeRelayUpdates(ctx, c1)

	c3, c4 := net.Pipe()
	go func() {
		_, _ = c4.Write([]byte("{\"relays\":[1006]}\n"))
		_ = c4.Close()
	}()
	tun.consumeRelayUpdates(ctx, c3)

	mu.Lock()
	defer mu.Unlock()
	if !slices.Equal(emitted, []uint16{1006}) {
		t.Fatalf("emitted = %v, want [1006]", emitted)
	}
}

type funcRelayCallback struct {
	onUpdate func(string)
}

func (f *funcRelayCallback) OnRelaysUpdated(addr string) { f.onUpdate(addr) }
func (f *funcRelayCallback) Log(string)                  {}

func TestPairSessionCancelDuringInitialPostSendsDelete(t *testing.T) {
	postStarted := make(chan struct{})
	releasePost := make(chan struct{})
	deleted := make(chan struct{})
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.Method {
		case http.MethodPost:
			_, _ = r.Body.Read(make([]byte, 256))
			close(postStarted)
			select {
			case <-releasePost:
			case <-r.Context().Done():
			}
		case http.MethodDelete:
			close(deleted)
			close(releasePost)
			w.WriteHeader(http.StatusNoContent)
		}
	}))
	defer srv.Close()

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	cb := &testPairingCallback{notify: make(chan pairingStatePayload, 4)}
	ps := &PairSession{ctx: ctx, cancel: cancel, cb: cb}
	done := make(chan struct{})
	go func() {
		defer close(done)
		ps.runExchange(srv.Client(), nil, srv.URL+"/pair", sampleRexAddr, "privkey:test", "tok12345678", "Pixel")
	}()

	select {
	case <-postStarted:
	case <-time.After(2 * time.Second):
		t.Fatal("POST /pair did not start")
	}
	ps.Cancel()

	select {
	case <-deleted:
	case <-time.After(2 * time.Second):
		t.Fatal("Cancel during initial POST /pair did not send DELETE /pair")
	}
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("runExchange did not finish after Cancel")
	}
}
