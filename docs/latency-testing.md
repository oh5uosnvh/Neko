# Latency testing

The Connection Test URL dialog offers two mutually exclusive presets.

| Switch label | Effective URL |
| --- | --- |
| `http://cp.cloudflare.com` | `http://cp.cloudflare.com/generate_204` |
| `http://www.gstatic.com` | `http://www.gstatic.com/generate_204` |

Both switches off uses the custom HTTP or HTTPS URL as entered. Saving with both switches off and an empty field selects Cloudflare. An empty stored value or the old Cloudflare root default also selects Cloudflare. Other legacy URLs keep their original scheme, host, path and query.

The URLs use `/generate_204` to request a small response suitable for measuring latency. Batch URL tests send HEAD through each profile, falling back to GET only on HTTP 405 or 501. If the successful reply leaves a reusable connection, the batch prefers a second sample over that connection, without redialing or reading a GET body. The optional sample uses at most 500 ms or half of the remaining node budget, whichever is smaller. If it fails or reuse is unavailable, the first successful sample is retained. The control bar is unchanged and uses its second GET for the displayed sample. Both time from writing request headers to receiving the final response headers; a first response can still include work done by the proxy after the request is written. Redirects are not followed; only HTTP 2xx and 3xx responses count as successful.

Set the test timeout alongside the address and concurrency in the Connection test URL dialog. It defaults to 3500 milliseconds and accepts 1–60,000. A URL probe uses one deadline for all requests, including outbound DNS, dialing, TLS and response headers. When an ephemeral core is needed, its local configuration, startup and external plugin wait run under a separate startup limit before the HTTP probe budget begins. A protocol or resolver may return an error sooner. The VPN controls use the same timeout and test address. TCP probes use the configured budget for DNS and TCP connect together, and display the connect time. On Android versions below 10, the platform's blocking system resolver can delay cleanup beyond the configured budget. The worker retains its slot until that lookup returns and skips connecting if the deadline has elapsed.

The control bar uses the same probe for an automatic check after connection and a manual tap. Its timeout is an upper limit, not a minimum delay. A refused connection, peer reset, closed connection, DNS error, or unavailable endpoint is shown immediately rather than reported as a timeout. A timeout waiting for Android's non-VPN network is distinguished from a timeout during the probe. Only an actual local network transition invalidates a sample: the old HTTP call is cancelled and joined, and the replacement uses the original remaining budget. Ordinary failures on a stable network are not retried. The service log records the outcome, budget, wait/probe times, and attempt count, without the test URL or node details.

The concurrency setting limits active profiles to 1–64, with 5 as the default. Batch cancellation stops taking profiles and signals active requests. A replacement batch waits for the cancelled workers to release their resources.
