package vless

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/metacubex/mihomo/transport/vless/encryption"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing-vmess"
	wire "github.com/sagernet/sing-vmess/vless"
	M "github.com/sagernet/sing/common/metadata"
)

// Like the HTTP/2 and WebSocket streams, this transport has no socket deadline API.
type deadlineLessStream struct{ net.Conn }

func (deadlineLessStream) SetDeadline(time.Time) error { return os.ErrInvalid }

type deadlineLessTransport struct{ addr string }

func (tr deadlineLessTransport) DialContext(ctx context.Context) (net.Conn, error) {
	c, err := (&net.Dialer{}).DialContext(ctx, "tcp", tr.addr)
	if err != nil {
		return nil, err
	}
	return deadlineLessStream{c}, nil
}
func (deadlineLessTransport) Close() error { return nil }

type lostReplyConn struct{ net.Conn }

func (lostReplyConn) Write([]byte) (int, error) { return 0, io.ErrClosedPipe }

func TestEncryptedOutboundRoundTrip(t *testing.T) {
	for _, stream := range []bool{false, true} {
		name := "raw-tcp"
		if stream {
			name = "stream-without-deadlines"
		}
		t.Run(name, func(t *testing.T) {
			secret, public, _, err := encryption.GenX25519("")
			if err != nil {
				t.Fatal(err)
			}
			srv, err := encryption.NewServer("mlkem768x25519plus.xorpub.60s." + secret)
			if err != nil {
				t.Fatal("failed to create local encryption server")
			}
			defer srv.Close()
			ln, err := net.Listen("tcp4", "127.0.0.1:0")
			if err != nil {
				t.Fatal(err)
			}
			defer ln.Close()
			ctx, cancel := context.WithTimeout(t.Context(), 12*time.Second)
			defer cancel()
			ob, err := NewOutbound(ctx, nil, log.NewNOPFactory().Logger(), "test", option.VLESSOutboundOptions{
				ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: uint16(ln.Addr().(*net.TCPAddr).Port)},
				UUID:          "00000000-0000-4000-8000-000000000001", Encryption: "mlkem768x25519plus.xorpub.0rtt." + public,
			})
			if err != nil {
				t.Fatal(err)
			}
			if stream {
				ob.(*Outbound).transport = deadlineLessTransport{ln.Addr().String()}
			}
			dst := M.ParseSocksaddr("example.test:443")
			// Lose the server's session after a successful resumption. Test both
			// a delivered rejection and a transport closed before it arrives.
			for step, resumed := range []bool{false, true, true, false, true} {
				step, resumed := step, resumed
				reject := step == 2
				if reject {
					srv.RWLock.Lock()
					clear(srv.Sessions)
					srv.RWLock.Unlock()
				}
				peer := make(chan error, 1)
				go func() {
					peer <- func() error {
						c, err := ln.Accept()
						if err != nil {
							return err
						}
						defer c.Close()
						deadline, _ := ctx.Deadline()
						if err = c.SetDeadline(deadline); err != nil {
							return err
						}
						if reject && stream {
							c = lostReplyConn{c}
						}
						secure, err := srv.Handshake(c, nil)
						if reject {
							if err == nil || err.Error() != "expired ticket" {
								return fmt.Errorf("expected rejection of forgotten ticket, got %v", err)
							}
							return nil
						}
						if err != nil {
							return err
						}
						if (secure.PreWrite != nil) != resumed {
							return fmt.Errorf("unexpected session resumption state: want %t", resumed)
						}
						req, err := wire.ReadRequest(secure)
						if err != nil {
							return err
						}
						if req.Command != vmess.CommandTCP || req.Destination != dst || req.UUID != ([16]byte{6: 0x40, 8: 0x80, 15: 1}) {
							return errors.New("incorrect decrypted VLESS request")
						}
						var payload [4]byte
						if _, err = io.ReadFull(secure, payload[:]); err != nil {
							return err
						}
						if string(payload[:]) != "ping" {
							return errors.New("incorrect decrypted payload")
						}
						_, err = secure.Write([]byte("\x00\x00pong"))
						return err
					}()
				}()
				c, err := ob.DialContext(ctx, "tcp", dst)
				if err != nil {
					t.Fatal(err)
				}
				defer c.Close()
				if _, err = c.Write([]byte("ping")); err != nil {
					t.Fatal(err)
				}
				var reply [4]byte
				_, err = io.ReadFull(c, reply[:])
				if reject {
					if err == nil {
						t.Fatal("forgotten ticket accepted")
					}
					if err = <-peer; err != nil {
						t.Fatal(err)
					}
					continue
				}
				if err != nil {
					t.Fatalf("connection %d: client: %v, server: %v", step+1, err, <-peer)
				}
				if string(reply[:]) != "pong" {
					t.Fatal("incorrect response")
				}
				if err = <-peer; err != nil {
					t.Fatal(err)
				}
			}
		})
	}
}

// Do not let a stalled server hold a multiplexed stream after dial cancellation.
func TestEncryptedHandshakeCancellation(t *testing.T) {
	_, public, _, err := encryption.GenX25519("")
	if err != nil {
		t.Fatal(err)
	}
	client, err := encryption.NewClient("mlkem768x25519plus.xorpub.0rtt." + public)
	if err != nil {
		t.Fatal("create test client")
	}
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	started := make(chan error, 1)
	closed := make(chan error, 1)
	go func() {
		c, err := ln.Accept()
		if err != nil {
			started <- err
			return
		}
		defer c.Close()
		if err = c.SetDeadline(time.Now().Add(4 * time.Second)); err != nil {
			started <- err
			return
		}
		var first [1]byte
		_, err = io.ReadFull(c, first[:])
		started <- err
		if err != nil {
			return
		}
		_, err = io.Copy(io.Discard, c)
		closed <- err
	}()
	dialer := &vlessDialer{encryption: client, transport: deadlineLessTransport{ln.Addr().String()}}
	result := make(chan error, 1)
	go func() {
		c, err := dialer.openStream(ctx)
		if c != nil {
			c.Close()
		}
		result <- err
	}()
	select {
	case err = <-started:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(4 * time.Second):
		t.Fatal("peer received no handshake")
	}
	cancel()
	select {
	case err = <-result:
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("expected canceled handshake, got %v", err)
		}
	case <-time.After(4 * time.Second):
		t.Fatal("stalled handshake did not cancel")
	}
	if err = <-closed; err != nil {
		t.Fatalf("peer did not observe stream closure: %v", err)
	}
}

func TestInvalidEncryptionIsRedacted(t *testing.T) {
	const input = "invalid-test-secret"
	_, err := NewOutbound(t.Context(), nil, log.NewNOPFactory().Logger(), "test", option.VLESSOutboundOptions{ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: 443}, Encryption: input})
	if err == nil || strings.Contains(err.Error(), input) {
		t.Fatal("invalid encryption should be rejected without echoing the input")
	}
}
