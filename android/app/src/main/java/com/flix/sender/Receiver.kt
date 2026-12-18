package com.flix.sender

import android.annotation.SuppressLint
import java.io.IOException
import java.io.File
import java.util.UUID
import java.net.Proxy
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionSpec
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.TlsVersion
import okio.BufferedSink
import okio.source
import org.json.JSONObject

internal val fingerprintPattern = Regex("[0-9a-f]{64}")
private val opaqueCredential = Regex("[A-Za-z0-9_-]{43}")
private val jsonType = "application/json".toMediaType()

internal data class Endpoint(val host: String, val port: Int) {
    init {
        require(host.isNotBlank() && host.none { it.isWhitespace() || it in "/\\?#@" })
        require(port in 1..65535)
        url("/")
    }

    fun url(path: String): HttpUrl = HttpUrl.Builder().scheme("https").host(host)
        .port(port).encodedPath(path).build()
}

internal data class PairingCode(
    val endpoint: Endpoint,
    val fingerprint: String,
    val secret: String,
) {
    companion object {
        fun parse(text: String, now: Long = System.currentTimeMillis() / 1000): PairingCode {
            val code = runCatching {
                val input = text.trim()
                val json = if (input.startsWith("flix://")) {
                    val uri = URI(input)
                    require(uri.scheme == "flix" && uri.host == "pair" && uri.rawUserInfo == null &&
                        uri.port == -1 && uri.path.isNullOrEmpty() && uri.rawFragment == null)
                    val fields = uri.rawQuery.split('&').map {
                        val pair = it.split('=', limit = 2)
                        require(pair.size == 2)
                        URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair[1], "UTF-8")
                    }
                    require(fields.map { it.first }.distinct().size == fields.size)
                    val values = fields.toMap()
                    JSONObject().put("version", values.getValue("v").toInt()).put("host", values.getValue("h"))
                        .put("port", values.getValue("p").toInt()).put("certificateSHA256", values.getValue("f"))
                        .put("secret", values.getValue("s")).put("expiresAt", values.getValue("e").toLong())
                } else JSONObject(input)
                require(json.getInt("version") == 1)
                PairingCode(
                    Endpoint(json.getString("host"), json.getInt("port")),
                    json.getString("certificateSHA256").also { require(fingerprintPattern.matches(it)) },
                    json.getString("secret").also { require(opaqueCredential.matches(it)) },
                ) to json.getLong("expiresAt")
            }.getOrElse { throw IOException("Use a Flix pairing code from your Mac.") }
            if (code.second <= now) throw IOException("This code expired. Open a new code on your Mac.")
            return code.first
        }
    }
}

internal fun tailscaleEndpoint(input: String): Endpoint? {
    val host = input.trim()
    val parts = host.split('.')
    if (parts.size != 4 || parts.any { part ->
            val octet = part.toIntOrNull()
            octet == null || octet !in 0..255 || octet.toString() != part
        } || parts[0] != "100" || parts[1].toInt() !in 64..127
    ) return null
    return Endpoint(host, 45839)
}

internal data class PairedMac(
    val fingerprint: String,
    val token: String,
    val name: String,
    val fallback: Endpoint,
    val internet: Endpoint? = null,
)

internal class ReceiverError(val status: Int, message: String) : IOException(message)

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }

internal class Receiver(pin: String, private val endpoint: Endpoint, private val token: String? = null) {
    // Flix receivers use self-signed identities. A secure pairing code supplies the exact
    // expected certificate; Android's public CA store cannot authenticate this endpoint.
    @SuppressLint("CustomX509TrustManager")
    private val trust = object : X509TrustManager {
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?) {
            throw CertificateException("Unexpected client certificate")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("No receiver certificate")
            val actual = MessageDigest.getInstance("SHA-256").digest(leaf.encoded).hex()
            if (actual != pin) throw CertificateException("The Mac's identity changed.")
        }
    }

    private val client = OkHttpClient.Builder()
        .sslSocketFactory(SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trust), SecureRandom())
        }.socketFactory, trust)
        // The exact leaf pin above is the identity, independent of IP/Bonjour name.
        .hostnameVerifier { _, _ -> true }
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionSpecs(listOf(ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
            .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2).build()))
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .build()

    suspend fun beginPairing(name: String, secret: String): String =
        request("POST", "/v1/pair", JSONObject().put("name", name).put("secret", secret).body())
            .getString("id").also { require(opaqueCredential.matches(it)) }

    suspend fun pairingStatus(id: String): String? {
        val result = request("GET", "/v1/pair/$id")
        return when (result.getString("state")) {
            "pending" -> null
            "approved" -> result.getString("token").also { require(opaqueCredential.matches(it)) }
            "denied" -> throw IOException("Pairing was declined on the Mac.")
            else -> throw IOException("The Mac returned an unknown pairing state.")
        }
    }

    suspend fun offer(item: SharedItem): String =
        request("POST", "${item.path}/offer", JSONObject()
            .put("name", item.name).put("byteCount", item.bytes).put("sha256", item.sha256)
            .put("kind", item.kind.wire).apply {
                if (item.openInSafari) put("openInSafari", true)
            }.body())
            .transferState()

    suspend fun send(item: SharedItem, offeredState: String, landingX: Double? = null, progress: (Long) -> Unit) {
        when (offeredState) {
            "ready" -> return // The Mac may have completed before the previous response was lost.
            "dismissed" -> throw ReceiverError(410, "This arrival was dismissed on the Mac.")
            "offered" -> {
                if (landingX != null) request("POST", "${item.path}/commit",
                    JSONObject().put("landingX", landingX).body())
                request("PUT", "${item.path}/preview", item.previewBytes.toRequestBody("image/jpeg".toMediaType()))
            }
        }
        val result = request("PUT", "${item.path}/original", object : RequestBody() {
            override fun contentLength() = item.bytes
            override fun contentType() = item.mime.toMediaType()
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) {
                item.file.source().use { source ->
                    var sent = 0L
                    var lastPercentage = -1L
                    while (true) {
                        val count = source.read(sink.buffer, 32_768)
                        if (count == -1L) break
                        sent += count
                        if (sent == item.bytes) sink.emit() else sink.emitCompleteSegments()
                        val percentage = sent * 100 / item.bytes
                        if (percentage != lastPercentage) {
                            lastPercentage = percentage
                            progress(sent)
                        }
                    }
                }
            }
        }, upload = true)
        if (result.transferState() != "ready") throw IOException("The Mac has not verified the original.")
    }

    suspend fun androidRelease(): AndroidRelease? =
        AndroidRelease.parse(request("GET", "/v1/android/update"))

    suspend fun downloadRelease(release: AndroidRelease, directory: File, progress: (Long) -> Unit): File =
        suspendCancellableCoroutine { continuation ->
            directory.mkdirs()
            val partial = File(directory, "${UUID.randomUUID()}.partial")
            val destination = File(directory, "${release.sha256}.apk")
            val call = client.newCall(Request.Builder()
                .url(endpoint.url("/v1/android/update/${release.sha256}/apk"))
                .header("Authorization", "Bearer ${requireNotNull(token)}").build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    partial.delete()
                    continuation.resumeWithException(e)
                }
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (!it.isSuccessful) throw ReceiverError(it.code, "Couldn't download the Android update.")
                            val body = it.body ?: throw IOException("Empty Android update.")
                            if (body.contentLength() != release.byteCount) throw IOException("The update size changed. Check for updates again.")
                            val hash = MessageDigest.getInstance("SHA-256")
                            var bytes = 0L
                            body.byteStream().use { input ->
                                partial.outputStream().use { output ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) {
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        bytes += count
                                        if (bytes > release.byteCount) throw IOException("The update is larger than expected.")
                                        hash.update(buffer, 0, count)
                                        output.write(buffer, 0, count)
                                        progress(bytes)
                                    }
                                }
                            }
                            if (bytes != release.byteCount || hash.digest().hex() != release.sha256)
                                throw IOException("The update failed verification. Download it again.")
                            if (!continuation.isActive) throw IOException("Update download cancelled.")
                            if (destination.exists() && !destination.delete()) throw IOException("Couldn't replace the downloaded update.")
                            if (!partial.renameTo(destination)) throw IOException("Couldn't keep the downloaded update.")
                            destination
                        }
                    }
                    partial.delete()
                    result.fold(continuation::resume, continuation::resumeWithException)
                }
            })
        }

    private suspend fun request(method: String, path: String, body: RequestBody? = null, upload: Boolean = false): JSONObject =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(Request.Builder().url(endpoint.url(path)).method(method, body)
                .header("Connection", "close")
                .apply {
                    token?.let { header("Authorization", "Bearer $it") }
                    if (upload) header("Expect", "100-continue")
                }.build())
            // Keep socket timeouts, while allowing a progressing upload to exceed the normal call deadline.
            if (upload) call.timeout().clearTimeout()
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            val bodySource = it.body?.source() ?: throw IOException("Empty response from the Mac.")
                            if (bodySource.request(16_385)) throw IOException("Unexpected response from the Mac.")
                            val result = runCatching { JSONObject(bodySource.readUtf8()) }
                                .getOrElse { throw IOException("Unexpected response from the Mac.") }
                            if (!it.isSuccessful) throw ReceiverError(it.code, result.optString("error", "The Mac rejected the request."))
                            result
                        }
                    }
                    result.fold(continuation::resume, continuation::resumeWithException)
                }
            })
        }

    private fun JSONObject.body() = toString().toRequestBody(jsonType)
    private fun JSONObject.transferState(): String = getString("state").also {
        if (it !in setOf("offered", "receiving", "interrupted", "ready", "dismissed")) {
            throw IOException("The Mac returned an unknown transfer state.")
        }
    }
}
