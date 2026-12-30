package com.bitchat.android.nostr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NostrRelayNetworkSecurityTest {

    @Test
    fun `network security config permits cleartext only for onion and loopback`() {
        val xml = firstExisting(
            "src/main/res/xml/network_security_config.xml",
            "app/src/main/res/xml/network_security_config.xml"
        ).readText()
        assertTrue(xml.contains("<base-config cleartextTrafficPermitted=\"false\""))
        assertTrue(xml.contains("<domain-config cleartextTrafficPermitted=\"true\""))
        assertTrue(xml.contains(">onion<"))
        assertTrue(xml.contains(">localhost<"))
        assertTrue(xml.contains(">127.0.0.1<"))
        assertTrue(xml.contains(">::1<"))
        assertFalse(xml.contains("includeSubdomains=\"true\">example.com"))

        val manifest = firstExisting(
            "src/main/AndroidManifest.xml",
            "app/src/main/AndroidManifest.xml"
        ).readText()
        assertTrue(manifest.contains("android:networkSecurityConfig=\"@xml/network_security_config\""))
        assertFalse(manifest.contains("android:usesCleartextTraffic=\"true\""))
    }

    private fun firstExisting(vararg paths: String): File =
        paths.map(::File).first { it.isFile }
}
