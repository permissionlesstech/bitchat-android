package com.bitchat.android.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class PublicInternetTest {
    @Test
    fun `public https URLs are accepted`() {
        listOf(
            "https://media.example.com/file.bin",
            "https://media.example.com:8443/file?x=1",
            "https://1.1.1.1/file",
            "https://[2606:4700:4700::1111]/file",
            "https://3com.example/file"
        ).forEach { assertNotNull(it, PublicInternet.httpsUrl(it)) }
    }

    @Test
    fun `local, private and disguised destinations are refused`() {
        listOf(
            "http://media.example.com/file",
            "ftp://media.example.com/file",
            "file:///etc/hosts",
            "not a url",
            "https://user:secret@media.example.com/file",
            "https://user@media.example.com/file",
            "https://localhost/file",
            "https://localhost./file",
            "https://router/file",
            "https://printer.local/file",
            "https://metadata.google.internal/file",
            "https://nas.home.arpa/file",
            "https://service.onion/file",
            "https://0.0.0.0/file",
            "https://10.0.0.1/file",
            "https://100.64.0.1/file",
            "https://127.0.0.1/file",
            "https://127.0.0.1./file",
            "https://169.254.169.254/file",
            "https://172.16.0.1/file",
            "https://192.168.1.1/file",
            "https://198.18.0.1/file",
            "https://203.0.113.5/file",
            "https://224.0.0.1/file",
            "https://255.255.255.255/file",
            "https://127.1/file",
            "https://2130706433/file",
            "https://0x7f.0.0.1/file",
            "https://0177.0.0.1/file",
            "https://1.1.1.256/file",
            "https://[::1]/file",
            "https://[::]/file",
            "https://[::ffff:127.0.0.1]/file",
            "https://[::ffff:192.168.1.1]/file",
            "https://[64:ff9b::7f00:1]/file",
            "https://[fe80::1]/file",
            "https://[fd00::1]/file",
            "https://[ff02::1]/file",
            "https://[2001:db8::1]/file",
            "https://[2001::1]/file",
            "https://[2002:7f00:1::]/file"
        ).forEach { assertNull(it, PublicInternet.httpsUrl(it)) }
    }

    @Test
    fun `resolver hides private addresses`() {
        assertThrows(UnknownHostException::class.java) { PublicInternet.dns.lookup("127.0.0.1") }
        assertThrows(UnknownHostException::class.java) { PublicInternet.dns.lookup("10.1.2.3") }
        assertEquals(
            listOf(InetAddress.getByName("1.1.1.1")),
            PublicInternet.dns.lookup("1.1.1.1")
        )
        // VPN apps answer names with these, but nobody else may point a URL at them.
        assertEquals(1, PublicInternet.dns.lookup("198.18.0.5").size)
        assertEquals(1, PublicInternet.dns.lookup("198.19.255.1").size)
        assertNull(PublicInternet.httpsUrl("https://198.18.0.5/file"))
        assertTrue(PublicInternet.isPublicAddress(InetAddress.getByName("9.9.9.9")))
        assertFalse(PublicInternet.isPublicAddress(InetAddress.getByName("192.0.2.1")))
    }
}
