package bitboo

import (
	"context"
	"crypto/tls"
	"encoding/binary"
	"io"
	"net"
	"sync"
	"time"

	E "github.com/sagernet/sing/common/exceptions"
	N "github.com/sagernet/sing/common/network"
)

const (
	frameMagic    = 0x62
	frameTypeData = 0x00
	frameTypeCtrl = 0x01

	ctrlOpen  = 1
	ctrlAck   = 2
	ctrlClose = 4

	maxFramePayload = 16384
)

type bitmuxTransport struct {
	opts *transportOptions
}

func (t *bitmuxTransport) Close() error { return nil }

func (t *bitmuxTransport) DialContext(ctx context.Context) (net.Conn, error) {
	opts := t.opts
	raw, err := opts.dialer.DialContext(ctx, N.NetworkTCP, opts.serverAddr)
	if err != nil {
		return nil, err
	}
	tlsConn := tls.Client(raw, opts.tlsConfig(nil))
	if err = tlsConn.HandshakeContext(ctx); err != nil {
		raw.Close()
		return nil, E.Cause(err, "bitboo-R: tls handshake")
	}
	if _, err = tlsConn.Write(opts.header); err != nil {
		tlsConn.Close()
		return nil, E.Cause(err, "bitboo-R: write identity header")
	}
	var ack [12]byte
	if _, err = io.ReadFull(tlsConn, ack[:]); err != nil {
		tlsConn.Close()
		return nil, E.Cause(err, "bitboo-R: read handshake ack")
	}
	if ack[0] != frameMagic {
		tlsConn.Close()
		return nil, E.New("bitboo-R: identity header rejected")
	}
	c := &bitmuxConn{conn: tlsConn, sid: 1, firstPayload: true}
	if err = c.writeFrame(frameTypeCtrl, ctrlOpen, nil, c.sid); err != nil {
		tlsConn.Close()
		return nil, err
	}
	return c, nil
}

type bitmuxConn struct {
	conn net.Conn
	sid  uint32

	writeMu sync.Mutex
	readMu  sync.Mutex
	rawBuf  []byte
	pending []byte

	firstPayload bool
	closed       bool

	readDeadline  time.Time
	writeDeadline time.Time
}

func (c *bitmuxConn) writeFrame(frameType byte, subtype uint16, payload []byte, sid uint32) error {
	header := make([]byte, 12)
	header[0] = frameMagic
	header[1] = frameType
	binary.BigEndian.PutUint16(header[2:4], subtype)
	binary.BigEndian.PutUint32(header[4:8], sid)
	binary.BigEndian.PutUint32(header[8:12], uint32(len(payload)))
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	if _, err := c.conn.Write(header); err != nil {
		return err
	}
	if len(payload) > 0 {
		if _, err := c.conn.Write(payload); err != nil {
			return err
		}
	}
	return nil
}

func (c *bitmuxConn) Write(p []byte) (int, error) {
	written := 0
	for written < len(p) {
		chunk := p[written:]
		if len(chunk) > maxFramePayload {
			chunk = chunk[:maxFramePayload]
		}
		if err := c.writeFrame(frameTypeData, 0, chunk, c.sid); err != nil {
			return written, err
		}
		written += len(chunk)
	}
	return written, nil
}

func (c *bitmuxConn) Read(p []byte) (int, error) {
	c.readMu.Lock()
	defer c.readMu.Unlock()
	for {
		if len(c.pending) > 0 {
			n := copy(p, c.pending)
			c.pending = c.pending[n:]
			return n, nil
		}
		if c.closed {
			return 0, io.EOF
		}
		if err := c.fill(); err != nil {
			return 0, err
		}
	}
}

func (c *bitmuxConn) fill() error {
	if len(c.rawBuf) < 12 {
		buf := make([]byte, 4096)
		n, err := c.conn.Read(buf)
		if n > 0 {
			c.rawBuf = append(c.rawBuf, buf[:n]...)
		}
		if err != nil {
			if err == io.EOF {
				c.closed = true
			}
			return err
		}
	}
	if len(c.rawBuf) < 12 {
		return nil
	}
	frameType := c.rawBuf[1]
	subtype := binary.BigEndian.Uint16(c.rawBuf[2:4])
	sid := binary.BigEndian.Uint32(c.rawBuf[4:8])
	length := int(binary.BigEndian.Uint32(c.rawBuf[8:12]))
	if length < 0 || length > 1<<24 {
		return E.New("bitboo-R: invalid frame length")
	}
	if len(c.rawBuf) < 12+length {
		buf := make([]byte, 4096)
		n, err := c.conn.Read(buf)
		if n > 0 {
			c.rawBuf = append(c.rawBuf, buf[:n]...)
		}
		if err != nil {
			return err
		}
		return nil
	}
	payload := c.rawBuf[12 : 12+length]
	c.rawBuf = c.rawBuf[12+length:]
	switch frameType {
	case frameTypeData:
		if sid != c.sid {
			return nil
		}
		if c.firstPayload {
			// strip VLESS response header: version + addon length (+addons)
			if len(payload) < 2 {
				c.closed = true
				return io.EOF
			}
			addonLen := int(payload[1])
			if len(payload) < 2+addonLen {
				c.closed = true
				return io.EOF
			}
			payload = payload[2+addonLen:]
			c.firstPayload = false
		}
		if len(payload) > 0 {
			c.pending = append(c.pending, payload...)
		}
	case frameTypeCtrl:
		if subtype == ctrlClose && sid == c.sid {
			c.closed = true
			return io.EOF
		}
	}
	return nil
}

func (c *bitmuxConn) Close() error {
	if !c.closed {
		c.closed = true
		_ = c.writeFrame(frameTypeCtrl, ctrlClose, nil, c.sid)
	}
	return c.conn.Close()
}

func (c *bitmuxConn) LocalAddr() net.Addr  { return c.conn.LocalAddr() }
func (c *bitmuxConn) RemoteAddr() net.Addr { return c.conn.RemoteAddr() }

func (c *bitmuxConn) SetDeadline(t time.Time) error {
	c.readDeadline, c.writeDeadline = t, t
	return c.conn.SetDeadline(t)
}
func (c *bitmuxConn) SetReadDeadline(t time.Time) error {
	c.readDeadline = t
	return c.conn.SetReadDeadline(t)
}
func (c *bitmuxConn) SetWriteDeadline(t time.Time) error {
	c.writeDeadline = t
	return c.conn.SetWriteDeadline(t)
}
