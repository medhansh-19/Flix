package com.flix.sender

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class Step { Empty, Preparing, Preview, Checking, Armed, Sending, Retry, Sent, Closed }

internal data class SenderState(
    val step: Step = Step.Empty,
    val mac: PairedMac? = null,
    val nearby: List<DiscoveredMac> = emptyList(),
    val items: List<SharedItem> = emptyList(),
    val completed: Int = 0,
    val total: Int = 0,
    val wristEnabled: Boolean = true,
    val aimingEnabled: Boolean = true,
    val error: String? = null,
    val pairing: String? = null,
    val pairingError: String? = null,
    val uploaded: Long = 0,
    val attempt: Int = 0,
    val usingInternet: Boolean = false,
) {
    val item get() = items.firstOrNull()
}

internal class SenderModel(private val app: Application) : AndroidViewModel(app) {
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val prefs = app.getSharedPreferences("paired-mac", Application.MODE_PRIVATE)
    private val mutable = MutableStateFlow(SenderState(mac = loadMac(),
        wristEnabled = prefs.getBoolean("wrist", true), aimingEnabled = prefs.getBoolean("aiming", true)))
    private val drafts = DraftStore(SharedItem.outbox(app))
    private var landingX = 0.5
    private var sendAfterPreparation: Double? = null
    val state = mutable.asStateFlow()
    private var work: Job? = null
    private var pairing: Job? = null
    private var discoveryRefresh: Job? = null
    private val discovery = MacDiscovery(app) { nearby ->
        mutable.update { it.copy(nearby = nearby) }
        val current = mutable.value
        if (current.step == Step.Preview && current.mac != null && current.error != null &&
            nearby.any { it.fingerprint == current.mac.fingerprint } && work?.isActive != true) checkMac()
    }

    init {
        mutable.update { it.copy(step = Step.Preparing) }
        work = viewModelScope.launch {
            val recovered = withContext(Dispatchers.IO) {
                // Remove Phase 3's obsolete cache, then recover Phase 6's private outbox.
                File(app.cacheDir, "outbox").deleteRecursively()
                drafts.load()
            }
            mutable.update { it.copy(items = recovered, total = recovered.size,
                step = if (recovered.isEmpty()) Step.Empty else Step.Preview) }
            if (recovered.isNotEmpty()) prepareOffer()
        }
    }

    fun startDiscovery() {
        discovery.start()
        if (discoveryRefresh?.isActive == true) return
        discoveryRefresh = viewModelScope.launch {
            while (true) {
                delay(20_000)
                discovery.stop()
                discovery.start()
            }
        }
    }

    fun stopDiscovery() {
        discoveryRefresh?.cancel()
        discoveryRefresh = null
        discovery.stop()
    }

    fun accept(uri: Uri) = accept(listOf(uri))

    fun selectGalleryPhoto(uri: Uri, send: Boolean) {
        val current = mutable.value
        if (current.step !in listOf(Step.Empty, Step.Sent, Step.Closed)) return
        accept(listOf(uri), sendWhenReady = send && current.mac != null)
    }

    fun acceptText(text: String, fromClipboard: Boolean = false) =
        accept(emptyList(), text = text, fromClipboard = fromClipboard)

    fun accept(uris: List<Uri>, sendWhenReady: Boolean = false, requestedLanding: Double = 0.5) =
        accept(uris, text = null, sendWhenReady = sendWhenReady, requestedLanding = requestedLanding)

    private fun accept(uris: List<Uri>, text: String?, fromClipboard: Boolean = false,
                       sendWhenReady: Boolean = false, requestedLanding: Double = 0.5) {
        if (mutable.value.step == Step.Sending) {
            mutable.update { it.copy(error = "Finish or cancel the current transfer before sharing another item.") }
            return
        }
        sendAfterPreparation = requestedLanding.takeIf { sendWhenReady }
        val previousWork = work
        previousWork?.cancel()
        mutable.update { it.copy(items = emptyList(), completed = 0, total = 0,
            error = null, step = Step.Preparing) }
        work = viewModelScope.launch {
            previousWork?.join()
            val prepared = mutableListOf<SharedItem>()
            try {
                withContext(Dispatchers.IO) {
                    drafts.clear()
                    val unique = uris.distinct()
                    if (unique.size > 16) throw IOException("Share up to 16 items at a time.")
                    if (unique.isEmpty()) {
                        val value = text ?: throw IOException("Choose an item or share some text.")
                        prepared += if (SharedItem.validLink(value)) SharedItem.prepareLink(app, value, fromClipboard)
                            else SharedItem.prepareText(app, value)
                    } else {
                        var totalBytes = 0L
                        for (uri in unique) {
                            val item = SharedItem.prepare(app, uri, SharedItem.MAX_SHARE_BYTES - totalBytes)
                            prepared += item
                            totalBytes += item.bytes
                        }
                    }
                    drafts.save(prepared)
                }
                landingX = 0.5
                mutable.update { it.copy(items = prepared.toList(), total = prepared.size, step = Step.Preview) }
                prepareOffer()
            } catch (cancelled: CancellationException) {
                prepared.forEach(drafts::discard)
                throw cancelled
            } catch (failure: Exception) {
                prepared.forEach(drafts::discard)
                mutable.update { it.copy(step = Step.Empty, error = message(failure, "Couldn't open these items.")) }
            }
        }
    }

    fun missingShare() {
        mutable.update { it.copy(error = "Share text, a link, PNG/JPEG image, MP4 video, PDF or TXT document.") }
    }

    fun missingClipboardText() {
        mutable.update { it.copy(error = "Copy some text, then tap Use clipboard again.") }
    }

    fun setWrist(enabled: Boolean) {
        prefs.edit { putBoolean("wrist", enabled) }
        mutable.update { it.copy(wristEnabled = enabled) }
    }

    fun setAiming(enabled: Boolean) {
        prefs.edit { putBoolean("aiming", enabled) }
        mutable.update { it.copy(aimingEnabled = enabled) }
    }

    fun checkMac() {
        if (work?.isActive == true || mutable.value.step != Step.Preview) return
        work = viewModelScope.launch { prepareOffer() }
    }

    private suspend fun prepareOffer() {
        val item = mutable.value.item ?: return
        val mac = mutable.value.mac ?: return
        mutable.update { it.copy(step = Step.Checking, error = null) }
        try {
            val result = contact(mac) { receiver, internet ->
                receiver.offer(item).also { mutable.update { state -> state.copy(usingInternet = internet) } }
            }
            val step = when (result) {
                "dismissed" -> throw ReceiverError(410, "The arrival was dismissed on the Mac.")
                "ready" -> Step.Sent
                "interrupted", "receiving" -> Step.Retry
                else -> Step.Armed
            }
            mutable.update { it.copy(step = step) }
            val requestedLanding = sendAfterPreparation
            if (step == Step.Armed && requestedLanding != null) sendAt(requestedLanding)
            if (step == Step.Sent) {
                withContext(Dispatchers.IO) {
                    val pending = mutable.value.items.drop(1)
                    drafts.save(pending)
                    drafts.discard(item)
                }
                mutable.update { it.copy(items = it.items.drop(1), completed = it.completed + 1) }
                if (mutable.value.items.isNotEmpty()) {
                    mutable.update { it.copy(step = Step.Preview) }
                    prepareOffer()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            sendAfterPreparation = null
            transferFailed(failure, Step.Preview)
        }
    }

    fun send() { sendAt(null) }

    fun sendAt(aim: Double?) {
        val current = mutable.value
        val mac = current.mac ?: return
        if (current.items.isEmpty() || current.step !in listOf(Step.Armed, Step.Retry)) return
        sendAfterPreparation = null
        if (current.step == Step.Armed) landingX = aim?.coerceIn(0.0, 1.0) ?: 0.5
        val previousWork = work
        val attempt = current.attempt + 1
        mutable.update { it.copy(attempt = attempt, step = Step.Sending, uploaded = 0, error = null) }
        work = viewModelScope.launch {
            previousWork?.join()
            try {
                while (mutable.value.items.isNotEmpty()) {
                    val item = mutable.value.items.first()
                    // Each item keeps its UUID across reconnects, cancellation and process death.
                    // Select the route before sending any content. An interrupted upload keeps
                    // its ID and can select a fresh route on Retry.
                    val (receiver, offeredState) = contact(mac) { candidate, internet ->
                        val offered = candidate.offer(item)
                        mutable.update { it.copy(usingInternet = internet) }
                        candidate to offered
                    }
                    receiver.send(item, offeredState, landingX) { bytes ->
                        mutable.update {
                            if (it.step == Step.Sending && it.attempt == attempt) it.copy(uploaded = bytes) else it
                        }
                    }
                    val remaining = mutable.value.items.drop(1)
                    withContext(Dispatchers.IO) {
                        drafts.save(remaining)
                        drafts.discard(item)
                    }
                    mutable.update { it.copy(items = remaining, completed = it.completed + 1, uploaded = 0) }
                }
                mutable.update { it.copy(step = Step.Sent, error = null) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                transferFailed(failure, Step.Retry)
            }
        }
    }

    fun cancelSend() {
        if (mutable.value.step != Step.Sending) return
        work?.cancel()
        mutable.update { it.copy(step = Step.Retry, error = "Sending stopped. You can retry the remaining items.") }
    }

    fun clearItems() {
        if (mutable.value.step == Step.Sending) return
        sendAfterPreparation = null
        val previousWork = work
        previousWork?.cancel()
        mutable.update { it.copy(items = emptyList(), total = 0, completed = 0, error = null, step = Step.Empty) }
        work = viewModelScope.launch {
            previousWork?.join()
            withContext(Dispatchers.IO) {
                drafts.clear()
            }
        }
    }

    fun pairingFailed(message: String) {
        mutable.update { it.copy(pairingError = message) }
    }

    fun pairFromImage(uri: Uri, manualHost: String) {
        if (pairing?.isActive == true || mutable.value.step == Step.Sending) return
        mutable.update { it.copy(pairing = "Reading the QR image…", pairingError = null) }
        pairing = viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) { PairingQrDecoder.read(app, uri) }
                mutable.update { it.copy(pairing = null) }
                pairing = null
                pair(text, manualHost)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutable.update { it.copy(pairing = null, pairingError =
                    message(failure, "Couldn't read that QR code. Try a clearer image or paste pairing details.")) }
            }
        }
    }

    fun pair(text: String, manualHost: String) {
        if (pairing?.isActive == true || mutable.value.step == Step.Sending) return
        mutable.update { it.copy(pairing = "Contacting your Mac…", pairingError = null) }
        pairing = viewModelScope.launch {
            try {
                val code = PairingCode.parse(text)
                val nearby = if (manualHost.isBlank()) {
                    withTimeoutOrNull(1500) {
                        var matches = mutable.value.nearby.filter { it.fingerprint == code.fingerprint }
                        while (matches.isEmpty()) {
                            delay(100)
                            matches = mutable.value.nearby.filter { it.fingerprint == code.fingerprint }
                        }
                        matches
                    }.orEmpty()
                } else emptyList()
                val endpoints = if (manualHost.isBlank()) {
                    (nearby.map { it.endpoint } + code.endpoint).distinct()
                } else {
                    listOf(runCatching { Endpoint(manualHost.trim(), code.endpoint.port) }
                        .getOrElse { throw IOException("Enter the Mac’s hostname or IP address.") })
                }
                val name = Build.MODEL.take(30).ifBlank { "Android" }
                val (endpoint, receiver, id) = beginPairing(code, endpoints, name)
                mutable.update { it.copy(pairing = "Approve this phone on your Mac…") }
                val token = withTimeoutOrNull(120_000) {
                    var approval: String? = null
                    while (approval == null) {
                        delay(850)
                        approval = receiver.pairingStatus(id)
                    }
                    approval
                } ?: throw IOException("The pairing request expired. Open a new code on your Mac.")
                val mac = PairedMac(code.fingerprint, token,
                    nearby.firstOrNull()?.name ?: code.endpoint.host.removeSuffix(".local"), endpoint)
                saveMac(mac)
                mutable.update { it.copy(mac = mac, pairing = null, error = null) }
                // The screenshot can finish preparing while the pairing sheet is open.
                checkMac()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutable.update { it.copy(pairing = null, pairingError = message(failure, "Couldn’t pair with this Mac.")) }
            }
        }
    }

    private suspend fun beginPairing(
        code: PairingCode, endpoints: List<Endpoint>, name: String,
    ): Triple<Endpoint, Receiver, String> {
        for ((index, endpoint) in endpoints.withIndex()) {
            val receiver = Receiver(code.fingerprint, endpoint)
            try {
                return Triple(endpoint, receiver, receiver.beginPairing(name, code.secret))
            } catch (failure: IOException) {
                // Only switch destinations when the pairing request could not reach the Mac.
                if (index == endpoints.lastIndex ||
                    (failure !is ConnectException && failure !is UnknownHostException && failure !is SSLHandshakeException)
                ) throw failure
            }
        }
        error("Missing pairing address")
    }

    fun cancelPairing() {
        pairing?.cancel()
        pairing = null
        mutable.update { it.copy(pairing = null, pairingError = null) }
    }

    fun forget() {
        if (mutable.value.step == Step.Sending) return
        sendAfterPreparation = null
        cancelPairing()
        if (mutable.value.step == Step.Checking) {
            work?.cancel()
            work = null
        }
        prefs.edit { remove("fingerprint"); remove("token"); remove("name"); remove("host"); remove("port"); remove("internetHost") }
        mutable.update {
            it.copy(mac = null, usingInternet = false, error = null, step = when (it.step) {
                Step.Armed, Step.Checking, Step.Retry -> Step.Preview
                else -> it.step
            })
        }
    }

    fun setInternetEndpoint(endpoint: Endpoint?) {
        val current = mutable.value
        val mac = current.mac ?: return
        if (current.step == Step.Sending || mac.internet == endpoint) return
        val updated = mac.copy(internet = endpoint)
        saveMac(updated)
        if (current.step in listOf(Step.Checking, Step.Armed, Step.Preview)) {
            work?.cancel()
            work = null
            sendAfterPreparation = null
            mutable.update { it.copy(mac = updated, usingInternet = false, step = Step.Preview, error = null) }
            checkMac()
        } else {
            mutable.update { it.copy(mac = updated, usingInternet = false) }
        }
    }

    @Suppress("DEPRECATION") // Include the physical LAN when the VPN is Android's default network.
    private fun hasLocalNetwork(): Boolean = connectivity?.allNetworks?.any { network ->
        val capabilities = connectivity.getNetworkCapabilities(network)
        capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
    } == true

    private suspend fun <T : Any> contact(
        mac: PairedMac,
        operation: suspend (Receiver, Boolean) -> T,
    ): T {
        val local = (mutable.value.nearby.filter { it.fingerprint == mac.fingerprint }.map { it.endpoint } +
            mac.fallback).distinct()
        val internet = mac.internet
        val network = connectivity?.activeNetwork
        val vpn = network != null &&
            connectivity?.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

        var lastFailure: IOException? = null
        suspend fun tryLocal(): T? {
            for (endpoint in local) {
                try {
                    val result = operation(Receiver(mac.fingerprint, endpoint, mac.token), false)
                    val current = mutable.value.mac
                    if (current == mac && current.fallback != endpoint) {
                        val updated = current.copy(fallback = endpoint)
                        saveMac(updated)
                        mutable.update { it.copy(mac = updated) }
                    }
                    return result
                } catch (failure: IOException) {
                    if (failure is ReceiverError) throw failure
                    lastFailure = failure
                }
            }
            return null
        }

        if (internet == null) return tryLocal() ?: throw requireNotNull(lastFailure)
        if (hasLocalNetwork()) {
            // On a different Wi-Fi network, bound the time spent probing stale LAN addresses.
            val result = if (vpn) withTimeoutOrNull(900) { tryLocal() } else tryLocal()
            if (result != null) return result
        }
        if (!vpn) {
            throw IOException("Connect Tailscale on both devices, or join the same local network.")
        }
        return operation(Receiver(mac.fingerprint, internet, mac.token), true)
    }

    private fun transferFailed(failure: Exception, next: Step) {
        if (failure is ReceiverError && failure.status == 401) {
            prefs.edit { remove("fingerprint"); remove("token"); remove("name"); remove("host"); remove("port"); remove("internetHost") }
            mutable.update { it.copy(mac = null, usingInternet = false, step = Step.Preview, error = "Pair with your Mac again to send.") }
        } else {
            val step = if (failure is ReceiverError &&
                (failure.status == 410 || (failure.status == 409 && failure.message == "Transfer ID is unavailable."))
            ) Step.Closed else next
            // Keep a closed item available until Clear; it must never resend under a new ID automatically.
            mutable.update { it.copy(step = step, error = message(failure, "Couldn’t send this item.")) }
        }
    }

    private fun loadMac(): PairedMac? = runCatching {
        val fingerprint = requireNotNull(prefs.getString("fingerprint", null))
        require(fingerprintPattern.matches(fingerprint))
        PairedMac(fingerprint, requireNotNull(prefs.getString("token", null)), requireNotNull(prefs.getString("name", null)),
            Endpoint(requireNotNull(prefs.getString("host", null)), prefs.getInt("port", 0)),
            prefs.getString("internetHost", null)?.let(::tailscaleEndpoint))
    }.getOrNull()

    private fun saveMac(mac: PairedMac) {
        prefs.edit {
            putString("fingerprint", mac.fingerprint)
            putString("token", mac.token)
            putString("name", mac.name)
            putString("host", mac.fallback.host)
            putInt("port", mac.fallback.port)
            putString("internetHost", mac.internet?.host)
        }
    }

    override fun onCleared() {
        discovery.stop()
    }

    private fun message(failure: Exception, fallback: String) = when (failure) {
        is SSLException -> "Couldn't verify the Mac’s identity. Open a new pairing code if the Mac changed."
        is ConnectException, is UnknownHostException, is SocketTimeoutException ->
            if (mutable.value.mac?.internet != null)
                "Can’t reach your Mac. Check Flix and Tailscale on both devices."
            else "Can’t reach your Mac. Check that Flix is open and both devices are on the same Wi-Fi."
        is SecurityException -> "Flix couldn’t read the item. Share it again or choose it in Photos."
        is ReceiverError -> failure.message ?: fallback
        is IOException -> failure.message?.takeIf { failure.javaClass == IOException::class.java && it.endsWith('.') } ?: fallback
        else -> fallback
    }
}
