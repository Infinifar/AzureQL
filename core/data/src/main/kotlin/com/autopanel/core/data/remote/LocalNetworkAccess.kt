package com.autopanel.core.data.remote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.SocketFactory

class LocalNetworkPermissionException : IOException("请允许 AzureQL 访问局域网后重试")

@Singleton
class LocalNetworkAccess internal constructor(
    private val enforced: Boolean,
    private val permissionGranted: () -> Boolean,
    private val isLocalName: (String) -> Boolean,
    private val isLocalAddress: (InetAddress) -> Boolean
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        enforced = Build.VERSION.SDK_INT >= 37 && context.applicationInfo.targetSdkVersion >= 37,
        permissionGranted = {
            Build.VERSION.SDK_INT >= 37 &&
                context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
        },
        isLocalName = { host -> host.trimEnd('.').endsWith(".local", ignoreCase = true) && context.directLan() != null },
        isLocalAddress = { address -> context.directLan(address)?.includes(address) == true }
    )

    private val notice = MutableStateFlow(false)
    val permissionNeeded = notice.asStateFlow()

    fun hasPermission(): Boolean = !enforced || permissionGranted()

    fun checkOrNotify(): Boolean {
        if (hasPermission()) return true
        notice.value = true
        return false
    }

    fun dismissNotice() {
        notice.value = false
    }

    fun configure(builder: OkHttpClient.Builder, dns: Dns = Dns.SYSTEM): OkHttpClient.Builder {
        if (!enforced) return builder
        return builder
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (!hasPermission() && isLocalName(hostname)) throw LocalNetworkPermissionException()
                    return dns.lookup(hostname)
                }
            })
            .socketFactory(LocalNetworkSocketFactory { address ->
                if (!hasPermission() && isLocalAddress(address)) throw LocalNetworkPermissionException()
            })
            .addInterceptor { chain ->
                try {
                    chain.proceed(chain.request())
                } catch (error: IOException) {
                    val permissionFailure = error.findPermissionFailure() ?: throw error
                    checkOrNotify()
                    throw permissionFailure
                }
            }
    }
}

// OkHttp can report alternate route failures as suppressed exceptions.
private fun IOException.findPermissionFailure(): LocalNetworkPermissionException? {
    val remaining = ArrayDeque<Throwable>()
    val visited = mutableSetOf<Throwable>()
    remaining.add(this)
    while (remaining.isNotEmpty()) {
        val error = remaining.removeFirst()
        if (error is LocalNetworkPermissionException) return error
        if (!visited.add(error)) continue
        error.cause?.let(remaining::add)
        remaining.addAll(error.suppressed)
    }
    return null
}

/** Checks the IP selected by OkHttp, including with DNS aliases, redirects, and HTTP proxies. */
private class LocalNetworkSocketFactory(private val checkAddress: (InetAddress) -> Unit) : SocketFactory() {
    override fun createSocket(): Socket = object : Socket() {
        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            (endpoint as? InetSocketAddress)?.address?.let(checkAddress)
            super.connect(endpoint, timeout)
        }
    }

    override fun createSocket(host: String, port: Int): Socket = connect(InetSocketAddress(host, port))

    override fun createSocket(host: InetAddress, port: Int): Socket = connect(InetSocketAddress(host, port))

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        connect(InetSocketAddress(host, port), InetSocketAddress(localHost, localPort))

    override fun createSocket(host: InetAddress, port: Int, localHost: InetAddress, localPort: Int): Socket =
        connect(InetSocketAddress(host, port), InetSocketAddress(localHost, localPort))

    private fun connect(remote: InetSocketAddress, local: InetSocketAddress? = null): Socket {
        val socket = createSocket()
        try {
            if (local != null) socket.bind(local)
            socket.connect(remote)
            return socket
        } catch (error: Exception) {
            runCatching { socket.close() }
            throw error
        }
    }
}

private fun Context.directLan(address: InetAddress? = null): LinkProperties? {
    if (checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) != PackageManager.PERMISSION_GRANTED) return null
    val manager = getSystemService(ConnectivityManager::class.java) ?: return null
    // Android exempts networks with a configured HTTP proxy. The socket might be to the
    // proxy rather than the requested host, including for public HTTPS endpoints.
    if (manager.defaultProxy != null) return null
    val active = manager.activeNetwork ?: return null
    val capabilities = manager.getNetworkCapabilities(active) ?: return null
    if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
        return if (capabilities.isLanTransport()) manager.getLinkProperties(active) else null
    }
    if (!capabilities.isLanTransport() ||
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) || Build.VERSION.SDK_INT < 37
    ) return null
    val vpnLink = manager.getLinkProperties(active) ?: return null
    if (address == null) {
        // With no VPN DNS servers, Android can resolve names on the physical default network.
        if (vpnLink.dnsServers.isNotEmpty()) return null
    } else {
        val vpnRoute = vpnLink.routes.filter { it.matches(address) }.maxByOrNull { it.destination.prefixLength }
        // Split-tunnel traffic can fall through when the VPN has no matching route or
        // explicitly excludes the destination.
        if (vpnRoute != null && vpnRoute.type != RouteInfo.RTN_THROW) return null
    }
    @Suppress("DEPRECATION")
    val otherNetworks = manager.allNetworks
    return otherNetworks.asSequence()
        .filter { network -> manager.getNetworkCapabilities(network)?.let {
            !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && it.isLanTransport()
        } == true }
        .mapNotNull(manager::getLinkProperties)
        .firstOrNull { it.httpProxy == null && (address == null || it.includes(address)) }
}

private fun NetworkCapabilities.isLanTransport(): Boolean =
    hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)

private fun LinkProperties.includes(address: InetAddress): Boolean {
    if (address.isLoopbackAddress || address.isAnyLocalAddress) return false
    if (address.isLinkLocalAddress) return true
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    val addresses = linkAddresses
    return addresses.any { link ->
        link.prefixLength > 0 && IpPrefix(link.address, link.prefixLength).contains(address)
    } || routes.any { route ->
        !route.isDefaultRoute && route.type == RouteInfo.RTN_UNICAST &&
            route.matches(address) && addresses.any { route.matches(it.address) }
    }
}
