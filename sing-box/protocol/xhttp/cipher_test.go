package xhttp

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/md5"
	M "github.com/sagernet/sing/common/metadata"
	"io"
	"net"
	"testing"
	"time"
)

// Peer independently checks the pre26 bare-TCP framing, not HTTP SplitHTTP.
func TestPrivateXHTTPWireLoopback(t *testing.T) {
	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	a.SetDeadline(time.Now().Add(3 * time.Second))
	b.SetDeadline(time.Now().Add(3 * time.Second))
	key := md5.Sum([]byte("fixture-key"))
	magic := md5.Sum([]byte("fixture-key" + magicSuffix))
	sess := bytes.Repeat([]byte{0x42}, 68)
	token := []byte{1, 2, 3, 4}
	done := make(chan error, 1)
	go func() {
		header := make([]byte, 145+len(token)+17)
		_, err := io.ReadFull(b, header)
		if err == nil && (!bytes.Equal(header[:68], sess) || !bytes.Equal(header[128:144], magic[:]) || header[144] != 4 || !bytes.Equal(header[145:149], token) || header[149] != 16) {
			err = io.ErrUnexpectedEOF
		}
		if err == nil {
			block, _ := aes.NewCipher(key[:])
			ctr := cipher.NewCTR(block, header[len(header)-16:])
			enc := make([]byte, 11)
			_, err = io.ReadFull(b, enc)
			ctr.XORKeyStream(enc, enc)
			if err == nil && !bytes.Equal(enc, []byte{1, 1, 2, 3, 4, 0, 80, 'p', 'i', 'n', 'g'}) {
				err = io.ErrUnexpectedEOF
			}
		}
		if err == nil {
			iv := bytes.Repeat([]byte{7}, 16)
			reply := append([]byte(nil), header...)
			copy(reply[len(reply)-16:], iv)
			block, _ := aes.NewCipher(key[:])
			ctr := cipher.NewCTR(block, iv)
			payload := []byte("pong")
			ctr.XORKeyStream(payload, payload)
			reply = append(reply, payload...)
			for _, part := range [][]byte{reply[:140], reply[140:]} {
				_, err = b.Write(part)
				if err != nil {
					break
				}
			}
		}
		done <- err
	}()
	method, err := NewStreamCipher("fixture-key")
	if err != nil {
		t.Fatal(err)
	}
	c := method.ClientConn(a, M.ParseSocksaddr("1.2.3.4:80"), sess, token)
	if _, err = c.Write([]byte("ping")); err != nil {
		t.Fatal(err)
	}
	var response [4]byte
	if _, err = io.ReadFull(c, response[:]); err != nil || string(response[:]) != "pong" {
		t.Fatalf("response mismatch %v", err)
	}
	if err = <-done; err != nil {
		t.Fatal(err)
	}
	if _, err = NewStreamCipher(""); err == nil {
		t.Fatal("default service credential must not exist")
	}
}
