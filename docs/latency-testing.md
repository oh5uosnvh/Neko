# Latency testing

The Connection Test URL dialog offers two mutually exclusive presets.

| Switch label | Effective URL |
| --- | --- |
| `http://cp.cloudflare.com` | `http://cp.cloudflare.com/generate_204` |
| `http://www.gstatic.com` | `http://www.gstatic.com/generate_204` |

Both switches off uses the custom HTTP or HTTPS URL as entered. Saving with both switches off and an empty field selects Cloudflare. An empty stored value or the old Cloudflare root default also selects Cloudflare. Other legacy URLs keep their original scheme, host, path and query.

The URLs use `/generate_204` to request a small response suitable for measuring latency. The app keeps two GET requests: the first warms the transport, and the second measures from writing the HTTP request headers to receiving the complete final response headers. DNS, dialing and TLS setup before the request are subject to the timeout but are not part of the displayed RTT. Redirects are not followed; only final HTTP 2xx and 3xx responses count as successful.

Set the test timeout alongside the address and concurrency in the Connection test URL dialog. It defaults to 3500 milliseconds and accepts 1–60,000. A URL probe uses one deadline for both requests, including outbound DNS, dialing, TLS and response headers. For an ephemeral test instance the deadline starts after local configuration preparation, before native box creation, startup and any external plugin wait. A protocol or resolver may return an error sooner. The VPN controls use the same timeout and test address. TCP probes use the configured budget for DNS and TCP connect together, and display the connect time. On Android versions below 10, the platform's blocking system resolver can delay cleanup beyond the configured budget. The worker retains its slot until that lookup returns and skips connecting if the deadline has elapsed.

The control bar uses the same probe for an automatic check after connection and a manual tap. Its timeout is an upper limit, not a minimum delay. A refused connection, peer reset, closed connection, DNS error, or unavailable endpoint is shown immediately rather than reported as a timeout. A timeout waiting for Android's non-VPN network is distinguished from a timeout during the probe. Only an actual local network transition invalidates a sample: the old HTTP call is cancelled and joined, and the replacement uses the original remaining budget. Ordinary failures on a stable network are not retried. On timeout, reset, or a closed connection, the active AnyTLS outbound discards its idle sessions so the next probe can use a fresh connection without restarting the VPN. The service log records the outcome, budget, wait/probe times, and attempt count, without the test URL or node details.

The concurrency setting limits active profiles to 1–64, with 5 as the default. Batch cancellation stops taking profiles and signals active requests. A replacement batch waits for the cancelled workers to release their resources.
