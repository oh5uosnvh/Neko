package ninja

import (
	"bufio"
	"crypto/sha1"
	"encoding/base64"
	"io"
	"net"
	"net/textproto"
	"strings"
	"testing"
	"time"
)

func TestWSHeadersAndRoundTrip(t *testing.T) {
	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	a.SetDeadline(time.Now().Add(3 * time.Second))
	b.SetDeadline(time.Now().Add(3 * time.Second))
	done := make(chan error, 1)
	go func() {
		reader := bufio.NewReader(b)
		line, err := reader.ReadString('\n')
		if err != nil {
			done <- err
			return
		}
		if line != "GET /fixture HTTP/1.1\r\n" {
			done <- io.ErrUnexpectedEOF
			return
		}
		headers, err := textproto.NewReader(reader).ReadMIMEHeader()
		if err != nil {
			done <- err
			return
		}
		if headers.Get("Host") != "fixture.invalid" || headers.Get("X-Fixture") != "one" || headers.Get("X-Merged") != "two" || headers.Get("Upgrade") != "websocket" {
			done <- io.ErrUnexpectedEOF
			return
		}
		digest := sha1.Sum([]byte(headers.Get("Sec-WebSocket-Key") + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"))
		_, err = io.WriteString(b, "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "+base64.StdEncoding.EncodeToString(digest[:])+"\r\n\r\n")
		if err != nil {
			done <- err
			return
		}
		var frame [10]byte
		_, err = io.ReadFull(reader, frame[:])
		if err == nil {
			for i := 0; i < 4; i++ {
				frame[6+i] ^= frame[2+i]
			}
			if frame[0] != 0x82 || frame[1] != 0x84 || string(frame[6:]) != "ping" {
				err = io.ErrUnexpectedEOF
			}
		}
		if err == nil {
			_, err = b.Write([]byte{0x82, 4, 'p', 'o', 'n', 'g'})
		}
		done <- err
	}()
	c, err := NewWSConnWithHeaders(a, "fixture.invalid", "/fixture", map[string]string{"X-Fixture": "one", "X-Merged": "two", "Upgrade": "malicious"})
	if err != nil {
		t.Fatal(err)
	}
	if _, err = c.Write([]byte("ping")); err != nil {
		t.Fatal(err)
	}
	var p [4]byte
	if _, err = io.ReadFull(c, p[:]); err != nil || string(p[:]) != "pong" {
		t.Fatalf("bad response %v", err)
	}
	if err = <-done; err != nil {
		t.Fatal(err)
	}
}
func TestWSRejectHeaderInjection(t *testing.T) {
	_, err := NewWSConnWithHeaders(nil, "fixture.invalid", "/", map[string]string{"X-Test": "x\r\nInjected: yes"})
	if err == nil || !strings.Contains(err.Error(), "header") {
		t.Fatal("header injection accepted")
	}
}
