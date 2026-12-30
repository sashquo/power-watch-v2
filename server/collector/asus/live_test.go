package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

const testRead = `{"online":true,"metrics":{"output_total_w":0,"battery_soc_pct":100},"extra":{"usb":{"version":1,"cdc_ok":true,"hid_ok":true,"ac_present":true}}}`

func TestLiveUSB(t *testing.T) {
	now := time.Date(2026, 12, 30, 5, 15, 2, 123456789, time.UTC)
	for _, bad := range []string{"", "not json", `{"online":false}`, `{"online":true,"metrics":null,"extra":{}}`, testRead + strings.Repeat(" ", 4096)} {
		if observation([]byte(bad), now, now) != nil {
			t.Fatal("invalid sample accepted")
		}
	}
	for _, age := range []time.Duration{-time.Second, 4 * time.Second} {
		if observation([]byte(testRead), now, now.Add(age)) != nil {
			t.Fatal("invalid age accepted")
		}
	}
	sample := observation([]byte(testRead), now, now.Add(100*time.Millisecond))
	if sample == nil || sample.At != "2026-12-30T05:15:02.123Z" || !strings.Contains(string(sample.Extra), `"ac_present":true`) ||
		!strings.Contains(string(sample.Metrics), `"output_total_w":0`) {
		t.Fatal("missing fields or incorrect UTC sample time")
	}
}

func TestLiveExchange(t *testing.T) {
	for _, test := range []struct {
		body     string
		status   int
		expected int
		lease    int
	}{
		{`{"live_for_s":30}`, 200, 200, 30},
		{`{"live_for_s":0}`, 200, 200, 0},
		{`{"live_for_s":31}`, 200, 0, 0},
		{`{"live_for_s":-1}`, 200, 0, 0},
		{`{"live_for_s":1,"other":1}`, 200, 0, 0},
		{`{"live_for_s":null}`, 200, 0, 0},
		{`{"live_for_s":"3"}`, 200, 0, 0},
		{`{"live_for_s":5} {}`, 200, 0, 0},
		{`{"live_for_s":1}` + strings.Repeat(" ", 257), 200, 0, 0},
		{`{}`, 200, 0, 0},
		{"", 429, 429, 0},
		{"", 401, 401, 0},
		{"", 307, 307, 0},
	} {
		var total atomic.Int32
		client, url := localRelay(t, func(w http.ResponseWriter, r *http.Request) {
			count := int(total.Add(1))
			if r.Header.Get("Authorization") != dummyBearer || r.Method != "POST" || r.URL.Path != "/internal/ecoflow/live" || r.TLS == nil || r.Header.Get("Content-Type") != "application/json" {
				t.Error("wrong live transport")
			}
			payload, err := io.ReadAll(r.Body)
			var m map[string]json.RawMessage
			if err != nil || json.Unmarshal(payload, &m) != nil || string(m["source_id"]) != `"home-ups"` || len(m) != count {
				t.Error("bad request shape")
			}
			if count == 2 && (!strings.Contains(string(m["sample"]), `"online":true`) || !strings.Contains(string(m["sample"]), `"observed_at":`)) {
				t.Error("missing live sample")
			}
			if test.status == 307 {
				w.Header().Set("Location", "/should-not-follow")
			}
			w.WriteHeader(test.status)
			io.WriteString(w, test.body)
		})
		url = strings.TrimSuffix(url, relayPath) + "/internal/ecoflow/live"
		if _, code := livePost(t.Context(), client, url, []byte("invalid"), nil); code != 0 {
			t.Error("invalid token accepted")
		}
		for _, s := range []*liveObservation{nil, observation([]byte(testRead), time.Now(), time.Now())} {
			lease, code := livePost(t.Context(), client, url, []byte(strings.TrimSpace(dummyHeader)), s)
			if code != test.expected || lease != time.Duration(test.lease)*time.Second {
				t.Errorf("status=%d, lease=%v for response %q", code, lease, test.body)
			}
		}
		if count := total.Load(); count != 2 {
			t.Errorf("got %d requests, want 2", count)
		}
	}
}

func TestLiveCanceled(t *testing.T) {
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		t.Error("request should not be sent with canceled context")
	}))
	defer s.Close()
	ctx, cancel := context.WithCancel(t.Context())
	cancel()
	if _, code := livePost(ctx, s.Client(), s.URL, []byte(strings.TrimSpace(dummyHeader)), nil); code != 0 {
		t.Fatal("expected canceled POST")
	}
	if waitLive(ctx, time.Second) {
		t.Fatal("wait should return immediately on cancellation")
	}
}

func TestLiveClock(t *testing.T) {
	for _, tc := range []struct {
		name     string
		leases   []int
		fail     int
		expected string
		reads    int
	}{
		{"idle", []int{0}, 0, "q0 q8 q16", 0},
		{"on demand", []int{0, 12, 10, 8, 0}, 0, "q0 q8 s8 s9 s10", 3},
		{"no stale after disconnect", []int{20}, 2, "q0", 2},
		{"usb recovery", []int{20, 0}, 1, "q0 s2 q10", 2},
		{"lease expiry", []int{1, 1, 0}, 0, "q0 s0 q1 q9", 1},
		{"http error", []int{20, 20, -1}, 0, "q0 s0 s1", 2},
		{"rate cap", []int{30}, 0, "q0 s0 s1 s2 s3 s4 s5 s6 s7 s8 s9 s10 s11 s12 s13 s14 s15 s16", 17},
	} {
		t.Run(tc.name, func(t *testing.T) {
			base := time.Now()
			now := base
			var actions []string
			reads := 0
			c := liveCycle{
				now:     func() time.Time { return now },
				enabled: func() bool { return true },
				wait:    func(_ context.Context, d time.Duration) bool { now = now.Add(d); return true },
				read: func(context.Context) []byte {
					reads++
					if reads <= tc.fail {
						return nil
					}
					return []byte(testRead)
				},
				post: func(_ context.Context, s *liveObservation) (time.Duration, int) {
					event := "q"
					if s != nil {
						event = "s"
					}
					i := min(len(actions), len(tc.leases)-1)
					actions = append(actions, fmt.Sprint(event, int(now.Sub(base).Seconds())))
					if len(actions) > 20 {
						t.Fatal("unbounded polling")
					}
					if tc.leases[i] < 0 {
						return 0, 429
					}
					return time.Duration(tc.leases[i]) * time.Second, 200
				},
				status: func(int, int, int) {},
			}
			c.poll(t.Context(), base.Add(17*time.Second))
			if strings.Join(actions, " ") != tc.expected || reads != tc.reads {
				t.Errorf("actual actions=%v reads=%d", actions, reads)
			}
		})
	}
}
