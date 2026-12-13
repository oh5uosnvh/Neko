package xhttp

// xstream cipher layer for the Heysocks (黑石 VPN) OFFICIAL "xhttp" protocol.
//
// Adapted from the public pre26 xstream implementation. This port is tested
// with synthetic local fixtures; no real-node compatibility claim is implied.

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/md5"
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"net"
	"strconv"
	"strings"
	"sync"

	"github.com/sagernet/sing/common/buf"
	M "github.com/sagernet/sing/common/metadata"
)

const (
	ivSize      = 16
	keySize     = 16 // AES-128
	magicOffset = 128
	sessLen     = 68
	rand60Len   = 60
)

// magicSuffix is the domain-separation string the official kernel appends to
// key1 before MD5 (recovered from libgojni.so PickCipher: fmt.Sprintf with a
// 0x22-byte format string, then ssr/tools.MD5Sum, stored as StreamCipher.magic).
const magicSuffix = "do not hack this protocol please"

// deriveMagic reproduces PickCipher's magic derivation.
func deriveMagic(key1 string) []byte {

	sum := md5.Sum([]byte(key1 + magicSuffix))
	return sum[:]
}

// kdfMD5 reproduces core.Kdf: OpenSSL EVP_BytesToKey with MD5, empty salt.
func kdfMD5(secret []byte, keyLen int) []byte {
	var out []byte
	var prev []byte
	for len(out) < keyLen {
		h := md5.New()
		h.Write(prev)
		h.Write(secret)
		prev = h.Sum(nil)
		out = append(out, prev...)
	}
	return out[:keyLen]
}

// StreamCipher holds the derived AES key and per-key1 magic for a node.
type StreamCipher struct {
	key   []byte // 16 bytes
	magic []byte // 16 bytes: MD5(key1 + magicSuffix), see deriveMagic
}

// NewStreamCipher uses only caller-supplied key material, never a service default.
func NewStreamCipher(password string) (*StreamCipher, error) {
	key1 := strings.SplitN(password, ":", 2)[0]
	if key1 == "" {
		return nil, fmt.Errorf("xhttp: password is required")
	}
	return &StreamCipher{key: kdfMD5([]byte(key1), keySize), magic: deriveMagic(key1)}, nil
}

func decodeHex(s string) []byte {
	if s == "" {
		return nil
	}
	b, err := hex.DecodeString(strings.TrimSpace(s))
	if err != nil {
		return nil
	}
	return b
}

func randBytes(n int) []byte {
	if n <= 0 {
		return nil
	}
	b := make([]byte, n)
	_, _ = rand.Read(b)
	return b
}

func newCTR(key, iv []byte) (cipher.Stream, error) {
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return cipher.NewCTR(block, iv), nil
}

// conn wraps a base byte stream with the xstream AES-CTR cipher.
// Reader/Writer are NEVER replaceable: the CTR state must live for the whole
// connection (FlClash unwrapper bug lesson, 2026-08-29).
type conn struct {
	net.Conn
	cipher      *StreamCipher
	destination M.Socksaddr
	sess        []byte // [0:68] session prelude (from auth material)
	token       []byte // server-validated auth token (from auth material)

	writeMu      sync.Mutex
	writeStarted bool
	writeStream  cipher.Stream

	readMu      sync.Mutex
	readStarted bool
	readStream  cipher.Stream
	readBuf     []byte // accumulates response bytes until MAGIC prefix is parsed
	pending     []byte // decrypted plaintext not yet delivered to caller
}

// ClientConn builds a stream. sess must be 68 bytes, token is the runtime auth
// token (variable length). If sess is short it is right-padded with random bytes.
func (c *StreamCipher) ClientConn(base net.Conn, destination M.Socksaddr, sess, token []byte) net.Conn {
	s := make([]byte, sessLen)
	copy(s, sess)
	if len(sess) < sessLen {
		copy(s[len(sess):], randBytes(sessLen-len(sess)))
	}
	return &conn{
		Conn:        base,
		cipher:      c,
		destination: destination,
		sess:        s,
		token:       token,
	}
}

// buildPrefix assembles the plaintext prefix that precedes the ciphertext:
//
//	sess(68) | rand60 | MAGIC | tokLen | token | ivLen | IV
func (c *conn) buildPrefix(iv []byte) []byte {
	out := make([]byte, 0, sessLen+rand60Len+16+1+len(c.token)+1+ivSize)
	out = append(out, c.sess...)               // [0:68]
	out = append(out, randBytes(rand60Len)...) // [68:128] server ignores
	out = append(out, c.cipher.magic...)       // [128:144] per-key1 derived
	out = append(out, byte(len(c.token)))      // [144]
	out = append(out, c.token...)              // [145:145+tokLen]
	out = append(out, byte(ivSize))            // ivLen
	out = append(out, iv...)                   // IV
	return out
}

// buildHead serializes the SOCKS destination (VMess-style AddrPort).
func (c *conn) buildHead() ([]byte, error) {
	b := buf.New()
	defer b.Release()
	if err := M.SocksaddrSerializer.WriteAddrPort(b, c.destination); err != nil {
		return nil, err
	}
	head := make([]byte, b.Len())
	copy(head, b.Bytes())
	return head, nil
}

func (c *conn) initWrite() error {
	iv := make([]byte, ivSize)
	if _, err := rand.Read(iv); err != nil {
		return err
	}
	stream, err := newCTR(c.cipher.key, iv)
	if err != nil {
		return err
	}
	prefix := c.buildPrefix(iv)
	if _, err = c.Conn.Write(prefix); err != nil {
		return err
	}
	c.writeStream = stream
	c.writeStarted = true

	head, err := c.buildHead()
	if err != nil {
		return err
	}
	enc := make([]byte, len(head))
	c.writeStream.XORKeyStream(enc, head)
	_, err = c.Conn.Write(enc)
	return err
}

func (c *conn) Write(p []byte) (int, error) {
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	if !c.writeStarted {
		if err := c.initWrite(); err != nil {
			return 0, err
		}
	}
	if len(p) == 0 {
		return 0, nil
	}
	enc := make([]byte, len(p))
	c.writeStream.XORKeyStream(enc, p)
	if _, err := c.Conn.Write(enc); err != nil {
		return 0, err
	}
	return len(p), nil
}

// initReadFromBuf finds MAGIC in the accumulated response, skips
// [prefix][MAGIC][tokLen][token][ivLen][IV], installs the read stream, and
// returns any leftover ciphertext that followed the IV. Returns (nil,false)
// when not enough bytes have arrived yet.
func (c *conn) initReadFromBuf() ([]byte, bool) {
	idx := indexOf(c.readBuf, c.cipher.magic)
	if idx < 0 {
		return nil, false
	}
	p := idx + len(c.cipher.magic)
	if p >= len(c.readBuf) {
		return nil, false
	}
	tokLen := int(c.readBuf[p])
	p++
	p += tokLen // skip token
	if p >= len(c.readBuf) {
		return nil, false
	}
	ivLen := int(c.readBuf[p])
	p++
	if ivLen != ivSize {
		return nil, false
	}
	if p+ivLen > len(c.readBuf) {
		return nil, false
	}
	iv := c.readBuf[p : p+ivLen]
	p += ivLen
	stream, err := newCTR(c.cipher.key, iv)
	if err != nil {
		return nil, false
	}
	c.readStream = stream
	c.readStarted = true
	leftover := append([]byte(nil), c.readBuf[p:]...)
	c.readBuf = nil
	return leftover, true
}

func (c *conn) Read(p []byte) (int, error) {
	if len(p) == 0 {
		return 0, nil
	}
	c.readMu.Lock()
	defer c.readMu.Unlock()

	// Deliver any buffered plaintext first.
	if len(c.pending) > 0 {
		m := copy(p, c.pending)
		c.pending = c.pending[m:]
		return m, nil
	}

	if !c.readStarted {
		// Keep reading until the MAGIC-prefixed response header is complete.
		for {
			tmp := make([]byte, 65536)
			n, err := c.Conn.Read(tmp)
			if n > 0 {
				c.readBuf = append(c.readBuf, tmp[:n]...)
				if leftover, ok := c.initReadFromBuf(); ok {
					if len(leftover) > 0 {
						dec := make([]byte, len(leftover))
						c.readStream.XORKeyStream(dec, leftover)
						m := copy(p, dec)
						if m < len(dec) {
							c.pending = dec[m:]
						}
						return m, nil
					}
					break // header consumed, no trailing data yet
				}
			}
			if len(c.readBuf) > 65536 {
				return 0, fmt.Errorf("xhttp: invalid response prelude")
			}
			if err != nil {
				return 0, err
			}
		}
	}

	n, err := c.Conn.Read(p)
	if n > 0 {
		c.readStream.XORKeyStream(p[:n], p[:n])
	}
	return n, err
}

// ReaderReplaceable / WriterReplaceable are permanently false: the AES-CTR
// state spans the whole connection life. Letting sing's high-speed pipe
// UnwrapReader/UnwrapWriter bypass the cipher breaks every real TLS/MTProto
// flight after the first packet (the FlClash xhttp disconnect bug).
func (c *conn) ReaderReplaceable() bool { return false }
func (c *conn) WriterReplaceable() bool { return false }

func (c *conn) NeedAdditionalReadDeadline() bool { return false }

func (c *conn) Upstream() any { return c.Conn }

// indexOf returns the first index of sub in b, or -1.
func indexOf(b, sub []byte) int {
	if len(sub) == 0 || len(b) < len(sub) {
		return -1
	}
	for i := 0; i+len(sub) <= len(b); i++ {
		if b[i] == sub[0] {
			match := true
			for j := 1; j < len(sub); j++ {
				if b[i+j] != sub[j] {
					match = false
					break
				}
			}
			if match {
				return i
			}
		}
	}
	return -1
}

var _ = magicOffset // kept for documentation
var _ = strconv.Itoa
