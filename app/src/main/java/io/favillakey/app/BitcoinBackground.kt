// BitcoinBackground.kt - the optional background check (firmware issue #118),
// off until the owner turns it on in BITCOIN > Settings > Updates. When iOS
// allows, a periodic WorkManager job reads each wallet from the owner's server
// (no outside server) and posts a local notification naming the wallet, never
// an amount. Twin of BitcoinBackground in the iPhone app.
package io.favillakey.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

object BitcoinBackground {
    private const val WORK = "favilla_btc_bg"
    private const val PREFS = "favilla_btc"
    private const val KEY = "bgUpdates"
    private const val CHANNEL = "btc_updates"

    fun isOn(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    /** Turn the background check on or off. On enqueues a periodic job (iOS decides the real cadence). */
    fun turn(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        val wm = WorkManager.getInstance(ctx.applicationContext)
        if (on) {
            val req = PeriodicWorkRequestBuilder<Worker>(2, TimeUnit.HOURS).build()
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, req)
        } else {
            wm.cancelUniqueWork(WORK)
        }
    }

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL, "Wallet updates", NotificationManager.IMPORTANCE_DEFAULT)
            ch.description = "A wallet changed while Favilla was closed. Names the wallet, never an amount."
            ctx.getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
        }
    }

    private fun notify(ctx: Context, names: List<String>) {
        if (names.isEmpty()) return
        ensureChannel(ctx)
        val text = if (names.size == 1) "${names.first()} changed" else "${names.size} wallets changed"
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.mode_bitcoin)
            .setContentTitle("Favilla Bitcoin")
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(5100, n) }   // POST_NOTIFICATIONS may be denied
    }

    class Worker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
        override suspend fun doWork(): Result {
            if (!isOn(applicationContext)) return Result.success()
            val changed = runCatching { BitcoinStore.backgroundCheck(applicationContext) }.getOrDefault(emptyList())
            notify(applicationContext, changed)
            return Result.success()
        }
    }
}
