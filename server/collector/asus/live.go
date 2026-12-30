// A best-effort live sample path independent of minute history. A short
// authenticated lease is the only server instruction the router recognizes.
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"strconv"
	"syscall"
	"time"
)

const (
	liveEndpoint   = relayBase + "live"
	liveHome       = "/jffs/power-watch/"
	liveRAM        = "/tmp/power-watch-usb/"
	leaseInterval  = 8 * time.Second
	sampleInterval = time.Second
)

// Preserve individual HID/CDC availability as emitted by the USB reader.
// Never send a stale record from the minute queue to the live endpoint.
type liveObservation struct {
	At      string          `json:"observed_at"`
	Metrics json.RawMessage `json:"metrics"`
	Extra   json.RawMessage `json:"extra"`
	Online  bool            `json:"online"`
}

type liveRequest struct {
	Source string           `json:"source_id"`
	Sample *liveObservation `json:"sample,omitempty"`
}

func observation(raw []byte, start, end time.Time) *liveObservation {
	if len(raw) > 4096 || end.Before(start) || end.Sub(start) > 3*time.Second {
		return nil
	}
	var sample liveObservation
	if json.Unmarshal(raw, &sample) != nil || !sample.Online ||
		!bytes.HasPrefix(sample.Metrics, []byte("{")) || !bytes.HasPrefix(sample.Extra, []byte("{")) {
		return nil
	}
	sample.At = start.UTC().Format("2006-01-02T15:04:05.000Z")
	return &sample
}

func livePost(ctx context.Context, client *http.Client, target string, header []byte, sample *liveObservation) (time.Duration, int) {
	if !validHeader.Match(header) {
		return 0, 0
	}
	body, err := json.Marshal(liveRequest{"home-ups", sample})
	if err != nil {
		return 0, 0
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, target, bytes.NewReader(body))
	if err != nil {
		return 0, 0
	}
	req.Header.Set("Authorization", string(header[len("Authorization: "):]))
	req.Header.Set("Content-Type", "application/json")
	res, err := client.Do(req)
	if err != nil {
		return 0, 0
	}
	defer res.Body.Close()
	if res.StatusCode != 200 {
		return 0, res.StatusCode
	}
	b, err := io.ReadAll(io.LimitReader(res.Body, 257))
	var ack struct {
		Seconds *int `json:"live_for_s"`
	}
	if err != nil || len(b) > 256 || !json.Valid(b) {
		return 0, 0
	}
	d := json.NewDecoder(bytes.NewReader(b))
	d.DisallowUnknownFields()
	if d.Decode(&ack) != nil || ack.Seconds == nil || *ack.Seconds < 0 || *ack.Seconds > 30 {
		return 0, 0
	}
	return time.Duration(*ack.Seconds) * time.Second, 200
}

func readLive(ctx context.Context) []byte {
	cmd := exec.CommandContext(ctx, "/bin/sh", liveHome+"tick.sh", "read-live")
	// Exec in tick.sh replaces the shell with reader. Its SIGTERM handler
	// restores tty settings before releasing usb.lock.
	cmd.Cancel = func() error { return cmd.Process.Signal(syscall.SIGTERM) }
	cmd.WaitDelay = 500 * time.Millisecond
	b, err := cmd.Output()
	if err != nil {
		return nil
	}
	return b
}

type liveCycle struct {
	now     func() time.Time
	wait    func(context.Context, time.Duration) bool
	enabled func() bool
	read    func(context.Context) []byte
	post    func(context.Context, *liveObservation) (time.Duration, int)
	status  func(int, int, int)
}

func (c liveCycle) poll(ctx context.Context, stop time.Time) int {
	var until time.Time
	failures, sent, code := 0, 0, 200
	for ctx.Err() == nil && c.enabled() {
		start := c.now()
		if !start.Before(stop) {
			break
		}
		var sample *liveObservation
		retry := leaseInterval
		if start.Before(until) {
			raw := c.read(ctx)
			if ctx.Err() != nil {
				break
			}
			sample = observation(raw, start, c.now())
			if sample == nil {
				failures++
				c.status(0, sent, failures)
				if failures >= 2 {
					return 0
				}
				if !c.wait(ctx, 2*time.Second) {
					break
				}
				continue
			}
			retry = sampleInterval
		}
		if !c.enabled() {
			break
		}
		var lease time.Duration
		lease, code = c.post(ctx, sample)
		if code == 200 && sample != nil {
			sent++
			failures = 0
		}
		c.status(code, sent, failures)
		if code != 200 {
			return code
		}
		// Count elapsed time conservatively. Subsequent posts can renew the
		// lease only while an authorized Viewer asks for new readings.
		until = start.Add(lease)
		if lease == 0 {
			retry = leaseInterval
		} else if sample == nil {
			continue // first read immediately after a positive lease
		}
		at := start.Add(retry)
		if !at.Before(stop) || !c.wait(ctx, at.Sub(c.now())) {
			break
		}
	}
	return code
}

func waitLive(ctx context.Context, delay time.Duration) bool {
	if delay <= 0 {
		return ctx.Err() == nil
	}
	timer := time.NewTimer(delay)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return false
	case <-timer.C:
		return true
	}
}

func liveEnabled() bool {
	for _, file := range []string{"enabled", "live.enabled"} {
		st, err := os.Lstat(liveHome + file)
		if err != nil || !st.Mode().IsRegular() {
			return false
		}
	}
	_, err := os.Stat(liveRAM + "resume")
	return os.IsNotExist(err)
}

func writeLiveStatus(code, sent, miss int) {
	line := fmt.Sprintf("%d live-http=%03d sent=%d usb-misses=%d\n", time.Now().Unix(), code, sent, miss)
	if os.WriteFile(liveRAM+".live-status", []byte(line), 0600) == nil {
		_ = os.Rename(liveRAM+".live-status", liveRAM+"live-status")
	}
}

func runLive(client *http.Client, header []byte) int {
	defer client.CloseIdleConnections()
	tick, err := strconv.ParseInt(os.Getenv("PW_MINUTE_START"), 10, 64)
	now := time.Now()
	// Never roll a delayed historical upload over into the next minute.
	if err != nil || tick > now.Unix() || tick/60 != now.Unix()/60 || !liveEnabled() {
		return 0
	}
	remaining := now.Truncate(time.Minute).Add(time.Minute).Sub(now)
	// Monotonic deadline, independent of later NTP clock changes.
	deadline := now.Add(remaining - time.Second)
	ctx, cancel := context.WithDeadline(context.Background(), deadline)
	defer cancel()
	client.Timeout = 3500 * time.Millisecond
	cycle := liveCycle{
		now: time.Now, wait: waitLive, enabled: liveEnabled, read: readLive,
		post: func(ctx context.Context, sample *liveObservation) (time.Duration, int) {
			return livePost(ctx, client, liveEndpoint, header, sample)
		},
		status: writeLiveStatus,
	}
	return cycle.poll(ctx, deadline.Add(-1500*time.Millisecond))
}
