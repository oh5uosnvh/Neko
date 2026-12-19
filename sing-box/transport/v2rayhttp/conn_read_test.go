package v2rayhttp

import (
	"io"
	"net"
	"net/http"
	"testing"
	"time"

	N "github.com/sagernet/sing/common/network"
)

// A small protocol-header read can leave the first application frame in the
// HTTP parser's readahead. The copy path is allowed to unwrap between reads.
func TestHTTP1ReadAheadSurvivesUnwrap(t *testing.T) {
	client, peer := net.Pipe()
	defer client.Close()
	defer peer.Close()
	go func() {
		_, _ = io.WriteString(peer, "HTTP/1.1 200 OK\r\n\r\nHfirst frame")
		peer.Close()
	}()
	client.SetDeadline(time.Now().Add(2 * time.Second))
	req, _ := http.NewRequest(http.MethodGet, "http://example.invalid/", nil)
	conn := NewHTTP1Conn(client, req)
	var header [1]byte
	if _, err := io.ReadFull(conn, header[:]); err != nil || header[0] != 'H' {
		t.Fatalf("protocol header: %q, %v", header, err)
	}
	payload, err := io.ReadAll(N.UnwrapReader(conn))
	if err != nil || string(payload) != "first frame" {
		t.Fatalf("after unwrapping: %q, %v", payload, err)
	}
}
