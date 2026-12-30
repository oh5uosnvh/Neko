package bitboo

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"encoding/base64"
	"encoding/binary"
	"testing"
	"time"
)

func TestParseSuffix(t *testing.T) {
	for _, tc := range []struct {
		in   string
		mode Mode
		base string
	}{
		{"73deff0e-c0af-4bc5-9e4b-f77403fdf731#bitboo-D", ModeD, "73deff0e-c0af-4bc5-9e4b-f77403fdf731"},
		{"73deff0e-c0af-4bc5-9e4b-f77403fdf731#BITBOO-r", ModeR, "73deff0e-c0af-4bc5-9e4b-f77403fdf731"},
		{"73deff0e-c0af-4bc5-9e4b-f77403fdf731", "", "73deff0e-c0af-4bc5-9e4b-f77403fdf731"},
		{"73deff0e-c0af-4bc5-9e4b-f77403fdf731#bitboo-X", "", "73deff0e-c0af-4bc5-9e4b-f77403fdf731#bitboo-X"},
	} {
		mode, base := ParseSuffix(tc.in)
		if mode != tc.mode || base != tc.base {
			t.Fatalf("ParseSuffix(%q) = %q,%q", tc.in, mode, base)
		}
	}
}

func TestSignD(t *testing.T) {
	psk := []byte("bitboo-hk-1")
	sig, err := SignD(psk)
	if err != nil {
		t.Fatal(err)
	}
	raw, err := base64.StdEncoding.DecodeString(sig)
	if err != nil {
		t.Fatal(err)
	}
	if len(raw) != 32+11+16 {
		t.Fatalf("unexpected signature length %d", len(raw))
	}
	salt := raw[:32]
	key := deriveKey("bpsk-v2 auth subkey", append(append([]byte{}, psk...), salt...))
	block, _ := aes.NewCipher(key)
	aead, _ := cipher.NewGCM(block)
	pt, err := aead.Open(nil, make([]byte, 12), raw[32:], nil)
	if err != nil {
		t.Fatal(err)
	}
	if pt[0] != 0x02 {
		t.Fatalf("unexpected version byte %x", pt[0])
	}
	ts := binary.BigEndian.Uint64(pt[1:9])
	if delta := time.Now().Unix() - int64(ts); delta < -2 || delta > 2 {
		t.Fatalf("timestamp skew %d", delta)
	}
}

func TestCachedHeaderDecrypt(t *testing.T) {
	header, err := headerFor("73deff0e-c0af-4bc5-9e4b-f77403fdf731", "bitboo-hk-1", "")
	if err != nil {
		t.Fatal(err)
	}
	if len(header) < 243 || header[0] == 0x62 {
		t.Fatalf("unexpected header: len=%d first=%x", len(header), header[0])
	}
	// header length must equal 243 + u16 carried inside the psk signature
	salt := header[:32]
	psk := []byte("bitboo-hk-1")
	key := deriveKey("bpsk-v2 auth subkey", append(append([]byte{}, psk...), salt...))
	block, _ := aes.NewCipher(key)
	aead, _ := cipher.NewGCM(block)
	pt, err := aead.Open(nil, make([]byte, 12), header[48:75], nil)
	if err != nil {
		t.Fatalf("signature decrypt: %v", err)
	}
	u16 := int(binary.BigEndian.Uint16(pt[9:11]))
	if len(header) != 243+u16 {
		t.Fatalf("header length %d != 243+%d", len(header), u16)
	}
}

func TestClientCertificate(t *testing.T) {
	cert, err := clientCertificate("bitboo-hk-1")
	if err != nil {
		t.Fatal(err)
	}
	if len(cert.Certificate) == 0 || cert.PrivateKey == nil {
		t.Fatal("empty certificate bundle")
	}
}

func TestStreamRequestContextOutlivesDialContext(t *testing.T) {
	parent, cancelParent := context.WithCancel(context.Background())
	stream, cancelStream := newStreamRequestContext(parent)
	cancelParent()
	select {
	case <-stream.Done():
		t.Fatal("stream context canceled with dial context")
	default:
	}
	cancelStream()
	select {
	case <-stream.Done():
	case <-time.After(time.Second):
		t.Fatal("stream context did not cancel on stream close")
	}
}
