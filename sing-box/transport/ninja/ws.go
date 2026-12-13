package ninja

// Retains the attachment's duplicate Host request for wire compatibility.
// Upgrade responses, frame sizes and control frames are validated.
import (
	"bufio"
	"crypto/rand"
	"crypto/sha1"
	"encoding/base64"
	"encoding/binary"
	"fmt"
	"io"
	"net"
	"net/textproto"
	"strings"
	"sync"
)

type wsConn struct {
	net.Conn
	br       *bufio.Reader
	buf      []byte
	rmu, wmu sync.Mutex
}

func NewWSConn(conn net.Conn, host, path string) (net.Conn, error) {
	return NewWSConnWithHeaders(conn, host, path, nil)
}
func NewWSConnWithHeaders(conn net.Conn, host, path string, customHeaders map[string]string) (net.Conn, error) {
	if path == "" {
		path = "/"
	}
	if strings.ContainsAny(host, "\r\n") || strings.ContainsAny(path, "\r\n ") {
		return nil, fmt.Errorf("ninja ws: invalid host/path")
	}
	key := make([]byte, 16)
	if _, err := rand.Read(key); err != nil {
		return nil, err
	}
	keyString := base64.StdEncoding.EncodeToString(key)
	req := "GET " + path + " HTTP/1.1\r\nHost: " + host + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: " + keyString + "\r\nHost: " + host + "\r\n\r\n"
	extra := ""
	for k, v := range customHeaders {
		if k == "" || strings.ContainsAny(k, "\r\n: \t") || strings.ContainsAny(v, "\r\n") {
			return nil, fmt.Errorf("ninja ws: invalid custom header")
		}
		switch strings.ToLower(k) {
		case "host", "connection", "upgrade", "sec-websocket-key", "sec-websocket-version", "sec-websocket-extensions", "sec-websocket-protocol":
			continue
		}
		extra += k + ": " + v + "\r\n"
	}
	req = strings.TrimSuffix(req, "\r\n") + extra + "\r\n"
	if _, err := writeFull(conn, []byte(req)); err != nil {
		return nil, err
	}
	br := bufio.NewReader(conn)
	status, err := br.ReadString('\n')
	if err != nil {
		return nil, err
	}
	fields := strings.Fields(status)
	if len(fields) < 2 || fields[1] != "101" {
		return nil, fmt.Errorf("ninja ws: upgrade rejected")
	}
	headers := make(textproto.MIMEHeader)
	size := len(status)
	for {
		line, err := br.ReadString('\n')
		if err != nil {
			return nil, err
		}
		size += len(line)
		if size > 8192 {
			return nil, fmt.Errorf("ninja ws: oversized upgrade response")
		}
		if line == "\r\n" {
			break
		}
		k, v, ok := strings.Cut(line, ":")
		if !ok {
			return nil, fmt.Errorf("ninja ws: invalid response header")
		}
		headers.Add(k, strings.TrimSpace(v))
	}
	digest := sha1.Sum([]byte(keyString + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"))
	if headers.Get("Sec-WebSocket-Accept") != base64.StdEncoding.EncodeToString(digest[:]) || !strings.EqualFold(headers.Get("Upgrade"), "websocket") || !strings.Contains(strings.ToLower(headers.Get("Connection")), "upgrade") {
		return nil, fmt.Errorf("ninja ws: invalid upgrade response")
	}
	return &wsConn{Conn: conn, br: br}, nil
}
func (c *wsConn) Read(p []byte) (int, error) {
	if len(p) == 0 {
		return 0, nil
	}
	c.rmu.Lock()
	defer c.rmu.Unlock()
	for len(c.buf) == 0 {
		b, err := c.readFrame()
		if err != nil {
			return 0, err
		}
		c.buf = b
	}
	n := copy(p, c.buf)
	c.buf = c.buf[n:]
	return n, nil
}
func (c *wsConn) readFrame() ([]byte, error) {
	var h [2]byte
	if _, err := io.ReadFull(c.br, h[:]); err != nil {
		return nil, err
	}
	op := h[0] & 15
	if h[0]&0x70 != 0 || h[1]&0x80 != 0 {
		return nil, fmt.Errorf("ninja ws: invalid frame flags")
	}
	ln := uint64(h[1] & 127)
	if ln == 126 {
		var x [2]byte
		if _, err := io.ReadFull(c.br, x[:]); err != nil {
			return nil, err
		}
		ln = uint64(binary.BigEndian.Uint16(x[:]))
	} else if ln == 127 {
		var x [8]byte
		if _, err := io.ReadFull(c.br, x[:]); err != nil {
			return nil, err
		}
		ln = binary.BigEndian.Uint64(x[:])
	}
	if ln > 4<<20 || (op >= 8 && (ln > 125 || h[0]&128 == 0)) {
		return nil, fmt.Errorf("ninja ws: oversized or invalid frame")
	}
	b := make([]byte, int(ln))
	if _, err := io.ReadFull(c.br, b); err != nil {
		return nil, err
	}
	switch op {
	case 0, 2:
		return b, nil
	case 8:
		return nil, io.EOF
	case 9:
		_, err := c.writeFrame(10, b)
		return nil, err
	case 10:
		return nil, nil
	default:
		return nil, fmt.Errorf("ninja ws: unsupported opcode")
	}
}
func (c *wsConn) Write(p []byte) (int, error) { return c.writeFrame(2, p) }
func (c *wsConn) writeFrame(op byte, p []byte) (int, error) {
	c.wmu.Lock()
	defer c.wmu.Unlock()
	hdr := []byte{0x80 | op}
	n := len(p)
	switch {
	case n < 126:
		hdr = append(hdr, 0x80|byte(n))
	case n < 65536:
		hdr = append(hdr, 0xfe, byte(n>>8), byte(n))
	default:
		hdr = append(hdr, 0xff)
		var x [8]byte
		binary.BigEndian.PutUint64(x[:], uint64(n))
		hdr = append(hdr, x[:]...)
	}
	var mask [4]byte
	if _, err := rand.Read(mask[:]); err != nil {
		return 0, err
	}
	hdr = append(hdr, mask[:]...)
	body := make([]byte, n)
	for i := range p {
		body[i] = p[i] ^ mask[i&3]
	}
	if _, err := writeFull(c.Conn, append(hdr, body...)); err != nil {
		return 0, err
	}
	return n, nil
}
