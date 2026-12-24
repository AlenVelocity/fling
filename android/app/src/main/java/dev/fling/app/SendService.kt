package dev.fling.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.getSystemService

/**
 * Is there while something large is being sent, and does nothing itself. It
 * tells Android that the app is not idle when it is off the screen, and shows
 * how far the throw is, with a way to stop it.
 */
class SendService : Service() {
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            // Only the one it was written for: another may have taken its place since.
            keeper?.stop?.invoke(intent.getIntExtra(WHICH, 0))
            return START_NOT_STICKY
        }
        val notice = keeper?.notice()
        try {
            if (notice == null) throw IllegalStateException("it is over already")
            startForeground(NOTICE, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: Exception) {
            // The throw goes on for as long as the app is on the screen.
            Log.i("Fling", "not kept going in the background: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        // With the screen off the phone would doze between two pieces.
        if (awake == null) {
            awake = getSystemService<PowerManager>()?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "fling:sending")
                ?.apply { acquire(LONGEST_MS) }
        }
        return START_NOT_STICKY
    }

    /** Android allows this kind of service six hours a day, and this is the end of them. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        keeper?.stop?.invoke(null)
        stopSelf()
    }

    override fun onDestroy() {
        awake?.takeIf { it.isHeld }?.release()
        awake = null
    }

    /**
     * Starts the service and lets it go again, and writes its notification.
     * Main thread only. [stop] is given a [Sending.number], or null for all.
     */
    class Keeper(private val app: Context, val stop: (Int?) -> Unit) : Keeping {
        private val main = Handler(Looper.getMainLooper())
        private val notices = app.getSystemService<NotificationManager>()!!
        private var sending: Sending? = null
        private var on = false
        private var written = 0L

        override fun keep(sending: Sending) {
            val another = this.sending !== sending
            this.sending = sending
            if (!on) {
                on = true
                keeper = this
                notices.createNotificationChannel(
                    // Low: no sound, no buzz, nothing over what is on the screen.
                    NotificationChannel(CHANNEL, "Flinging", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "How far a large throw is"
                        setShowBadge(false)
                    },
                )
                written = SystemClock.uptimeMillis()
                // Not startForegroundService: the throw began on the screen, and
                // may be over before the service is up.
                runCatching { app.startService(Intent(app, SendService::class.java)) }
                    .onFailure { Log.i("Fling", "no service: ${it.message}") }
                return
            }
            if (!another && SystemClock.uptimeMillis() - written < 1000) return
            written = SystemClock.uptimeMillis()
            // One more with the same number takes the place of the last. Not
            // before the service is there: it would stay when the service goes.
            if (notices.activeNotifications.any { it.id == NOTICE }) notice()?.let { notices.notify(NOTICE, it) }
        }

        override fun letGo() {
            if (!on) return
            on = false
            sending = null
            app.stopService(Intent(app, SendService::class.java))
            // One that was written in the same moment would be left behind.
            main.postDelayed({ if (!on) notices.cancel(NOTICE) }, 300)
        }

        fun notice(): Notification? {
            val now = sending ?: return null
            val open = PendingIntent.getActivity(
                app, 0, Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val stop = PendingIntent.getService(
                app, now.number, Intent(app, SendService::class.java).setAction(STOP).putExtra(WHICH, now.number),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return Notification.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_sending)
                .setContentTitle("Flinging to ${now.to}")
                .setContentText(if (now.total > 0) "${humanSize(now.gone)} of ${humanSize(now.total)}" else null)
                .setProgress(100, now.percent, now.total <= 0)
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, "Stop", stop).build())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .build()
        }
    }

    private companion object {
        const val STOP = "dev.fling.app.STOP"
        const val WHICH = "which"
        const val CHANNEL = "sending"
        const val NOTICE = 1
        const val LONGEST_MS = 6 * 60 * 60 * 1000L

        /** Whoever started the service, in this same process. */
        var keeper: Keeper? = null
    }
}
