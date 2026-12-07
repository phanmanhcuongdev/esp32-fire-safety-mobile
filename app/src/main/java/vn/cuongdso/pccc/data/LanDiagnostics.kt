package vn.cuongdso.pccc.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Dns
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.Proxy
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume

private const val HOST = "pccc-v1.lan"
private const val SERVICE = "_pccc-ota._tcp."

internal data class LanNode(val address: Inet4Address, val id: String)
internal data class LanReport(
    val device: JSONObject, val health: JSONObject, val ota: JSONObject,
    val peripherals: JSONObject, val events: JSONArray
)

internal class LanDiagnostics(context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)

    suspend fun discover(expectedId: String?): LanNode? = withTimeoutOrNull(10_000) {
        discoveries().mapNotNull { info ->
            if (!info.serviceName.equals(V1_HOSTNAME.removeSuffix(".local"), ignoreCase = true)) {
                return@mapNotNull null
            }
            val resolved = resolve(info) ?: return@mapNotNull null
            val id = resolved.attributes["id"]?.decodeToString()?.lowercase() ?: return@mapNotNull null
            val host = ipv4(resolved) ?: return@mapNotNull null
            if (!id.matches(Regex("[a-f0-9]{8}2734")) || resolved.port != 8443 ||
                resolved.attributes["api"]?.decodeToString() != "1" ||
                (expectedId != null && !id.equals(expectedId, ignoreCase = true))
            ) return@mapNotNull null
            LanNode(host, id)
        }.firstOrNull()
    }

    @Suppress("DEPRECATION")
    private fun ipv4(info: NsdServiceInfo): Inet4Address? =
        if (Build.VERSION.SDK_INT >= 34) info.hostAddresses.filterIsInstance<Inet4Address>().firstOrNull()
        else info.host as? Inet4Address

    private fun discoveries() = callbackFlow<NsdServiceInfo> {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { close(IOException()) }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceFound(serviceInfo: NsdServiceInfo) { trySend(serviceInfo) }
        }
        nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(info: NsdServiceInfo): NsdServiceInfo? = suspendCancellableCoroutine { next ->
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                if (next.isActive) next.resume(null)
            }
            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                if (next.isActive) next.resume(serviceInfo)
            }
        })
    }

    suspend fun report(node: LanNode, trust: ByteArray, readToken: String): LanReport = withContext(Dispatchers.IO) {
        require(readToken.matches(Regex("[a-fA-F0-9]{64}")))
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(trust))
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("pccc-authorized-trust", certificate)
        }
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        val manager = factory.trustManagers.filterIsInstance<X509TrustManager>().single()
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }
        val client = OkHttpClient.Builder().sslSocketFactory(tls.socketFactory, manager)
            .dns(object : Dns {
                override fun lookup(hostname: String) =
                    if (hostname == HOST) listOf(node.address) else throw UnknownHostException()
            })
            .proxy(Proxy.NO_PROXY).followRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(5, TimeUnit.SECONDS).build()
        fun get(path: String): String = client.newCall(Request.Builder()
            .url("https://$HOST:8443/api/v1/$path")
            .header("Authorization", "Bearer $readToken").build()
        ).execute().use {
            if (!it.isSuccessful) throw BoardError(it.code)
            it.body?.string() ?: throw IOException()
        }
        try {
            val identity = JSONObject(get("device"))
            if (!identity.optString("device_id").equals(node.id, ignoreCase = true) ||
                !identity.optString("hostname").equals(V1_HOSTNAME, ignoreCase = true)
            ) throw IOException()
            LanReport(identity, JSONObject(get("health")), JSONObject(get("ota/status")),
                JSONObject(get("diagnostics/peripherals")), JSONArray(get("diagnostics/logs")))
        } finally {
            client.connectionPool.evictAll()
        }
    }
}

internal fun Device.hardwareIdentity(): String? =
    attributes["device_id"]?.value?.lowercase()?.takeIf { it.matches(Regex("[a-f0-9]{12}")) }
