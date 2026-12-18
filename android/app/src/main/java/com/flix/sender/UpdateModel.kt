package com.flix.sender

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class UpdateState(
    val release: AndroidRelease? = null,
    val checking: Boolean = false,
    val downloading: Boolean = false,
    val downloaded: File? = null,
    val progress: Long = 0,
    val message: String? = null,
    val error: String? = null,
    val prompt: Boolean = false,
)

internal class UpdateModel(private val app: Application) : AndroidViewModel(app) {
    private val mutable = MutableStateFlow(UpdateState())
    val state = mutable.asStateFlow()
    private val prefs = app.getSharedPreferences("android-updates", 0)
    private var poll: Job? = null
    private var checkWork: Job? = null
    private var downloadWork: Job? = null
    private var generation = 0
    private var mac: PairedMac? = null
    private var nearby: List<DiscoveredMac> = emptyList()
    private val directory = File(app.cacheDir, "android-updates")

    fun foreground(active: Boolean) {
        poll?.cancel()
        poll = null
        if (active) {
            poll = viewModelScope.launch {
                while (true) { check(false); delay(20_000) }
            }
        }
    }

    fun connection(mac: PairedMac?, nearby: List<DiscoveredMac>) {
        val changed = this.mac?.fingerprint != mac?.fingerprint || this.mac?.token != mac?.token
        if (changed) { generation++; checkWork?.cancel(); downloadWork?.cancel() }
        this.mac = mac
        this.nearby = nearby
        if (changed) {
            mutable.update { UpdateState() }
            check(false)
        }
    }

    fun check(manual: Boolean = true) {
        val mac = mac ?: run {
            if (manual) mutable.update { it.copy(message = "Pair your Mac to check for local updates.") }
            return
        }
        if (downloadWork?.isActive == true) return
        if (checkWork?.isActive == true) {
            if (manual) mutable.update { it.copy(checking = true) }
            return
        }
        mutable.update { it.copy(checking = manual, error = null) }
        checkWork = viewModelScope.launch {
            try {
                var failure: Exception? = null
                val endpoints = (nearby.filter { it.fingerprint == mac.fingerprint }.map { it.endpoint } + mac.fallback).distinct()
                for ((index, endpoint) in endpoints.withIndex()) {
                    try {
                        val release = Receiver(mac.fingerprint, endpoint, mac.token).androidRelease()
                        val newer = release?.takeIf { it.versionCode > ApkUpdates.version(ApkUpdates.installed(app)) }
                        mutable.update { state ->
                            state.copy(release = newer, checking = false, error = null,
                                downloaded = state.downloaded.takeIf { state.release?.sha256 == newer?.sha256 },
                                message = if (newer == null) "You're up to date. Your Mac has no newer Android build." else null,
                                prompt = newer != null && prefs.getLong("later", 0) < newer.versionCode)
                        }
                        return@launch
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) {
                        failure = error
                        if (error is ReceiverError || index == endpoints.lastIndex) break
                    }
                }
                if (manual) throw failure ?: java.io.IOException("Couldn't reach your Mac.")
                mutable.update { it.copy(checking = false) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                mutable.update { it.copy(checking = false,
                    error = "Couldn't check for updates. Open Flix on your Mac and use the same Wi-Fi.") }
            }
        }
    }

    fun later() {
        mutable.value.release?.let { prefs.edit().putLong("later", it.versionCode).apply() }
        mutable.update { it.copy(prompt = false) }
    }

    fun download() {
        val release = mutable.value.release ?: return
        val mac = mac ?: return
        if (downloadWork?.isActive == true) return
        checkWork?.cancel()
        val currentGeneration = generation
        mutable.update { it.copy(checking = false, downloading = true, progress = 0, error = null, message = null, downloaded = null) }
        downloadWork = viewModelScope.launch {
            try {
                val endpoint = nearby.firstOrNull { it.fingerprint == mac.fingerprint }?.endpoint ?: mac.fallback
                val file = Receiver(mac.fingerprint, endpoint, mac.token).downloadRelease(release, directory) { bytes ->
                    if (generation == currentGeneration) mutable.update { it.copy(progress = bytes) }
                }
                withContext(Dispatchers.IO) { ApkUpdates.verify(app, file, release) }
                if (generation == currentGeneration)
                    mutable.update { it.copy(downloading = false, downloaded = file, message = "Verified. Ready to install.") }
            } catch (cancelled: CancellationException) {
                if (generation == currentGeneration) mutable.update { it.copy(downloading = false) }
                throw cancelled
            } catch (failure: Exception) {
                if (generation == currentGeneration)
                    mutable.update { it.copy(downloading = false, error = failure.message ?: "Couldn't download the update.") }
            }
        }
    }

    fun cancelDownload() { downloadWork?.cancel(); mutable.update { it.copy(downloading = false) } }
    fun installError(message: String) { mutable.update { it.copy(error = message) } }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            directory.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() }
        }
    }
}
