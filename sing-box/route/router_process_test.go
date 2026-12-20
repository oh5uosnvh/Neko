package route

import (
	"testing"

	"github.com/sagernet/sing-box/option"
	"github.com/stretchr/testify/require"
)

func TestNeedsProcessSearchIsOnDemandWithoutProcessConditions(t *testing.T) {
	require.False(t, needsProcessSearch(option.RouteOptions{}, option.DNSOptions{}))
	require.True(t, needsProcessSearch(option.RouteOptions{FindProcess: true}, option.DNSOptions{}))
}

func TestNeedsProcessSearchKeepsExplicitRouteProcessRules(t *testing.T) {
	options := option.RouteOptions{Rules: []option.Rule{{
		Type: "default",
		DefaultOptions: option.DefaultRule{RawDefaultRule: option.RawDefaultRule{
			ProcessName: []string{"telegram"},
		}},
	}}}
	require.True(t, needsProcessSearch(options, option.DNSOptions{}))
}

func TestNeedsProcessSearchKeepsNestedAndDNSProcessRules(t *testing.T) {
	nested := option.Rule{Type: "logical", LogicalOptions: option.LogicalRule{RawLogicalRule: option.RawLogicalRule{
		Mode: "or",
		Rules: []option.Rule{{Type: "default", DefaultOptions: option.DefaultRule{RawDefaultRule: option.RawDefaultRule{
			PackageName: []string{"org.example.app"},
		}}}},
	}}}
	dns := option.DNSOptions{RawDNSOptions: option.RawDNSOptions{Rules: []option.DNSRule{{
		Type: "default", DefaultOptions: option.DefaultDNSRule{RawDefaultDNSRule: option.RawDefaultDNSRule{UserID: []int32{10042}}},
	}}}}
	require.True(t, needsProcessSearch(option.RouteOptions{Rules: []option.Rule{nested}}, option.DNSOptions{}))
	require.True(t, needsProcessSearch(option.RouteOptions{}, dns))
}
