package ninja

import (
	"context"
	"io"
	"net"
	"strconv"
	"testing"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	wire "github.com/sagernet/sing-box/transport/ninja"
	M "github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/service"
)

func fixtureOptions() Options {
	return Options{ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: 443}, Method: "aes-128-gcm", Password: "fixture-user", NodePassword: "fixture-node"}
}
func TestOutboundTCPRoundTrip(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	_, p, _ := net.SplitHostPort(ln.Addr().String())
	port, _ := strconv.Atoi(p)
	opts := fixtureOptions()
	opts.ServerPort = uint16(port)
	opts.Network = "tcp"
	opts.WSOptions = &WSOptions{Path: "/must-not-be-used"}
	ob, err := NewOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "fixture", opts)
	if err != nil {
		t.Fatal(err)
	}
	done := make(chan error, 1)
	go func() {
		c, err := ln.Accept()
		if err != nil {
			done <- err
			return
		}
		defer c.Close()
		c.SetDeadline(time.Now().Add(3 * time.Second))
		srv, _ := wire.NewServer(&wire.Config{Method: wire.Method(opts.Method), Password: opts.Password, NodePassword: opts.NodePassword})
		c, host, port, err := srv.Handshake(c)
		if err == nil && (host != "fixture.invalid" || port != 80) {
			err = io.ErrUnexpectedEOF
		}
		if err == nil {
			var p [4]byte
			_, err = io.ReadFull(c, p[:])
			if err == nil && string(p[:]) != "ping" {
				err = io.ErrUnexpectedEOF
			}
			if err == nil {
				_, err = c.Write([]byte("pong"))
			}
		}
		done <- err
	}()
	c, err := ob.DialContext(context.Background(), "tcp", M.ParseSocksaddr("fixture.invalid:80"))
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	c.SetDeadline(time.Now().Add(3 * time.Second))
	if _, err = c.Write([]byte("ping")); err != nil {
		t.Fatal(err)
	}
	var response [4]byte
	if _, err = io.ReadFull(c, response[:]); err != nil || string(response[:]) != "pong" {
		t.Fatalf("response mismatch: %v", err)
	}
	if err = <-done; err != nil {
		t.Fatal(err)
	}
	if _, err = ob.ListenPacket(context.Background(), M.ParseSocksaddr("fixture.invalid:53")); err == nil {
		t.Fatal("UDP accepted")
	}
}
func TestOptionsValidationAndDetour(t *testing.T) {
	for _, edit := range []func(*Options){func(o *Options) { o.Network = "udp" }, func(o *Options) { o.Pass = true }, func(o *Options) { o.Method = "none" }, func(o *Options) { o.NodePassword = "" }, func(o *Options) { o.Network = "ws"; o.WSOptions = &WSOptions{Path: "/\r\n"} }} {
		o := fixtureOptions()
		edit(&o)
		if _, err := NewOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "fixture", o); err == nil {
			t.Fatal("invalid option accepted")
		}
	}
	o := fixtureOptions()
	o.Detour = "parent"
	ctx := service.ContextWith[adapter.OutboundManager](context.Background(), outbound.NewManager(log.NewNOPFactory().Logger(), outbound.NewRegistry(), nil, ""))
	ob, err := NewOutbound(ctx, nil, log.NewNOPFactory().Logger(), "fixture", o)
	if err != nil {
		t.Fatal(err)
	}
	if len(ob.Dependencies()) != 1 || ob.Dependencies()[0] != "parent" {
		t.Fatal("lost detour dependency")
	}
}
