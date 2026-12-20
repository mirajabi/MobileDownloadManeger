package com.miaadrajabi.downloader

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class DownloadDnsTest {
    private val host = "download.example"
    private var calls = 0

    private fun resolver(success: Int = 0, timestamp: Long = 99,
                         ips: List<String> = listOf("192.0.2.2")) =
        DownloadDns(DownloadDnsConfig(mapOf(host to ips), 3, 0, 10),
            { Backup(timestamp, "192.0.2.1") },
            object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (++calls != success) throw UnknownHostException(hostname)
                    return listOf(InetAddress.getByName("192.0.2.3"))
                }
            }, { 100L })

    @Test fun succeedsOnSecondLookup() {
        assertEquals("192.0.2.3", resolver(2).lookup(host).single().hostAddress)
        assertEquals(2, calls)
    }

    @Test fun backupBeforeConfiguredRoutes() {
        assertEquals(listOf("192.0.2.1", "192.0.2.2"),
            resolver().lookup(host).map { it.hostAddress })
        assertEquals(3, calls)
    }

    @Test fun expiredBackupUsesConfig() {
        assertEquals("192.0.2.2", resolver(timestamp = 90).lookup(host).single().hostAddress)
    }

    @Test(expected = UnknownHostException::class)
    fun noUsableAddresses() {
        resolver(timestamp = 0, ips = emptyList()).lookup(host)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsHostAsIp() {
        resolver(ips = listOf("other.example"))
    }

    @Test fun otherHostsUseSystemOnce() {
        resolver(1).lookup("other.example")
        assertEquals(1, calls)
    }

    @Test fun serviceRestoresDnsAndKeepsExplicitIcon() {
        val listener = java.lang.reflect.Proxy.newProxyInstance(
            DownloadListener::class.java.classLoader, arrayOf(DownloadListener::class.java)
        ) { _, _, _ -> null } as DownloadListener
        val dns = DownloadDnsConfig(mapOf(host to listOf("192.0.2.2")), 3, 1000L)
        val saved = DownloadConfig(dns = dns, notification = NotificationConfig(smallIconRes = 7))
        val restored = saved.forForegroundService(9, listener)
        assertEquals(dns, restored.dns)
        assertEquals(7, restored.notification.smallIconRes)
        org.junit.Assert.assertSame(listener, restored.listeners.single())
        val defaults = DownloadConfig().forForegroundService(9, listener)
        org.junit.Assert.assertNull(defaults.dns)
        assertEquals(9, defaults.notification.smallIconRes)
    }
}
