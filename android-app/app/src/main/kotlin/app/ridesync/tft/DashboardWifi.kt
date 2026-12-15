package app.ridesync.tft

import android.content.Context
import android.net.*
import android.net.wifi.WifiInfo
import android.net.wifi.WifiNetworkSpecifier
import android.os.PatternMatcher
import app.ridesync.diagnostics.FlightRecorder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.ByteBuffer

// Factory profile verified in OpenMotoDash interoperability instructions. Manual settings cover variants.
internal const val TRIPPER_FACTORY_PASSPHRASE = "12345678"
private const val TRIPPER_PREFIX = "RE_"

internal fun tripperWifiName(reported: String?): String? = reported?.removeSurrounding("\"")?.takeIf {
    it.startsWith(TRIPPER_PREFIX) && it.length > TRIPPER_PREFIX.length && it.toByteArray().size <= 32 && it.none(Char::isISOControl)
}

data class DashboardNetwork(val network:Network,val local:Inet4Address,val broadcast:Inet4Address,val prefixLength:Int,val ssid:String,val bssid:String? = null)
class WifiUserCancelledException : java.io.IOException("Wi-Fi selection cancelled")
class DashboardWifi(context:Context,private val log:FlightRecorder):AutoCloseable {
    private val manager=context.getSystemService(ConnectivityManager::class.java)
    private val wifiManager=context.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
    private val locations=context.getSystemService(android.location.LocationManager::class.java)
    private var callback:ConnectivityManager.NetworkCallback?=null
    /** A null SSID asks Android to let the rider select a nearby Tripper. */
    suspend fun connect(ssid:String?,password:String,timeoutMs:Int=45_000,bssid:String?=null,attempt:Int=1,onLost:()->Unit):DashboardNetwork {
        check(callback == null) { "A dash Wi-Fi request is already active" }
        log.event("wifi.requested",mapOf("wifi" to wifiManager.isWifiEnabled,"reason" to if(locations.isLocationEnabled) "location_enabled" else "location_disabled","status" to if(password.isEmpty()) "open" else "wpa2"))
        check(wifiManager.isWifiEnabled) { "Turn on Wi-Fi and try again" }
        if (ssid == null) check(locations.isLocationEnabled) { "Enable phone location to find your dash" }
        val pending=CompletableDeferred<DashboardNetwork>()
        val spec=WifiNetworkSpecifier.Builder().apply {
            if (ssid == null) setSsidPattern(PatternMatcher(TRIPPER_PREFIX, PatternMatcher.PATTERN_PREFIX))
            else setSsid(ssid)
            if (ssid != null && bssid != null && attempt % 3 != 0) runCatching { MacAddress.fromString(bssid) }.getOrNull()?.let { setBssid(it) }
            if(password.isNotEmpty()) setWpa2Passphrase(password)
        }.build()
        val request=NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build()
        val flags = ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO
        val started = android.os.SystemClock.elapsedRealtime()
        val cb=object:ConnectivityManager.NetworkCallback(flags) {
            private var selectedNetwork: Network? = null
            private var selectedSsid = ssid
            private var selectedBssid: String? = null
            private var capabilitiesSeen = false
            private var links: LinkProperties? = null

            private fun ready(network:Network) {
                if(pending.isCompleted) return
                if(!capabilitiesSeen) return
                val exactSsid=selectedSsid ?: return
                val address=links?.linkAddresses?.firstOrNull { it.address is Inet4Address } ?: return
                val local=address.address as Inet4Address
                val ip=ByteBuffer.wrap(local.address).int
                val mask=if(address.prefixLength==0) 0 else -1 shl (32-address.prefixLength)
                val broadcast=InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(ip or mask.inv()).array()) as Inet4Address
                log.event("wifi.network_ready",mapOf("network" to network.networkHandle,"host" to local.hostAddress))
                pending.complete(DashboardNetwork(network,local,broadcast,address.prefixLength,exactSsid,selectedBssid))
            }
            override fun onAvailable(network:Network) {
                selectedNetwork=network
                selectedSsid=ssid
                selectedBssid=null
                capabilitiesSeen=false
                links=null
            }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (network != selectedNetwork) return
                val info=capabilities.transportInfo as? WifiInfo
                capabilitiesSeen=true
                if (ssid == null) selectedSsid=tripperWifiName(info?.ssid)
                selectedBssid=info?.bssid?.takeUnless { it == "02:00:00:00:00:00" }
                ready(network)
            }
            override fun onLinkPropertiesChanged(network:Network,linkProperties:LinkProperties) {
                if (network != selectedNetwork) return
                links=linkProperties
                ready(network)
            }
            override fun onUnavailable() { log.event("wifi.unavailable",critical=true);pending.completeExceptionally(if (android.os.SystemClock.elapsedRealtime()-started < timeoutMs-1500L) WifiUserCancelledException() else IllegalStateException("Wi-Fi request unavailable")) }
            override fun onLost(network:Network) {
                if (network != selectedNetwork) return
                log.event("wifi.lost",mapOf("network" to network.networkHandle),true)
                if(!pending.isCompleted) pending.completeExceptionally(IllegalStateException("Wi-Fi lost during setup"))
                onLost()
            }
        }
        callback=cb
        return try {
            manager.requestNetwork(request,cb,timeoutMs)
            withTimeoutOrNull(timeoutMs+5_000L) { pending.await() }
                ?: error(if (ssid == null) "Dash Wi-Fi identity unavailable. Check permissions or enter its Wi-Fi name." else "Dash Wi-Fi connection timed out")
        } catch(t:Throwable) { close();throw t }
    }
    override fun close() { callback?.let { runCatching { manager.unregisterNetworkCallback(it) } };callback=null }
}
