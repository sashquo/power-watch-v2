// Outbound requests to the dedicated Power Watch Worker. No listener, proxy,
// redirects, cookies, runtime URL selection or credential logging.
package main

import (
	"bytes"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"regexp"
	"time"
)

const relayBase = "https://power-watch-ecoflow-relay.power-watch-worker.workers.dev/internal/ecoflow/"
const endpoint = relayBase + "relay"
const headerPath = "/jffs/power-watch/relay.header"
const caPath = "/etc/ssl/certs/ca-certificates.crt"

type acknowledgement struct {
	Accepted int  `json:"accepted"`
	Inserted *int `json:"inserted"`
}

var validHeader = regexp.MustCompile("^Authorization: Bearer [a-zA-Z0-9_-]{32,128}$")

func submit(client *http.Client, header, body []byte, target string, writer io.Writer) int {
	var envelope struct {
		SourceID string            `json:"source_id"`
		Samples  []json.RawMessage `json:"samples"`
	}
	auth := bytes.TrimSpace(header)
	if len(body) > 32768 || !validHeader.Match(auth) ||
		json.Unmarshal(body, &envelope) != nil || envelope.SourceID != "home-ups" || len(envelope.Samples) < 1 || len(envelope.Samples) > 4 {
		return 0
	}
	req, err := http.NewRequest(http.MethodPost, target, bytes.NewReader(body))
	if err != nil {
		return 0
	}
	req.Header.Set("Authorization", string(auth[len("Authorization: "):]))
	req.Header.Set("Content-Type", "application/json")
	resp, err := client.Do(req)
	if err != nil {
		return 0
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return resp.StatusCode
	}
	reply, err := io.ReadAll(io.LimitReader(resp.Body, 4097))
	var ack acknowledgement
	if err != nil || len(reply) > 4096 || json.Unmarshal(reply, &ack) != nil || ack.Accepted != len(envelope.Samples) ||
		ack.Inserted == nil || *ack.Inserted < 0 || *ack.Inserted > ack.Accepted {
		return 0
	}
	if json.NewEncoder(writer).Encode(ack) != nil {
		return 0
	}
	return 200
}
func newClient(roots *x509.CertPool) *http.Client {
	return &http.Client{
		Timeout:       12 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
		Transport:     &http.Transport{TLSClientConfig: &tls.Config{RootCAs: roots, MinVersion: tls.VersionTLS12}, DisableCompression: true, MaxResponseHeaderBytes: 16384},
	}
}

func deliver() int {
	live := len(os.Args) == 2 && os.Args[1] == "live"
	if len(os.Args) != 1 && !live {
		return 0
	}
	st, err := os.Lstat(headerPath)
	if err != nil || !st.Mode().IsRegular() || st.Mode().Perm()&0077 != 0 || st.Size() > 180 {
		return 0
	}
	header, err := os.ReadFile(headerPath)
	if err != nil {
		return 0
	}
	ca, err := os.ReadFile(caPath)
	roots := x509.NewCertPool()
	if err != nil || !roots.AppendCertsFromPEM(ca) {
		return 0
	}
	if live {
		return runLive(newClient(roots), bytes.TrimSpace(header))
	}
	payload, err := io.ReadAll(io.LimitReader(os.Stdin, 32769))
	if err != nil {
		return 0
	}
	reply, err := os.OpenFile("response", os.O_WRONLY|os.O_CREATE|os.O_TRUNC, 0600)
	if err != nil {
		return 0
	}
	defer reply.Close()
	return submit(newClient(roots), header, payload, endpoint, reply)
}
func main() {
	code := deliver()
	fmt.Printf("%03d\n", code)
	if code == 0 {
		os.Exit(1)
	}
}
