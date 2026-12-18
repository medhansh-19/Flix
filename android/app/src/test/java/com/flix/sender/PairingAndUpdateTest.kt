package com.flix.sender

import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PairingAndUpdateTest {
    private val pin = "a".repeat(64)
    private val secret = "s".repeat(43)

    @Test fun compactQrAndLegacyJsonKeepTheSameTlsIdentityAndSecret() {
        val compact = "flix://pair?v=1&h=192.168.1.5&p=12345&f=$pin&s=$secret&e=2000"
        val json = JSONObject().put("version", 1).put("host", "192.168.1.5").put("port", 12345)
            .put("certificateSHA256", pin).put("secret", secret).put("expiresAt", 2000)
        assertEquals(PairingCode.parse(json.toString(), 1000), PairingCode.parse(compact, 1000))
        assertThrows(IOException::class.java) { PairingCode.parse(compact, 2001) }
        assertThrows(IOException::class.java) { PairingCode.parse(compact + "&f=" + "b".repeat(64), 1000) }
        assertThrows(IOException::class.java) { PairingCode.parse(compact.replace("flix://pair", "flix://wrong"), 1000) }
    }

    @Test fun internetSetupAcceptsOnlyTailscaleIpv4Addresses() {
        assertEquals(Endpoint("100.64.0.1", 45839), tailscaleEndpoint(" 100.64.0.1 "))
        assertNotNull(tailscaleEndpoint("100.127.255.254"))
        listOf("100.63.0.1", "100.128.0.1", "100.64.0.256", "100.064.0.1",
            "100.64.0.1:45839", "example.com", "127.0.0.1").forEach {
            assertNull(it, tailscaleEndpoint(it))
        }
    }

    @Test fun invalidOrCrossPackageUpdateManifestsAreRejected() {
        val json = JSONObject().put("available", true).put("packageName", "com.flix.sender")
            .put("versionCode", 8).put("versionName", "0.7.0").put("minSdk", 26)
            .put("byteCount", 1000).put("sha256", pin).put("notes", "QR fix")
        assertEquals(8L, AndroidRelease.parse(json)?.versionCode)
        assertNull(AndroidRelease.parse(JSONObject().put("available", false)))
        json.put("packageName", "some.other.app")
        assertThrows(IOException::class.java) { AndroidRelease.parse(json) }
        json.put("packageName", "com.flix.sender").put("sha256", "../not-a-hash")
        assertThrows(IOException::class.java) { AndroidRelease.parse(json) }
    }
}
