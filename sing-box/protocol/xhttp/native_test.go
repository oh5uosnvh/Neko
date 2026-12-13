package xhttp

import (
	"bytes"
	"context"
	"crypto/md5"
	"encoding/hex"
	"net"
	"strings"
	"testing"

	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
)

func TestEmptySessUsesPre26RandomPrefix(t *testing.T) {
	options := XhttpOutboundOptions{ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: 443}, Password: "fixture-key", Auth: "01020304"}
	ob, err := NewOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "fixture", options)
	if err != nil {
		t.Fatal(err)
	}
	defer ob.(*Outbound).Close()
	c := ob.(*Outbound)
	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	first := c.cipher.ClientConn(a, M.ParseSocksaddr("1.2.3.4:80"), c.sess, c.token).(*conn)
	second := c.cipher.ClientConn(a, M.ParseSocksaddr("1.2.3.4:80"), c.sess, c.token).(*conn)
	if len(first.sess) != 68 || bytes.Equal(first.sess, make([]byte, 68)) || bytes.Equal(first.sess, second.sess) {
		t.Fatal("empty sess did not receive independent random prefixes")
	}
	magic := md5.Sum([]byte("fixture-key" + magicSuffix))
	prefix := first.buildPrefix(make([]byte, 16))
	if !bytes.Equal(prefix[128:144], magic[:]) || prefix[144] != 4 || !bytes.Equal(prefix[145:149], c.token) {
		t.Fatal("pre26 prefix offsets changed")
	}
	options.Sess = strings.Repeat("42", 68)
	supplied, err := NewOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "fixture", options)
	if err != nil {
		t.Fatal(err)
	}
	defer supplied.(*Outbound).Close()
	if hex.EncodeToString(supplied.(*Outbound).sess) != options.Sess {
		t.Fatal("provided sess mutated")
	}
	for _, bad := range []string{"invalid", "aa", strings.Repeat("aa", 69)} {
		options.Sess = bad
		if _, err := NewOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "fixture", options); err == nil {
			t.Fatal("invalid nonempty sess accepted")
		}
	}
}
