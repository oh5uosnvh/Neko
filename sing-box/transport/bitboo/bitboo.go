package bitboo

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"io"
	"strings"
	"time"

	"github.com/metacubex/blake3"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/option"
	E "github.com/sagernet/sing/common/exceptions"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

// Mode identifies a BitBoo modified VLESS flavour.
type Mode string

const (
	ModeD Mode = "d" // VLESS + XHTTP(stream-one) + psk auth signature
	ModeR Mode = "r" // VLESS + bitmux (mTLS + framed multiplex)
)

type cachedNode struct {
	PSK    string
	Header string
}

// ParseSuffix detects the "#bitboo-D" / "#bitboo-R" credential marker.
func ParseSuffix(uuid string) (Mode, string) {
	lower := strings.ToLower(uuid)
	switch {
	case strings.HasSuffix(lower, "#bitboo-d"):
		return ModeD, uuid[:len(uuid)-len("#bitboo-d")]
	case strings.HasSuffix(lower, "#bitboo-r"):
		return ModeR, uuid[:len(uuid)-len("#bitboo-r")]
	}
	return "", uuid
}

func deriveKey(context string, material []byte) []byte {
	out := make([]byte, 32)
	blake3.DeriveKey(out, context, material)
	return out
}

func gcmSeal(key, plaintext []byte) ([]byte, error) {
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	aead, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	return aead.Seal(nil, make([]byte, aead.NonceSize()), plaintext, nil), nil
}

func gcmOpen(key, sealed []byte) ([]byte, error) {
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	aead, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	return aead.Open(nil, make([]byte, aead.NonceSize()), sealed, nil)
}

// SignD computes the x-bt-sig header value for BitBoo XHTTP:
//
//	key = BLAKE3_derive_key("bpsk-v2 auth subkey", psk||salt)
//	pt  = 0x02 || be64(unix_seconds) || 0x0000
//	sig = base64_std(salt32 || AES-256-GCM(key, nonce=0).Seal(pt))
func SignD(psk []byte) (string, error) {
	salt := make([]byte, 32)
	if _, err := io.ReadFull(rand.Reader, salt); err != nil {
		return "", err
	}
	key := deriveKey("bpsk-v2 auth subkey", append(append([]byte{}, psk...), salt...))
	pt := make([]byte, 11)
	pt[0] = 0x02
	binary.BigEndian.PutUint64(pt[1:9], uint64(time.Now().Unix()))
	sealed, err := gcmSeal(key, pt)
	if err != nil {
		return "", err
	}
	return base64.StdEncoding.EncodeToString(append(salt, sealed...)), nil
}

func decodeHeaderOverride(value string) ([]byte, error) {
	value = strings.TrimSpace(value)
	if value == "" {
		return nil, nil
	}
	if decoded, err := hex.DecodeString(value); err == nil && len(decoded) >= 243 {
		return decoded, nil
	}
	decoded, err := base64.StdEncoding.DecodeString(value)
	if err != nil {
		return nil, E.New("invalid x-bitboo-header (expect hex or base64): ", err)
	}
	return decoded, nil
}

func headerFor(uuid, psk, override string) ([]byte, error) {
	if header, err := decodeHeaderOverride(override); err != nil {
		return nil, err
	} else if header != nil {
		return header, nil
	}
	node, loaded := headerCache[strings.ToLower(uuid)]
	if !loaded {
		return nil, E.New("no cached bitmux identity header for this node, set header=x-bitboo-header")
	}
	key := deriveKey("neko bitboo header cache v1", []byte(node.PSK+strings.ToLower(uuid)))
	sealed, err := base64.StdEncoding.DecodeString(node.Header)
	if err != nil {
		return nil, err
	}
	return gcmOpen(key, sealed)
}

func clientCertificate(psk string) (tls.Certificate, error) {
	sealedB64, loaded := clientCertCache[psk]
	if !loaded {
		return tls.Certificate{}, E.New("no cached bitmux client certificate for psk ", psk)
	}
	key := deriveKey("neko bitboo r cert v1", []byte(psk))
	sealed, err := base64.StdEncoding.DecodeString(sealedB64)
	if err != nil {
		return tls.Certificate{}, err
	}
	pemData, err := gcmOpen(key, sealed)
	if err != nil {
		return tls.Certificate{}, err
	}
	certPEM, keyPEM := splitPEM(pemData)
	if certPEM == nil {
		return tls.Certificate{}, E.New("invalid cached certificate bundle")
	}
	return tls.X509KeyPair(certPEM, keyPEM)
}

func splitPEM(bundle []byte) (certPEM, keyPEM []byte) {
	text := string(bundle)
	certEnd := strings.Index(text, "-----END CERTIFICATE-----")
	keyStart := strings.Index(text, "-----BEGIN PRIVATE KEY-----")
	if certEnd < 0 || keyStart < 0 {
		return nil, nil
	}
	certEnd += len("-----END CERTIFICATE-----")
	return []byte(text[:certEnd] + "\n"), []byte(text[keyStart:])
}

type transportOptions struct {
	mode       Mode
	uuid       string
	dialer     N.Dialer
	serverAddr M.Socksaddr
	host       string
	path       string
	psk        []byte
	header     []byte
	cert       *tls.Certificate
}

func NewClientTransport(_ context.Context, dialer N.Dialer, serverAddr M.Socksaddr, transport *option.V2RayTransportOptions, uuid string, mode Mode) (adapter.V2RayClientTransport, error) {
	opts := &transportOptions{
		mode:       mode,
		uuid:       uuid,
		dialer:     dialer,
		serverAddr: serverAddr,
	}
	var headerOverride string
	if transport != nil {
		opts.host = transport.XHTTPOptions.Host
		opts.path = transport.XHTTPOptions.Path
		for key, value := range transport.XHTTPOptions.Headers {
			switch strings.ToLower(key) {
			case "x-bitboo-psk":
				opts.psk = []byte(value)
			case "x-bitboo-route":
			case "x-bitboo-header":
				headerOverride = value
			}
		}
	}
	if len(opts.psk) == 0 {
		if node, loaded := headerCache[strings.ToLower(uuid)]; loaded {
			opts.psk = []byte(node.PSK)
		}
	}
	if opts.host == "" {
		opts.host = serverAddr.AddrString()
	}
	switch mode {
	case ModeD:
		if len(opts.psk) == 0 {
			return nil, E.New("bitboo-D requires x-bitboo-psk header (psk param)")
		}
		if opts.path == "" {
			opts.path = "/"
		}
		return &xhttpTransport{opts: opts}, nil
	case ModeR:
		header, err := headerFor(uuid, string(opts.psk), headerOverride)
		if err != nil {
			return nil, err
		}
		opts.header = header
		if len(opts.psk) == 0 {
			return nil, E.New("bitboo-R requires psk (x-bitboo-psk header or cached node)")
		}
		cert, err := clientCertificate(string(opts.psk))
		if err != nil {
			return nil, err
		}
		opts.cert = &cert
		return &bitmuxTransport{opts: opts}, nil
	default:
		return nil, E.New("unknown bitboo mode: ", string(mode))
	}
}

func (o *transportOptions) tlsConfig(nextProtos []string) *tls.Config {
	config := &tls.Config{
		ServerName:         o.host,
		InsecureSkipVerify: true,
		NextProtos:         nextProtos,
		MinVersion:         tls.VersionTLS12,
		// The BitBoo edge is slow to answer X25519MLKEM768 key shares; keep the
		// classic curves and reuse session tickets when a connection is rebuilt.
		CurvePreferences:   []tls.CurveID{tls.X25519, tls.CurveP256},
		ClientSessionCache: tls.NewLRUClientSessionCache(8),
	}
	if o.cert != nil {
		cert := *o.cert
		config.Certificates = []tls.Certificate{cert}
		// The server's CertificateRequest lists its own CA in acceptable_cas with
		// a DN encoding that crypto/tls fails to match against our leaf's issuer,
		// which makes Go send an empty certificate and the server close the
		// connection. Force our certificate to be sent.
		config.GetClientCertificate = func(*tls.CertificateRequestInfo) (*tls.Certificate, error) {
			return &cert, nil
		}
		config.RootCAs = x509.NewCertPool()
	}
	return config
}
