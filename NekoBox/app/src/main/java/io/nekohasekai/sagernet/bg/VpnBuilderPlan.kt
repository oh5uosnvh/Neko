package io.nekohasekai.sagernet.bg

import com.google.common.collect.ImmutableList
import com.google.common.collect.ImmutableSet
import java.net.InetAddress

/** Static arguments for VPN Builder calls, not a snapshot of framework state. */
internal data class VpnBuilderPlan(
    val mtu: Int,
    val addresses: ImmutableList<AndroidTunOptions.Prefix>,
    val dnsServers: ImmutableList<InetAddress>,
    val routes: ImmutableList<Route>,
    val appRouting: AppRouting?,
    // Null means the corresponding Builder setter is not called (including on pre-Q).
    val httpProxy: HttpProxy?,
    val metered: Boolean?,
) {
    // Keep the String overload of Builder.addRoute and let Android parse the literal.
    data class Route(val address: String, val length: Int)

    // Builder validates the package names when applying the plan. Iteration keeps the original
    // order for calls/logging; equality only depends on membership.
    data class AppRouting(val bypass: Boolean, val packages: ImmutableSet<String>)

    data class HttpProxy(val host: String, val port: Int, val exclusions: ImmutableList<String>)
}
