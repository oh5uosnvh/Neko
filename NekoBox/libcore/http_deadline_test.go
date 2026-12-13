package libcore

import (
	"bufio"
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"

	"github.com/sagernet/sing/protocol/socks/socks5"
)

func TestHTTPWholeRequestDeadlineIncludesBody(t *testing.T) {
	for _, proxied := range []bool{true, false} {
		name := "direct"
		if proxied {
			name = "proxy"
		}
		t.Run(name, func(t *testing.T) {
			disconnected := make(chan struct{})
			var directHits atomic.Int32
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				directHits.Add(1)
				w.Header().Set("Content-Length", "20")
				_, _ = io.WriteString(w, "partial")
				w.(http.Flusher).Flush()
				<-r.Context().Done()
				close(disconnected)
			}))
			defer server.Close()

			client := NewHttpClient()
			defer client.Close()
			var proxyResult <-chan error
			if proxied {
				port, done := serveTestSocks5(t, func(conn net.Conn, reader *bufio.Reader) error {
					if err := socks5.WriteAuthResponse(conn, socks5.AuthResponse{Method: socks5.AuthTypeNotRequired}); err != nil {
						return err
					}
					if _, err := socks5.ReadRequest(reader); err != nil {
						return err
					}
					// SOCKS success reply with an IPv4 bind address; serve HTTP locally on the tunnel.
					if _, err := conn.Write([]byte{5, 0, 0, 1, 127, 0, 0, 1, 0, 0}); err != nil {
						return err
					}
					if _, err := http.ReadRequest(reader); err != nil {
						return err
					}
					if _, err := io.WriteString(conn, "HTTP/1.1 200 OK\r\nContent-Length: 20\r\n\r\npartial"); err != nil {
						return err
					}
					_, err := reader.ReadByte()
					return err
				})
				proxyResult = done
				client.ForceSocks5(port)
			}
			client.TryH3Direct() // Must not override forced proxy.

			req := client.NewRequestWithTimeout(750).(*httpRequest)
			defer req.Cancel()
			if err := req.SetURL(server.URL); err != nil {
				t.Fatal(err)
			}
			response, err := req.Execute()
			if err != nil {
				t.Fatalf("headers should arrive before the deadline: %v", err)
			}
			if _, err := response.GetContentWithLimit(1024); err == nil || !errors.Is(req.request.Context().Err(), context.DeadlineExceeded) {
				t.Fatalf("stalled body did not consume the original request deadline: %v", err)
			}
			if proxied {
				awaitTestSocksDisconnect(t, proxyResult)
				if directHits.Load() != 0 {
					t.Fatal("proxy deadline caused a direct request")
				}
			} else {
				select {
				case <-disconnected:
				case <-time.After(2 * time.Second):
					t.Fatal("server did not observe direct body cancellation")
				}
			}
		})
	}
}

func TestHTTPWholeRequestCancelClosesStalledSocksHandshake(t *testing.T) {
	greeted := make(chan struct{})
	port, proxyResult := serveTestSocks5(t, func(_ net.Conn, reader *bufio.Reader) error {
		close(greeted)
		_, err := reader.ReadByte()
		return err
	})
	client := NewHttpClient()
	defer client.Close()
	client.ForceSocks5(port)
	req := client.NewRequestWithTimeout(10_000)
	defer req.Cancel()
	if err := req.SetURL("http://127.0.0.1:1/"); err != nil {
		t.Fatal(err)
	}
	done := make(chan error, 1)
	go func() {
		_, err := req.Execute()
		done <- err
	}()
	select {
	case <-greeted:
	case <-time.After(2 * time.Second):
		t.Fatal("client did not begin SOCKS handshake")
	}
	req.Cancel()
	select {
	case err := <-done:
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("want request cancellation, got %v", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("request remained blocked")
	}
	// Check before closing HTTPClient: cancellation must reach the in-progress handshake itself.
	awaitTestSocksDisconnect(t, proxyResult)
}

func serveTestSocks5(t *testing.T, handle func(net.Conn, *bufio.Reader) error) (int32, <-chan error) {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = listener.Close() })
	result := make(chan error, 1)
	go func() {
		conn, err := listener.Accept()
		if err != nil {
			result <- err
			return
		}
		defer conn.Close()
		_ = conn.SetDeadline(time.Now().Add(4 * time.Second))
		reader := bufio.NewReader(conn)
		if _, err := socks5.ReadAuthRequest(reader); err != nil {
			result <- err
			return
		}
		result <- handle(conn, reader)
	}()
	return int32(listener.Addr().(*net.TCPAddr).Port), result
}

func awaitTestSocksDisconnect(t *testing.T, result <-chan error) {
	t.Helper()
	select {
	case err := <-result:
		if !errors.Is(err, io.EOF) {
			t.Fatalf("expected SOCKS client disconnect, got %v", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("SOCKS peer remained connected")
	}
}
