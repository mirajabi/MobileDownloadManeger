package com.miaadrajabi.downloader

import android.content.Context
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.Locale

/** Keys are exact hostnames. Use an empty list for automatic backup only. */
data class DownloadDnsConfig(
    val hosts: Map<String, List<String>>,
    val maxAttempts: Int = 3,
    val retryDelayMillis: Long = 500,
    val backupMaxAgeMillis: Long = 86_400_000
) {
    init {
        require(maxAttempts in 1..10)
        require(retryDelayMillis in 0L..10000L && backupMaxAgeMillis >= 0)
        hosts.forEach { (host, ips) ->
            require(host.isNotBlank() && host == host.toLowerCase(Locale.ROOT))
            ips.forEach { require(literal(it) != null) { "Expected a numeric IP for $host" } }
        }
    }

    internal fun toJson() = JSONObject().apply {
        put("hosts", JSONObject().also { obj ->
            hosts.forEach { (name, ips) -> obj.put(name, JSONArray(ips)) }
        })
        put("attempts", maxAttempts)
        put("delay", retryDelayMillis)
        put("age", backupMaxAgeMillis)
    }

    internal companion object {
        fun fromJson(json: JSONObject): DownloadDnsConfig {
            val obj = json.getJSONObject("hosts")
            val hosts = obj.keys().asSequence().associateWith { key ->
                val ips = obj.getJSONArray(key)
                List(ips.length()) { ips.getString(it) }
            }
            return DownloadDnsConfig(hosts, json.getInt("attempts"),
                json.getLong("delay"), json.getLong("age"))
        }
    }

    internal fun createClient(context: Context, base: OkHttpClient, report: (String, String) -> Unit): OkHttpClient {
        val prefs = context.getSharedPreferences("downloader_https_backup", Context.MODE_PRIVATE)
        val resolver = DownloadDns(this, report = report, readBackup = { host ->
            prefs.getString(host, null)?.split('|', limit = 2)?.let { parts ->
                parts.first().toLongOrNull()?.let { Backup(it, parts.last()) }
            }
        })
        return base.newBuilder().dns(if (hosts.isEmpty()) Dns.SYSTEM else resolver)
            .eventListener(object : EventListener() {
            override fun dnsStart(call: Call, domainName: String) {
                report("DNS lookup", domainName)
            }
            override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
                report("DNS routes", "$domainName · ${inetAddressList.size} IP")
            }
            override fun connectStart(call: Call, inetSocketAddress: java.net.InetSocketAddress, proxy: Proxy) {
                report("TCP connecting", "${inetSocketAddress.address?.hostAddress}:${inetSocketAddress.port}")
            }
            override fun secureConnectStart(call: Call) {
                report("TLS handshake", call.request().url.host)
            }
            override fun requestHeadersEnd(call: Call, request: okhttp3.Request) {
                report("${request.method} · Waiting for server", request.url.host)
            }
            override fun responseHeadersEnd(call: Call, response: okhttp3.Response) {
                val method = response.request.method
                val title = when {
                    response.code >= 400 -> "HTTP error"
                    method == "HEAD" -> "Checking file"
                    else -> "Waiting for data"
                }
                report(title, "$method · HTTP ${response.code} · ${response.request.url.host}")
            }
            override fun connectFailed(call: Call, inetSocketAddress: java.net.InetSocketAddress,
                                       proxy: Proxy, protocol: okhttp3.Protocol?, ioe: java.io.IOException) {
                val phase = if (ioe is javax.net.ssl.SSLException) "TLS" else "Connection"
                report("$phase failed", "${inetSocketAddress.address?.hostAddress} · ${ioe.javaClass.simpleName}")
            }
            override fun callFailed(call: Call, ioe: java.io.IOException) {
                val phase = when (ioe) {
                    is UnknownHostException -> "DNS"
                    is javax.net.ssl.SSLException -> "TLS"
                    else -> call.request().method
                }
                report("$phase failed", "${call.request().url.host} · ${ioe.javaClass.simpleName}")
            }
            override fun connectionAcquired(call: Call, connection: Connection) {
                val route = connection.route()
                val host = route.address.url.host
                if (hosts.isEmpty() || backupMaxAgeMillis == 0L || host !in hosts ||
                    connection.handshake() == null || route.proxy.type() != Proxy.Type.DIRECT) return
                val ip = route.socketAddress.address?.hostAddress ?: return
                if (literal(ip) != null) {
                    prefs.edit().putString(host, "${System.currentTimeMillis()}|$ip").apply()
                }
            }
        }).build()
    }
}

private fun literal(ip: String): InetAddress? {
    if (':' in ip) {
        if (!ip.matches(Regex("[0-9a-fA-F:.]+"))) return null
    } else {
        val parts = ip.split('.')
        if (parts.size != 4 || parts.any {
                val n = it.toIntOrNull()
                n == null || n !in 0..255 || it != n.toString()
            }) return null
    }
    return try { InetAddress.getByName(ip) } catch (_: UnknownHostException) { null }
}

internal data class Backup(val timestamp: Long, val ip: String)

internal class DownloadDns(
    private val config: DownloadDnsConfig,
    private val readBackup: (String) -> Backup?,
    private val system: Dns = Dns.SYSTEM,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val report: (String, String) -> Unit = { _, _ -> }
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val host = hostname.toLowerCase(Locale.ROOT)
        val configured = config.hosts[host] ?: return system.lookup(hostname)
        var failure = UnknownHostException(host)
        repeat(config.maxAttempts) { attempt ->
            try {
                report("DNS ${attempt + 1}/${config.maxAttempts}", host)
                val result = system.lookup(hostname)
                if (result.isNotEmpty()) return result
            } catch (e: UnknownHostException) {
                report("DNS failed", "$host · ${attempt + 1}/${config.maxAttempts}")
                failure = e
            }
            if (attempt + 1 < config.maxAttempts && config.retryDelayMillis > 0) {
                try {
                    Thread.sleep(config.retryDelayMillis)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw UnknownHostException(host).apply { initCause(e) }
                }
            }
        }
        val backup = readBackup(host)?.takeIf {
            now() - it.timestamp in 0L until config.backupMaxAgeMillis
        }?.let { literal(it.ip) }
        report("DNS fallback", "$host · backup=${backup != null} · config=${configured.size}")
        // OkHttp can try the remaining routes if the backup cannot connect.
        return (listOfNotNull(backup) + configured.mapNotNull { literal(it) })
            .distinct().ifEmpty { throw failure }
    }
}
