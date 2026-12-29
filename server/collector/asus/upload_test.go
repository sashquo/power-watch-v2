package main

import (
	"bytes"
	"crypto/x509"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

const (
	dummyBearer = "Bearer " + "test_only_0123456789-0123456789_ab"
	dummyHeader = "Authorization: " + dummyBearer + "\n"
	relayPath   = "/internal/ecoflow/relay"
	newAck      = `{"accepted":1,"inserted":1}`
)

func sampleBatch(n int) string {
	samples := make([]string, n)
	for i := range samples {
		samples[i] = fmt.Sprintf(`{"id":"pw-usb-%d","observed_at":"2026-12-20T10:%02d:00Z","online":true,"metrics":{"battery_soc_pct":78}}`, 1797762240+60*i, 24+i)
	}
	return `{"source_id":"home-ups","samples":[` + strings.Join(samples, ",") + `]}`
}

// Exercise the real uploader transport with a private trust pool and loopback only.
func localRelay(t *testing.T, handler http.HandlerFunc) (*http.Client, string) {
	t.Helper()
	s := httptest.NewTLSServer(handler)
	t.Cleanup(s.Close)
	roots := x509.NewCertPool()
	roots.AddCert(s.Certificate())
	client := newClient(roots)
	t.Cleanup(client.CloseIdleConnections)
	return client, s.URL + relayPath
}

func TestSubmit(t *testing.T) {
	one, four := sampleBatch(1), sampleBatch(4)
	duplicate := `{"accepted":1,"inserted":0}`
	partial := `{"accepted":4,"inserted":2}`
	paddedAck := newAck + strings.Repeat(" ", 4096-len(newAck))
	for _, tc := range []struct {
		name, body string
		status     int
		reply      string
		wantCode   int
		wantOutput string
	}{
		{"new", one, 200, newAck, 200, newAck + "\n"},
		{"duplicate", one, 200, duplicate, 200, duplicate + "\n"},
		{"four with duplicates", four, 200, partial, 200, partial + "\n"},
		{"canonical output only", one, 200, `{"inserted":1,"detail":"discard","accepted":1}`, 200, newAck + "\n"},
		{"at limit", one, 200, paddedAck, 200, newAck + "\n"},
		{"over limit", one, 200, paddedAck + " ", 0, ""},
		{"empty", one, 200, "", 0, ""},
		{"invalid JSON", one, 200, `{"accepted":1,`, 0, ""},
		{"trailing JSON", one, 200, newAck + newAck, 0, ""},
		{"too few accepted", four, 200, newAck, 0, ""},
		{"too many accepted", one, 200, partial, 0, ""},
		{"missing inserted", one, 200, `{"accepted":1}`, 0, ""},
		{"null inserted", one, 200, `{"accepted":1,"inserted":null}`, 0, ""},
		{"negative inserted", one, 200, `{"accepted":1,"inserted":-1}`, 0, ""},
		{"too many inserted", one, 200, `{"accepted":1,"inserted":2}`, 0, ""},
		{"wrong type", one, 200, `{"accepted":1,"inserted":"0"}`, 0, ""},
		{"unauthorized", one, 401, newAck, 401, ""},
		{"rate limited", one, 429, newAck, 429, ""},
		{"redirect", one, 302, newAck, 302, ""},
		{"redirect retaining POST", one, 307, newAck, 307, ""},
	} {
		t.Run(tc.name, func(t *testing.T) {
			var calls atomic.Int32
			client, url := localRelay(t, func(w http.ResponseWriter, r *http.Request) {
				calls.Add(1)
				if r.Method != http.MethodPost || r.URL.RequestURI() != relayPath || r.TLS == nil {
					t.Error("expected one HTTPS POST to the relay path")
					http.Error(w, "unexpected request", http.StatusBadRequest)
					return
				}
				if r.Header.Get("Authorization") != dummyBearer || r.Header.Get("Content-Type") != "application/json" {
					t.Error("unexpected authorization or content type")
				}
				body, err := io.ReadAll(r.Body)
				if err != nil || string(body) != tc.body {
					t.Errorf("request body changed or unreadable: %v", err)
				}
				if tc.status >= 300 && tc.status < 400 {
					w.Header().Set("Location", "/must-not-follow")
				}
				w.WriteHeader(tc.status)
				io.WriteString(w, tc.reply)
			})
			var output bytes.Buffer
			code := submit(client, []byte(dummyHeader), []byte(tc.body), url, &output)
			if calls.Load() != 1 || code != tc.wantCode || output.String() != tc.wantOutput {
				t.Fatalf("got %d requests, code %d, output %q; want 1, %d, %q", calls.Load(), code, output.String(), tc.wantCode, tc.wantOutput)
			}
		})
	}
}

func TestSubmitRejectsInvalidInputsLocally(t *testing.T) {
	client, url := localRelay(t, func(w http.ResponseWriter, r *http.Request) {
		t.Error("invalid input reached the server")
		http.Error(w, "unexpected request", http.StatusBadRequest)
	})
	one := sampleBatch(1)
	for _, tc := range []struct{ name, header, body string }{
		{"missing auth", "", one},
		{"short token", "Authorization: Bearer " + strings.Repeat("x", 31), one},
		{"long token", "Authorization: Bearer " + strings.Repeat("x", 129), one},
		{"additional header", dummyHeader + "X-Fake: value", one},
		{"malformed JSON", dummyHeader, one + "}"},
		{"wrong source", dummyHeader, strings.Replace(one, "home-ups", "other-ups", 1)},
		{"missing samples", dummyHeader, `{"source_id":"home-ups"}`},
		{"empty batch", dummyHeader, sampleBatch(0)},
		{"too many samples", dummyHeader, sampleBatch(5)},
		{"oversized body", dummyHeader, one + strings.Repeat(" ", 32769-len(one))},
	} {
		t.Run(tc.name, func(t *testing.T) {
			var output bytes.Buffer
			code := submit(client, []byte(tc.header), []byte(tc.body), url, &output)
			if code != 0 || output.Len() != 0 {
				t.Fatalf("invalid input returned code %d and %d bytes", code, output.Len())
			}
		})
	}
}

func TestSubmitRejectsUntrustedTLS(t *testing.T) {
	s := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		t.Error("HTTP request reached an untrusted server")
	}))
	s.Config.ErrorLog = log.New(io.Discard, "", 0) // Expected handshake failure.
	s.StartTLS()
	defer s.Close()
	client := newClient(x509.NewCertPool())
	defer client.CloseIdleConnections()
	var output bytes.Buffer
	code := submit(client, []byte(dummyHeader), []byte(sampleBatch(1)), s.URL+relayPath, &output)
	if code != 0 || output.Len() != 0 {
		t.Fatalf("untrusted TLS returned code %d and %d bytes", code, output.Len())
	}
}

func TestSubmitTimeoutAndRetry(t *testing.T) {
	var calls atomic.Int32
	release := make(chan struct{})
	body := []byte(sampleBatch(1))
	client, url := localRelay(t, func(w http.ResponseWriter, r *http.Request) {
		got, err := io.ReadAll(r.Body)
		if err != nil || !bytes.Equal(got, body) {
			t.Errorf("expected the original sample on each attempt: %v", err)
		}
		if calls.Add(1) == 1 {
			// The server stored the request but the reply never arrived.
			<-release
			return
		}
		io.WriteString(w, `{"accepted":1,"inserted":0}`)
	})
	normalTimeout := client.Timeout
	client.Timeout = time.Second
	var output bytes.Buffer
	code := submit(client, []byte(dummyHeader), body, url, &output)
	close(release)
	if code != 0 || output.Len() != 0 || calls.Load() != 1 {
		t.Fatalf("timed out with code %d, %d output bytes, %d requests", code, output.Len(), calls.Load())
	}
	client.Timeout = normalTimeout
	code = submit(client, []byte(dummyHeader), body, url, &output)
	if code != 200 || output.String() != `{"accepted":1,"inserted":0}`+"\n" || calls.Load() != 2 {
		t.Fatalf("retry returned code %d, output %q, %d requests", code, output.String(), calls.Load())
	}
}

func TestSubmitFailedAckWrite(t *testing.T) {
	client, url := localRelay(t, func(w http.ResponseWriter, r *http.Request) {
		io.WriteString(w, newAck)
	})
	reader, writer := io.Pipe()
	reader.Close()
	defer writer.Close()
	if code := submit(client, []byte(dummyHeader), []byte(sampleBatch(1)), url, writer); code != 0 {
		t.Fatalf("failed acknowledgement write returned code %d", code)
	}
}
