package com.flix.sender

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

internal object UpdateNotifications {
    const val SHOW = "com.flix.sender.SHOW_UPDATES"
    private const val CHANNEL = "local-android-updates"

    fun allowed(context: Context): Boolean = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun enabled(context: Context) = context.getSharedPreferences("android-updates", 0).getBoolean("notifications", false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences("android-updates", 0).edit().putBoolean("notifications", enabled).apply()
        schedule(context)
    }

    fun schedule(context: Context) {
        val work = WorkManager.getInstance(context)
        if (!enabled(context) || !allowed(context)) { work.cancelUniqueWork(CHANNEL); return }
        val request = PeriodicWorkRequestBuilder<LocalUpdateWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        work.enqueueUniquePeriodicWork(CHANNEL, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun notify(context: Context, release: AndroidRelease) {
        if (!allowed(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Flix app updates", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 71,
            Intent(context, MainActivity::class.java).putExtra(SHOW, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(71, NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_update_notification).setContentTitle("Flix update available")
            .setContentText("Version ${release.versionName} is ready on your Mac. Tap to review.")
            .setContentIntent(open).setAutoCancel(true).build())
    }
}

class LocalUpdateWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        if (!UpdateNotifications.enabled(applicationContext) || !UpdateNotifications.allowed(applicationContext)) return Result.success()
        val mac = applicationContext.pairedMac() ?: return Result.success()
        return try {
            val endpoint = withContext(Dispatchers.Main) {
                var discovery: MacDiscovery? = null
                try {
                    withTimeoutOrNull(5_000) {
                        suspendCancellableCoroutine<Endpoint> { continuation ->
                            discovery = MacDiscovery(applicationContext) { devices ->
                                val found = devices.firstOrNull { it.fingerprint == mac.fingerprint }
                                if (found != null && continuation.isActive) continuation.resume(found.endpoint)
                            }.also { it.start() }
                        }
                    }
                } finally { discovery?.stop() }
            } ?: mac.fallback
            val release = Receiver(mac.fingerprint, endpoint, mac.token).androidRelease()
            val prefs = applicationContext.getSharedPreferences("android-updates", 0)
            if (release != null && release.versionCode > ApkUpdates.version(ApkUpdates.installed(applicationContext)) &&
                release.versionCode > prefs.getLong("notified", 0)) {
                UpdateNotifications.notify(applicationContext, release)
                prefs.edit().putLong("notified", release.versionCode).apply()
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A laptop being asleep/off Wi-Fi is normal. Check again at the next interval.
            Result.success()
        }
    }
}
