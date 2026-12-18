package com.flix.sender

import java.io.File
import java.security.MessageDigest
import java.util.UUID
import javax.net.ssl.SSLException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReceiverTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun unverifiedReceiverDoesNotGetThePairingSecret() = withReceiver { server, endpoint, _ ->
        server.enqueue(json("""{"id":"${"p".repeat(43)}","state":"pending"}"""))
        assertThrows(SSLException::class.java) {
            runBlocking { Receiver("0".repeat(64), endpoint).beginPairing("Phone", "s".repeat(43)) }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun previewAndExactOriginalAreSeparateAndTheRetryKeepsTheTransferId() = withReceiver { server, endpoint, pin ->
        val token = "t".repeat(43)
        val raw = byteArrayOf(0, 1, 2, -1)
        val preview = byteArrayOf(6, 7, 8)
        val file = temporary.newFile().apply { writeBytes(raw) }
        val item = SharedItem(UUID.randomUUID(), file, "Image.png", file.length(), sha(raw), "image/png", preview)
        val receiver = Receiver(pin, endpoint, token)
        server.enqueue(json("""{"state":"offered"}"""))
        server.enqueue(json("""{"state":"receiving"}"""))
        server.enqueue(originalReady())
        server.enqueue(json("""{"state":"ready"}"""))

        runBlocking {
            receiver.send(item, receiver.offer(item)) {}
            receiver.send(item, receiver.offer(item)) {}
        }
        val firstOffer = server.takeRequest()
        assertEquals("Bearer $token", firstOffer.getHeader("Authorization"))
        assertEquals("${item.path}/offer", firstOffer.path)
        assertEquals(sha(raw), org.json.JSONObject(firstOffer.body.readUtf8()).getString("sha256"))
        val previewRequest = server.takeRequest()
        assertEquals("${item.path}/preview", previewRequest.path)
        assertArrayEquals(preview, previewRequest.body.readByteArray())
        val originalRequest = server.takeRequest()
        assertEquals("${item.path}/original", originalRequest.path)
        assertEquals("100-continue", originalRequest.getHeader("Expect"))
        assertEquals(raw.size.toString(), originalRequest.getHeader("Content-Length"))
        assertArrayEquals(raw, originalRequest.body.readByteArray())
        assertEquals(firstOffer.path, server.takeRequest().path)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun interruptedTransferSkipsPreviewAndRetriesOriginalFromByteZero() = withReceiver { server, endpoint, pin ->
        val raw = byteArrayOf(3, 4, -7)
        val file = temporary.newFile().apply { writeBytes(raw) }
        val item = SharedItem(UUID.randomUUID(), file, "Image.png", file.length(), sha(raw), "image/png", byteArrayOf(1))
        val receiver = Receiver(pin, endpoint, "t".repeat(43))
        server.enqueue(json("""{"state":"interrupted"}"""))
        server.enqueue(originalReady())
        runBlocking { receiver.send(item, receiver.offer(item)) {} }
        assertEquals("${item.path}/offer", server.takeRequest().path)
        val original = server.takeRequest()
        assertEquals("${item.path}/original", original.path)
        assertArrayEquals(raw, original.body.readByteArray())
    }

    @Test
    fun aimedLinkCommitsBeforeItsIconAndPreservesItsUtf8Bytes() = withReceiver { server, endpoint, pin ->
        val raw = "https://example.org/shared?q=paper".toByteArray()
        val file = temporary.newFile().apply { writeBytes(raw) }
        val item = SharedItem(UUID.randomUUID(), file, "Web Link", file.length(), sha(raw), "text/plain",
            byteArrayOf(), ItemKind.Link, raw.decodeToString())
        val receiver = Receiver(pin, endpoint, "t".repeat(43))
        for (state in listOf("offered", "offered", "receiving")) {
            server.enqueue(json("""{"state":"$state"}"""))
        }
        server.enqueue(originalReady())
        runBlocking { receiver.send(item, receiver.offer(item), 0.25) {} }
        val metadata = org.json.JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("link", metadata.getString("kind"))
        val commit = server.takeRequest()
        assertEquals("${item.path}/commit", commit.path)
        assertEquals(0.25, org.json.JSONObject(commit.body.readUtf8()).getDouble("landingX"), 0.0)
        val preview = server.takeRequest()
        assertEquals("${item.path}/preview", preview.path)
        assertEquals(0L, preview.bodySize)
        assertArrayEquals(raw, server.takeRequest().body.readByteArray())
    }

    private fun withReceiver(run: (MockWebServer, Endpoint, String) -> Unit) {
        val identity = HeldCertificate.Builder().commonName("Flix Receiver").build()
        val tls = HandshakeCertificates.Builder().heldCertificate(identity).build()
        MockWebServer().use { server ->
            server.useHttps(tls.sslSocketFactory(), false)
            server.protocols = listOf(okhttp3.Protocol.HTTP_1_1)
            server.start()
            run(server, Endpoint("127.0.0.1", server.port), sha(identity.certificate.encoded))
        }
    }

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    private fun originalReady() = json("""{"state":"ready"}""").setSocketPolicy(SocketPolicy.EXPECT_CONTINUE)
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
}
