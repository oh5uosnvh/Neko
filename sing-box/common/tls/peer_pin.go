package tls

import (
	"bytes"
	"crypto/sha256"
	"crypto/x509"
	"encoding/hex"
	"errors"
	"time"
)

// A leaf pin authenticates the exact certificate. An intermediate/root pin must
// still authenticate the leaf, DNS name and validity period through that signer.
func peerPin(pin, serverName string, now func() time.Time) (func([]*x509.Certificate) error, error) {
	b, err := hex.DecodeString(pin)
	if err != nil || len(b) != sha256.Size {
		return nil, errors.New("invalid SHA-256 certificate fingerprint")
	}
	return func(certs []*x509.Certificate) error {
		for i, c := range certs {
			sum := sha256.Sum256(c.Raw)
			if !bytes.Equal(b, sum[:]) {
				continue
			}
			if i == 0 {
				return nil
			}
			opts := x509.VerifyOptions{Roots: x509.NewCertPool(), Intermediates: x509.NewCertPool(), DNSName: serverName}
			if now != nil {
				opts.CurrentTime = now()
			}
			opts.Roots.AddCert(c)
			for _, ic := range certs[1:i] {
				opts.Intermediates.AddCert(ic)
			}
			_, err := certs[0].Verify(opts)
			return err
		}
		return errors.New("peer certificate fingerprint mismatch")
	}, nil
}
