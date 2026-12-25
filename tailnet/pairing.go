package tailnet

import (
	"bufio"
	"bytes"
	"context"
	"crypto/rand"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/tailscale/tailcat"
	"tailscale.com/net/socks5"
	"tailscale.com/tailcfg"
	"tailscale.com/types/key"
	"tailscale.com/types/logger"
	"tailscale.com/util/singleflight"
)

const (
	rexAddressPrefix  = "rx"
	rexAddressVersion = 1

	tagServerKey    = 1
	tagDiscoKey     = 2
	tagPresharedKey = 3
	tagRelays       = 4

	rexHTTPPort        uint16 = 80
	rexRelayUpdatePort uint16 = 81

	defaultRelayListURL  = "https://relays.superlogical.com/v1/relays.json"
	relayCacheFile       = "pairing_relays.json"
	defaultRelayMaxAge   = time.Hour
	pairedConnectTimeout = 30 * time.Second
	maxRelays            = 16
)

// rexAddress is the decoded form of a Rex pairing address (`rx` + base64url(v1 + TLV)).
type rexAddress struct {
	ServerKey    tailcat.NodePublic
	DiscoKey     tailcat.DiscoPublic
	PresharedKey tailcat.PresharedKey
	Relays       []uint16
}

func parseRexAddress(raw string) (rexAddress, error) {
	var zero rexAddress
	text := strings.TrimSpace(raw)
	if !strings.HasPrefix(text, rexAddressPrefix) || len(text) <= len(rexAddressPrefix) {
		return zero, errors.New("pairing: address must start with rx")
	}
	payload, err := base64.RawURLEncoding.DecodeString(text[len(rexAddressPrefix):])
	if err != nil {
		return zero, fmt.Errorf("pairing: invalid base64url: %w", err)
	}
	if len(payload) == 0 {
		return zero, errors.New("pairing: empty address")
	}
	if payload[0] != rexAddressVersion {
		return zero, fmt.Errorf("pairing: unsupported address version %d", payload[0])
	}

	var addr rexAddress
	var seen [5]bool
	pos := 1
	for pos < len(payload) {
		tag := payload[pos]
		pos++
		if tag >= 1 && int(tag) < len(seen) {
			if seen[tag] {
				return zero, fmt.Errorf("pairing: duplicate field %d", tag)
			}
			seen[tag] = true
		}
		vlen, n := binary.Uvarint(payload[pos:])
		if n <= 0 {
			return zero, errors.New("pairing: malformed field length")
		}
		pos += n
		if vlen > uint64(len(payload)-pos) {
			return zero, errors.New("pairing: truncated field")
		}
		val := payload[pos : pos+int(vlen)]
		pos += int(vlen)

		switch tag {
		case tagServerKey:
			if err := addr.ServerKey.UnmarshalBinary(val); err != nil {
				return zero, fmt.Errorf("pairing: invalid server key: %w", err)
			}
		case tagDiscoKey:
			if err := addr.DiscoKey.UnmarshalBinary(val); err != nil {
				return zero, fmt.Errorf("pairing: invalid discovery key: %w", err)
			}
		case tagPresharedKey:
			if err := addr.PresharedKey.UnmarshalBinary(val); err != nil {
				return zero, fmt.Errorf("pairing: invalid pre-shared key: %w", err)
			}
		case tagRelays:
			if len(val) == 0 || len(val)%2 != 0 {
				return zero, errors.New("pairing: relay list has invalid length")
			}
			if len(val)/2 > maxRelays {
				return zero, fmt.Errorf("pairing: too many relays (%d)", len(val)/2)
			}
			relays := make([]uint16, 0, len(val)/2)
			for i := 0; i < len(val); i += 2 {
				id := binary.BigEndian.Uint16(val[i : i+2])
				if id == 0 {
					return zero, errors.New("pairing: relay ID cannot be 0")
				}
				if !slices.Contains(relays, id) {
					relays = append(relays, id)
				}
			}
			addr.Relays = relays
		default:
			return zero, fmt.Errorf("pairing: unknown field %d", tag)
		}
	}

	if addr.ServerKey.IsZero() || addr.DiscoKey.IsZero() || addr.PresharedKey.IsZero() || len(addr.Relays) == 0 {
		return zero, errors.New("pairing: address is missing required fields")
	}
	return addr, nil
}

func encodeRexAddress(addr rexAddress) (string, error) {
	if addr.ServerKey.IsZero() || addr.DiscoKey.IsZero() || addr.PresharedKey.IsZero() || len(addr.Relays) == 0 {
		return "", errors.New("pairing: cannot encode incomplete address")
	}
	serverBytes, err := addr.ServerKey.MarshalBinary()
	if err != nil {
		return "", err
	}
	discoBytes, err := addr.DiscoKey.MarshalBinary()
	if err != nil {
		return "", err
	}
	pskBytes, err := addr.PresharedKey.MarshalBinary()
	if err != nil {
		return "", err
	}

	buf := make([]byte, 0, 1+3*(2+32)+2+2*len(addr.Relays))
	buf = append(buf, rexAddressVersion)
	buf = appendTLV(buf, tagServerKey, serverBytes)
	buf = appendTLV(buf, tagDiscoKey, discoBytes)
	buf = appendTLV(buf, tagPresharedKey, pskBytes)
	buf = append(buf, tagRelays)
	buf = binary.AppendUvarint(buf, uint64(2*len(addr.Relays)))
	for _, id := range addr.Relays {
		buf = binary.BigEndian.AppendUint16(buf, id)
	}
	return rexAddressPrefix + base64.RawURLEncoding.EncodeToString(buf), nil
}

func appendTLV(dst []byte, tag byte, val []byte) []byte {
	dst = append(dst, tag)
	dst = binary.AppendUvarint(dst, uint64(len(val)))
	return append(dst, val...)
}

type relayEntry struct {
	ID    uint16 `json:"id"`
	Name  string `json:"name"`
	Host  string `json:"host"`
	State string `json:"state"`
}

type relayListResponse struct {
	MaxAgeSeconds int          `json:"max_age_seconds"`
	Relays        []relayEntry `json:"relays"`
}

type cachedRelayList struct {
	FetchedAt time.Time             `json:"fetched_at"`
	List      relayListResponse     `json:"list"`
	indexed   map[uint16]relayEntry // read-only lookup table built on load/fetch
}

type relayStore struct {
	url    string
	dir    string
	http   *http.Client
	flight singleflight.Group[struct{}, *cachedRelayList]

	mu     sync.Mutex
	cached *cachedRelayList
}

var (
	sharedRelaysMu sync.Mutex
	sharedRelays   = map[string]*relayStore{}
)

func getRelayStore(dir string) *relayStore {
	if dir != "" {
		dir = filepath.Clean(dir)
	}
	sharedRelaysMu.Lock()
	defer sharedRelaysMu.Unlock()
	if s, ok := sharedRelays[dir]; ok {
		return s
	}
	s := &relayStore{
		url:  defaultRelayListURL,
		dir:  dir,
		http: &http.Client{Timeout: 12 * time.Second},
	}
	sharedRelays[dir] = s
	return s
}

func (s *relayStore) resolve(ctx context.Context, ids []uint16) ([]relayEntry, error) {
	s.mu.Lock()
	if s.cached == nil && s.dir != "" {
		if disk, err := s.readDisk(); err == nil {
			s.cached = disk
		}
	}
	cached := s.cached
	s.mu.Unlock()

	if cached != nil && s.isFresh(cached) {
		if resolved := pickRelays(cached.indexed, ids); len(resolved) == len(ids) {
			return resolved, nil
		}
	}

	table, err := s.refresh(ctx, cached)
	if err != nil {
		return nil, err
	}

	resolved := pickRelays(table, ids)
	if len(resolved) == 0 {
		return nil, fmt.Errorf("none of the server relays %v are in the relay list", ids)
	}
	return resolved, nil
}

func (s *relayStore) refresh(ctx context.Context, stale *cachedRelayList) (map[uint16]relayEntry, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}

	ch := s.flight.DoChan(struct{}{}, func() (*cachedRelayList, error) {
		fetchCtx, cancel := context.WithTimeout(context.Background(), 12*time.Second)
		defer cancel()
		fetched, err := s.fetch(fetchCtx)
		if err != nil {
			return nil, err
		}
		s.mu.Lock()
		s.cached = fetched
		s.mu.Unlock()
		if s.dir != "" {
			_ = s.writeDisk(fetched)
		}
		return fetched, nil
	})

	select {
	case res := <-ch:
		if res.Err != nil {
			if stale != nil {
				return stale.indexed, nil
			}
			return nil, res.Err
		}
		return res.Val.indexed, nil
	case <-ctx.Done():
		return nil, ctx.Err()
	}
}

func (s *relayStore) isFresh(c *cachedRelayList) bool {
	maxAge := time.Duration(c.List.MaxAgeSeconds) * time.Second
	if maxAge <= 0 {
		maxAge = defaultRelayMaxAge
	}
	age := time.Since(c.FetchedAt)
	return age >= 0 && age < maxAge
}

func (s *relayStore) fetch(ctx context.Context) (*cachedRelayList, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, s.url, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "rex/1.0")
	resp, err := s.http.Do(req)
	if err != nil {
		return nil, fmt.Errorf("fetching relay list: %w", err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("fetching relay list: HTTP %d", resp.StatusCode)
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, 256*1024))
	if err != nil {
		return nil, fmt.Errorf("reading relay list: %w", err)
	}
	var parsed relayListResponse
	if err := json.Unmarshal(body, &parsed); err != nil {
		return nil, fmt.Errorf("parsing relay list: %w", err)
	}
	indexed := indexRelays(parsed.Relays)
	if len(indexed) == 0 {
		return nil, errors.New("relay list is empty")
	}
	return &cachedRelayList{FetchedAt: time.Now().UTC(), List: parsed, indexed: indexed}, nil
}

func (s *relayStore) cachePath() string {
	return filepath.Join(s.dir, relayCacheFile)
}

func (s *relayStore) readDisk() (*cachedRelayList, error) {
	raw, err := os.ReadFile(s.cachePath())
	if err != nil {
		return nil, err
	}
	var c cachedRelayList
	if err := json.Unmarshal(raw, &c); err != nil {
		return nil, errors.New("invalid relay cache")
	}
	c.indexed = indexRelays(c.List.Relays)
	if len(c.indexed) == 0 {
		return nil, errors.New("invalid relay cache")
	}
	return &c, nil
}

func (s *relayStore) writeDisk(c *cachedRelayList) error {
	raw, err := json.Marshal(c)
	if err != nil {
		return err
	}
	if err := os.MkdirAll(s.dir, 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(s.dir, "pairing_relays.*.tmp")
	if err != nil {
		return err
	}
	tmpName := tmp.Name()
	defer os.Remove(tmpName)
	if _, err := tmp.Write(raw); err != nil {
		_ = tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmpName, s.cachePath())
}

func indexRelays(list []relayEntry) map[uint16]relayEntry {
	out := make(map[uint16]relayEntry, len(list))
	for _, r := range list {
		if r.ID != 0 && r.Host != "" {
			out[r.ID] = r
		}
	}
	return out
}

func pickRelays(table map[uint16]relayEntry, ids []uint16) []relayEntry {
	out := make([]relayEntry, 0, len(ids))
	for _, id := range ids {
		if r, ok := table[id]; ok {
			out = append(out, r)
		}
	}
	return out
}

func relayRegion(r relayEntry) *tailcfg.DERPRegion {
	id := tailcfg.DERPRegionID(r.ID)
	return &tailcfg.DERPRegion{
		RegionID:   id,
		RegionCode: fmt.Sprintf("rex%d", r.ID),
		RegionName: r.Name,
		Nodes: []*tailcfg.DERPNode{{
			Name:     fmt.Sprintf("%da", r.ID),
			RegionID: id,
			HostName: r.Host,
		}},
	}
}

func wrapTailcatLogf(logf logger.Logf) logger.Logf {
	return func(format string, args ...any) {
		enableSocketHook()
		if logf != nil {
			logf(format, args...)
		}
	}
}

// acquireTailcatEngineGuard serializes tailcat's local wgengine.NewUserspaceEngine startup so
// its process-wide netns.SetEnabled(false) cannot race with another relay's magicsock socket
// creation or with tsnet's Node.Start/NetworkChanged. The lock is released as soon as engine
// creation logs completion/failure (before DERP network I/O) or when the caller defers release.
func acquireTailcatEngineGuard(logf logger.Logf) (logger.Logf, func()) {
	netnsMu.Lock()
	var once sync.Once
	release := func() {
		once.Do(func() {
			enableSocketHook()
			netnsMu.Unlock()
		})
	}
	base := wrapTailcatLogf(logf)
	wrapped := func(format string, args ...any) {
		base(format, args...)
		if format == "Engine created." || strings.HasPrefix(format, "wgengine.NewUserspaceEngine(") {
			release()
		}
	}
	return wrapped, release
}

// connectTailcat races tailcat clients across the server's active relays and returns the first
// client that completes the DERP meow handshake without waiting for slower relays to tear down.
func connectTailcat(
	ctx context.Context,
	addr rexAddress,
	clientKey key.NodePrivate,
	relays []relayEntry,
	logf logger.Logf,
) (tunnelClient, error) {
	return raceTailcat(ctx, relays, func(dialCtx context.Context, r relayEntry) (tunnelClient, error) {
		hookedLogf, releaseGuard := acquireTailcatEngineGuard(logf)
		defer releaseGuard()
		if err := dialCtx.Err(); err != nil {
			return nil, err
		}
		ci := tailcat.ConnInfo{
			ServerPublic:      addr.ServerKey,
			ServerDiscoPublic: addr.DiscoKey,
			PresharedKey:      addr.PresharedKey,
			Hybrid:            false,
			Region:            []*tailcfg.DERPRegion{relayRegion(r)},
		}
		c := &tailcat.Client{
			Server: ci.Addr(),
			Key:    clientKey,
			Logf:   hookedLogf,
		}
		if _, err := c.Ping(dialCtx); err != nil {
			_ = c.Close()
			return nil, err
		}
		return c, nil
	})
}

func raceTailcat(
	ctx context.Context,
	relays []relayEntry,
	dial func(ctx context.Context, r relayEntry) (tunnelClient, error),
) (tunnelClient, error) {
	if len(relays) == 0 {
		return nil, errors.New("pairing: no relays to connect to")
	}
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	raceCtx, cancelRace := context.WithCancel(ctx)
	defer cancelRace()

	win := make(chan tunnelClient)
	errs := make(chan error, len(relays))

	for _, r := range relays {
		go func(relay relayEntry) {
			client, err := dial(raceCtx, relay)
			if err != nil {
				errs <- err
				return
			}
			select {
			case win <- client:
			case <-raceCtx.Done():
				_ = client.Close()
			}
		}(r)
	}

	var lastErr error
	for range relays {
		select {
		case winner := <-win:
			return winner, nil
		case err := <-errs:
			lastErr = err
		case <-ctx.Done():
			return nil, ctx.Err()
		}
	}
	return nil, lastErr
}

// exchangeRequest / exchangeReply match Rex Server's internal/pairing/exchange JSON wire format.
type exchangeRequest struct {
	Token string `json:"token"`
	Name  string `json:"name,omitempty"`
}

type exchangeReply struct {
	State  string `json:"state,omitempty"`
	Code   string `json:"code,omitempty"`
	Reason string `json:"reason,omitempty"`
	Error  string `json:"error,omitempty"`
}

// PairingCallback receives pairing progress and logs on Kotlin's side.
type PairingCallback interface {
	OnState(stateJSON string)
	Log(line string)
}

type pairingStatePayload struct {
	State     string `json:"state"`
	Code      string `json:"code,omitempty"`
	Reason    string `json:"reason,omitempty"`
	Error     string `json:"error,omitempty"`
	ClientKey string `json:"clientKey,omitempty"`
	Address   string `json:"address,omitempty"`
}

// PairSession runs one interactive Rex device pairing attempt (`POST /pair` -> `GET /pair`).
type PairSession struct {
	ctx    context.Context
	cancel context.CancelFunc
	cb     PairingCallback
}

func pairLogf(verbose bool, emit func(string)) logger.Logf {
	if !verbose || emit == nil {
		return logger.Discard
	}

	return func(format string, args ...any) {
		if skipPairLog(format) {
			return
		}
		line := fmt.Sprintf(format, args...)
		if skipPairLog(line) {
			return
		}
		emit(line)
	}
}

func skipPairLog(s string) bool {
	return strings.Contains(s, "[v1]") ||
		strings.Contains(s, "[v2]") ||
		strings.HasPrefix(s, "NetworkMap:")
}

// StartPairing connects to a Rex server through its pairing link address, submits the one-time
// token, reports the 6-digit verification code via [PairingCallback.OnState], and waits until
// the server owner confirms or rejects the request.
func StartPairing(
	dir, rexAddr, token, deviceName string,
	platform Platform,
	cb PairingCallback,
	verbose bool,
) (*PairSession, error) {
	if platform == nil {
		return nil, errors.New("pairing: no platform")
	}
	if cb == nil {
		return nil, errors.New("pairing: no callback")
	}

	rexAddr = strings.TrimSpace(rexAddr)
	addr, err := parseRexAddress(rexAddr)
	if err != nil {
		return nil, err
	}

	token = strings.TrimSpace(token)
	if token == "" {
		return nil, errors.New("pairing: missing token")
	}
	registerPlatform(platform)
	install()
	if err := useAppDirs(dir); err != nil {
		return nil, err
	}

	ctx, cancel := context.WithCancel(context.Background())
	ps := &PairSession{ctx: ctx, cancel: cancel, cb: cb}
	go ps.run(dir, addr, rexAddr, token, strings.TrimSpace(deviceName), pairLogf(verbose, cb.Log))
	return ps, nil
}

// Cancel aborts an in-flight pairing attempt without blocking the caller. If the server is
// currently showing a confirmation prompt for this device, the pairing loop sends a best-effort
// `DELETE /pair` before closing the tunnel so the prompt closes promptly.
func (ps *PairSession) Cancel() {
	if ps.cancel != nil {
		ps.cancel()
	}
}

func (ps *PairSession) emit(p pairingStatePayload) {
	if ps.ctx.Err() != nil {
		return
	}
	b, err := json.Marshal(p)
	if err == nil {
		ps.cb.OnState(string(b))
	}
}

func (ps *PairSession) run(
	dir string,
	addr rexAddress,
	rawAddr, token, deviceName string,
	logf logger.Logf,
) {
	defer ps.cancel()
	ps.emit(pairingStatePayload{State: "connecting"})

	clientKey := key.NewNode()
	clientKeyText, err := clientKey.MarshalText()
	if err != nil {
		ps.emit(pairingStatePayload{State: "error", Error: err.Error()})
		return
	}

	connectCtx, connectCancel := context.WithTimeout(ps.ctx, pairedConnectTimeout)
	relays, err := getRelayStore(dir).resolve(connectCtx, addr.Relays)
	if err != nil {
		connectCancel()
		ps.emit(pairingStatePayload{State: "error", Error: err.Error()})
		return
	}
	tc, err := connectTailcat(connectCtx, addr, clientKey, relays, logf)
	connectCancel()
	if err != nil {
		ps.emit(pairingStatePayload{State: "error", Error: err.Error()})
		return
	}

	ps.runExchange(pairingHTTPClient(tc, 45*time.Second), tc.Close, "http://rex/pair", rawAddr, string(clientKeyText), token, deviceName)
}

func (ps *PairSession) runExchange(
	httpClient *http.Client,
	closeConn func() error,
	pairURL, rawAddr, clientKeyText, token, deviceName string,
) {
	needsDelete := true
	defer func() {
		if needsDelete && ps.ctx.Err() != nil {
			sendPairDelete(httpClient, pairURL)
		}
		httpClient.CloseIdleConnections()
		if closeConn != nil {
			_ = closeConn()
		}
	}()

	reply, status, err := doPairPost(ps.ctx, httpClient, pairURL, exchangeRequest{Token: token, Name: deviceName})
	if err != nil {
		if ps.ctx.Err() == nil {
			needsDelete = false
			ps.emit(pairingStatePayload{State: "error", Error: err.Error()})
		}
		return
	}

	// Process the initial POST /pair reply, then long-poll GET /pair until a terminal state.
	for {
		if status != http.StatusOK || reply.State == "" {
			needsDelete = false
			msg := reply.Error
			if msg == "" {
				msg = fmt.Sprintf("pairing rejected (HTTP %d)", status)
			}
			ps.emit(pairingStatePayload{State: "error", Reason: reply.Reason, Error: msg})
			return
		}
		switch reply.State {
		case "allowed":
			needsDelete = false
			ps.emit(pairingStatePayload{
				State:     "allowed",
				ClientKey: clientKeyText,
				Address:   rawAddr,
			})
			return
		case "refused":
			needsDelete = false
			ps.emit(pairingStatePayload{State: "refused", Reason: reply.Reason, Error: reply.Error})
			return
		case "none":
			needsDelete = false
			ps.emit(pairingStatePayload{State: "closed", Reason: reply.Reason, Error: reply.Error})
			return
		case "waiting":
			needsDelete = true
			if reply.Code != "" {
				ps.emit(pairingStatePayload{State: "waiting", Code: reply.Code})
			}
		default:
			needsDelete = false
			ps.emit(pairingStatePayload{State: "error", Error: fmt.Sprintf("unexpected pairing state %q", reply.State)})
			return
		}

		reply, status, err = pollPairGet(ps.ctx, httpClient, pairURL)
		if err != nil {
			if ps.ctx.Err() != nil {
				return
			}
			needsDelete = false
			ps.emit(pairingStatePayload{State: "error", Error: err.Error()})
			return
		}
	}
}

func pollPairGet(ctx context.Context, httpClient *http.Client, pairURL string) (exchangeReply, int, error) {
	for attempt := 0; ; attempt++ {
		if err := ctx.Err(); err != nil {
			return exchangeReply{}, 0, err
		}
		reply, status, err := doPairGet(ctx, httpClient, pairURL)
		if err == nil {
			return reply, status, nil
		}
		if ctxErr := ctx.Err(); ctxErr != nil {
			return exchangeReply{}, 0, ctxErr
		}
		if attempt >= 4 {
			return exchangeReply{}, 0, err
		}
		if !sleepCtx(ctx, time.Second) {
			return exchangeReply{}, 0, ctx.Err()
		}
	}
}

func sendPairDelete(httpClient *http.Client, pairURL string) {
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodDelete, pairURL, nil)
	if err != nil {
		return
	}
	if resp, err := httpClient.Do(req); err == nil {
		_, _ = io.Copy(io.Discard, resp.Body)
		resp.Body.Close()
	}
}

func pairingHTTPClient(tc tunnelClient, timeout time.Duration) *http.Client {
	return &http.Client{
		Timeout: timeout,
		Transport: &http.Transport{
			DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
				return tc.DialTCPPort(ctx, rexHTTPPort)
			},
			MaxIdleConns:    2,
			IdleConnTimeout: 30 * time.Second,
		},
	}
}

func doPairPost(ctx context.Context, client *http.Client, pairURL string, body exchangeRequest) (exchangeReply, int, error) {
	raw, err := json.Marshal(body)
	if err != nil {
		return exchangeReply{}, 0, err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, pairURL, bytes.NewReader(raw))
	if err != nil {
		return exchangeReply{}, 0, err
	}
	req.Header.Set("Content-Type", "application/json")
	return readExchangeReply(client, req)
}

func doPairGet(ctx context.Context, client *http.Client, pairURL string) (exchangeReply, int, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, pairURL, nil)
	if err != nil {
		return exchangeReply{}, 0, err
	}
	return readExchangeReply(client, req)
}

func readExchangeReply(client *http.Client, req *http.Request) (exchangeReply, int, error) {
	resp, err := client.Do(req)
	if err != nil {
		return exchangeReply{}, 0, err
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(io.LimitReader(resp.Body, 16*1024))
	if err != nil {
		return exchangeReply{}, resp.StatusCode, err
	}
	var reply exchangeReply
	if len(bytes.TrimSpace(data)) > 0 {
		if err := json.Unmarshal(data, &reply); err != nil {
			if resp.StatusCode != http.StatusOK {
				return exchangeReply{}, resp.StatusCode, nil
			}
			return exchangeReply{}, resp.StatusCode, fmt.Errorf("decoding pairing reply: %w", err)
		}
	}
	return reply, resp.StatusCode, nil
}

// PairedTunnelCallback receives relay list updates and logs for an active paired tunnel.
type PairedTunnelCallback interface {
	OnRelaysUpdated(newRexAddr string)
	Log(line string)
}

type tunnelClient interface {
	DialTCPPort(ctx context.Context, port uint16) (net.Conn, error)
	Close() error
}

type pendingConnect struct {
	done   chan struct{}
	cancel context.CancelFunc
	client tunnelClient
	err    error
}

type activeTunnel struct {
	client     tunnelClient
	stopRelays context.CancelFunc
	used       bool
}

func (a *activeTunnel) close() {
	a.stopRelays()
	_ = a.client.Close()
}

// PairedTunnel maintains a persistent Tailcat WireGuard+PSK tunnel to one paired Rex server and
// exposes an authenticated loopback SOCKS5 proxy whose Dialer forwards every stream to the
// server's port 80.
type PairedTunnel struct {
	cb            PairedTunnelCallback
	proxy         net.Listener
	proxyPassword string
	ctx           context.Context
	cancel        context.CancelFunc
	connectFn     func(ctx context.Context, addr rexAddress) (tunnelClient, error)
	closed        atomic.Bool

	mu         sync.Mutex
	addr       rexAddress
	active     *activeTunnel
	connecting *pendingConnect
	relaySeq   uint64

	cbMu       sync.Mutex
	emittedSeq uint64
}

// OpenPairedTunnel creates a paired host tunnel backed by a local authenticated SOCKS5 proxy.
// The underlying Tailcat WireGuard session connects lazily on the first dial and reconnects
// automatically after Reset.
func OpenPairedTunnel(
	dir, rexAddr, clientKeyText string,
	platform Platform,
	cb PairedTunnelCallback,
	verbose bool,
) (*PairedTunnel, error) {
	if platform == nil {
		return nil, errors.New("pairing: no platform")
	}
	addr, err := parseRexAddress(rexAddr)
	if err != nil {
		return nil, err
	}
	var clientKey key.NodePrivate
	if err := clientKey.UnmarshalText([]byte(strings.TrimSpace(clientKeyText))); err != nil {
		return nil, fmt.Errorf("pairing: invalid client key: %w", err)
	}
	if clientKey.IsZero() {
		return nil, errors.New("pairing: empty client key")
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
	var emitLog func(string)
	if cb != nil {
		emitLog = cb.Log
	}
	logf := pairLogf(verbose, emitLog)
	store := getRelayStore(dir)
	t := &PairedTunnel{
		cb:            cb,
		proxy:         ln,
		proxyPassword: rand.Text(),
		ctx:           ctx,
		cancel:        cancel,
		addr:          addr,
		connectFn: func(ctx context.Context, addr rexAddress) (tunnelClient, error) {
			relays, err := store.resolve(ctx, addr.Relays)
			if err != nil {
				return nil, err
			}
			return connectTailcat(ctx, addr, clientKey, relays, logf)
		},
	}
	go t.socksServer().Serve(ln)
	return t, nil
}

func (t *PairedTunnel) ProxyPort() int32 { return listenerPort(t.proxy) }

func (t *PairedTunnel) ProxyPassword() string { return t.proxyPassword }

func (t *PairedTunnel) socksServer() *socks5.Server {
	return newLoopbackSocksServer(
		t.proxyPassword,
		logger.Discard,
		&t.closed,
		"pairing: tunnel closed",
		t.ctx,
		func(ctx context.Context, network, _ string) (net.Conn, error) {
			switch network {
			case "tcp", "tcp4", "tcp6":
			default:
				return nil, fmt.Errorf("pairing: unsupported network %q", network)
			}
			tc, err := t.ensureClient(ctx)
			if err != nil {
				return nil, err
			}
			return tc.DialTCPPort(ctx, rexHTTPPort)
		},
	)
}

// ensureClient returns the shared tunnel client, coalescing concurrent callers into one
// background bootstrap bound to t.ctx (30s) rather than the caller's 5s SOCKS5 dial timeout.
func (t *PairedTunnel) ensureClient(ctx context.Context) (tunnelClient, error) {
	t.mu.Lock()
	if t.closed.Load() {
		t.mu.Unlock()
		return nil, errors.New("pairing: tunnel closed")
	}
	if t.active != nil {
		t.active.used = true
		c := t.active.client
		t.mu.Unlock()
		return c, nil
	}
	pc := t.connecting
	if pc == nil {
		bootCtx, bootCancel := context.WithTimeout(t.ctx, pairedConnectTimeout)
		addr := t.addr
		pc = &pendingConnect{done: make(chan struct{}), cancel: bootCancel}
		t.connecting = pc
		go t.runConnect(bootCtx, bootCancel, pc, addr)
	}
	t.mu.Unlock()

	select {
	case <-pc.done:
		if pc.client != nil {
			t.mu.Lock()
			if t.active != nil && t.active.client == pc.client {
				t.active.used = true
			}
			t.mu.Unlock()
		}
		return pc.client, pc.err
	case <-ctx.Done():
		return nil, ctx.Err()
	}
}

func (t *PairedTunnel) runConnect(
	bootCtx context.Context,
	bootCancel context.CancelFunc,
	pc *pendingConnect,
	addr rexAddress,
) {
	defer func() {
		bootCancel()
		close(pc.done)
	}()

	tc, err := t.connectFn(bootCtx, addr)
	if err != nil {
		t.mu.Lock()
		if t.connecting == pc {
			t.connecting = nil
		}
		t.mu.Unlock()
		pc.err = err
		return
	}

	t.mu.Lock()
	closed := t.closed.Load()
	stale := t.connecting != pc
	if closed || stale {
		t.mu.Unlock()
		_ = tc.Close()
		if closed {
			pc.err = errors.New("pairing: tunnel closed")
		} else {
			pc.err = errors.New("pairing: tunnel reset")
		}
		return
	}
	relayCtx, relayCancel := context.WithCancel(t.ctx)
	t.active = &activeTunnel{client: tc, stopRelays: relayCancel}
	t.connecting = nil
	pc.client = tc
	t.mu.Unlock()

	go t.watchRelayUpdates(relayCtx, tc)
}

func (t *PairedTunnel) dropClient(cancelConnecting, asyncClose bool) {
	t.mu.Lock()
	var active *activeTunnel
	if cancelConnecting || (t.active != nil && t.active.used) {
		active = t.active
		t.active = nil
	}
	var pc *pendingConnect
	if cancelConnecting {
		pc = t.connecting
		t.connecting = nil
	}
	t.mu.Unlock()
	if pc != nil {
		pc.cancel()
	}
	if active != nil {
		active.stopRelays()
		if asyncClose {
			go active.close()
		} else {
			active.close()
		}
	}
}

// DropActive detaches a previously used active Tailcat client after a dial failure without
// aborting an in-flight background bootstrap or discarding a client that just finished connecting
// after a caller's 5s SOCKS5 timeout expired.
func (t *PairedTunnel) DropActive() {
	t.dropClient(false, true)
}

// Reset drops the current Tailcat client (and cancels any in-flight bootstrap) synchronously
// under t.mu so immediate redials cannot reuse the pre-reset tunnel or race with a delayed
// reset, while closing the detached client asynchronously so callers are never blocked.
func (t *PairedTunnel) Reset() {
	t.dropClient(true, true)
}

// Close shuts down the loopback proxy and the underlying Tailcat client.
func (t *PairedTunnel) Close() {
	if t.closed.Swap(true) {
		return
	}
	if t.cancel != nil {
		t.cancel()
	}
	if t.proxy != nil {
		_ = t.proxy.Close()
	}
	t.dropClient(true, false)
}

type relayUpdatePayload struct {
	Relays []uint16 `json:"relays"`
}

const (
	relayUpdateMinBackoff      = time.Second
	relayUpdateMaxBackoff      = 15 * time.Second
	relayUpdateStableThreshold = 15 * time.Second
)

// watchRelayUpdates subscribes to the server's port 81 newline-delimited JSON relay updates so
// saved paired hosts stay reachable if the server moves to different relays.
func (t *PairedTunnel) watchRelayUpdates(ctx context.Context, tc tunnelClient) {
	backoff := relayUpdateMinBackoff
	for ctx.Err() == nil {
		conn, err := tc.DialTCPPort(ctx, rexRelayUpdatePort)
		if err == nil {
			connectedAt := time.Now()
			gotUpdate := t.consumeRelayUpdates(ctx, conn)
			if gotUpdate || time.Since(connectedAt) >= relayUpdateStableThreshold {
				backoff = relayUpdateMinBackoff
			}
		}
		if ctx.Err() != nil {
			return
		}
		if !sleepCtx(ctx, backoff) {
			return
		}
		backoff = min(backoff*2, relayUpdateMaxBackoff)
	}
}

func (t *PairedTunnel) consumeRelayUpdates(ctx context.Context, conn net.Conn) bool {
	stop := context.AfterFunc(ctx, func() { _ = conn.Close() })
	defer func() {
		stop()
		_ = conn.Close()
	}()

	gotUpdate := false
	scanner := bufio.NewScanner(conn)
	scanner.Buffer(make([]byte, 1024), 8*1024)
	for scanner.Scan() {
		if ctx.Err() != nil {
			return gotUpdate
		}
		line := bytes.TrimSpace(scanner.Bytes())
		if len(line) == 0 {
			continue
		}
		var upd relayUpdatePayload
		if err := json.Unmarshal(line, &upd); err != nil {
			continue
		}
		clean := filterValidRelays(upd.Relays)
		if len(clean) == 0 {
			continue
		}
		gotUpdate = true
		t.mu.Lock()
		if ctx.Err() != nil || t.closed.Load() || slices.Equal(t.addr.Relays, clean) {
			t.mu.Unlock()
			continue
		}
		t.addr.Relays = clean
		encoded, encErr := encodeRexAddress(t.addr)
		var seq uint64
		if encErr == nil {
			t.relaySeq++
			seq = t.relaySeq
		}
		t.mu.Unlock()
		if encErr == nil && t.cb != nil {
			t.cbMu.Lock()
			if seq > t.emittedSeq && ctx.Err() == nil && !t.closed.Load() {
				t.emittedSeq = seq
				t.cb.OnRelaysUpdated(encoded)
			}
			t.cbMu.Unlock()
		}
	}
	return gotUpdate
}

func filterValidRelays(ids []uint16) []uint16 {
	var out []uint16
	for _, id := range ids {
		if id != 0 && !slices.Contains(out, id) {
			out = append(out, id)
			if len(out) >= maxRelays {
				break
			}
		}
	}
	return out
}
