package me.leaver.rexpocket.alerts

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.content.pm.PackageManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import me.leaver.rexpocket.MainActivity
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.AlertTokens
import me.leaver.rexpocket.data.HostStore

// Background alerts: a quiet notification that keeps the app connected while it is away, and a
// loud one when a program in a pane needs the person.

/** The pane an alert opens. */
data class AlertTarget(val hostId: String, val sessionId: String, val blockId: String)

/** One alert, already in the person's words. */
data class Alert(val target: AlertTarget, val title: String, val text: String, val host: String)

object Alerts {
    /**
     * Whether alerts are on, for the whole process: the watch notification's Stop turns them off
     * from outside any screen, and the screens follow.
     */
    val enabled = MutableStateFlow(false)

    private val tokens = AlertTokens<AlertTarget>()

    // All notification changes and intent consumption run on the main dispatcher.
    private val posted = mutableMapOf<String, AlertTarget>()
    @Volatile private var channelsLocaleTag: String? = null
    private val reconciledStale = AtomicBoolean(false)

    /** Notifications are on for the app and the person has allowed them. */
    fun allowed(context: Context): Boolean {
        val granted = context.checkSelfPermission(
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        return granted && context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
    }

    /** Starts watching [host]; called while the app is on screen, which is when Android allows it. */
    fun watch(context: Context, host: String) {
        context.startForegroundService(
            Intent(context, WatchService::class.java).putExtra(EXTRA_HOST, host)
        )
    }

    fun unwatch(context: Context) {
        context.stopService(Intent(context, WatchService::class.java))
    }

    fun raise(context: Context, alert: Alert) {
        // Notifications can be turned off in system settings while alerts are on; then there is no one to tell.
        if (!allowed(context)) return
        channels(context)
        tokens.revokeWhere { it.hostId == alert.target.hostId && it.blockId == alert.target.blockId }
        val token = tokens.issue(alert.target)
        val open = Intent(context, MainActivity::class.java)
            .setData(Uri.Builder().scheme(SCHEME).authority("open").appendPath(token).build())
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val tap = PendingIntent.getActivity(
            context,
            token.hashCode(),
            open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = Notification.Builder(context, CHANNEL_ATTENTION)
            .setSmallIcon(R.drawable.ic_notifications)
            .setContentTitle(alert.title)
            .setContentText(alert.text)
            .setSubText(alert.host)
            .setStyle(Notification.BigTextStyle().bigText(alert.text))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        val tag = notificationTag(alert.target.hostId, alert.target.blockId)
        context.getSystemService(NotificationManager::class.java)?.notify(tag, ATTENTION_ID, notification)
        posted[tag] = alert.target
    }

    /** The pane no longer waits, or the person went to it: its alert has said what it had to. */
    fun settle(context: Context, hostId: String, blockId: String) {
        val tag = notificationTag(hostId, blockId)
        tokens.revokeWhere { it.hostId == hostId && it.blockId == blockId }
        if (posted.remove(tag) != null) {
            context.getSystemService(NotificationManager::class.java)?.cancel(tag, ATTENTION_ID)
        } else {
            cancelStaleNotificationsOnce(context)
        }
    }

    private fun cancelStaleNotificationsOnce(context: Context) {
        if (reconciledStale.get()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val active = runCatching { manager.activeNotifications }.getOrNull() ?: return
        reconciledStale.set(true)
        for (item in active) {
            val tag = item.tag
            if (item.id == ATTENTION_ID && tag != null && tag !in posted) {
                manager.cancel(tag, ATTENTION_ID)
            }
        }
    }

    fun clearHost(context: Context, hostId: String) {
        val had = posted.values.filter { it.hostId == hostId }
        had.forEach { settle(context, hostId, it.blockId) }
        if (had.isEmpty()) cancelStaleNotificationsOnce(context)
        tokens.revokeWhere { it.hostId == hostId }
    }

    fun clearAll(context: Context) {
        val had = posted.values.toList()
        had.forEach { settle(context, it.hostId, it.blockId) }
        if (had.isEmpty()) cancelStaleNotificationsOnce(context)
        tokens.revokeWhere { true }
    }

    private fun notificationTag(hostId: String, blockId: String): String = "$hostId/$blockId"

    /** The pane an alert's intent names, once; null for anything this process did not issue. */
    fun consume(intent: Intent?): AlertTarget? {
        val uri = intent?.data ?: return null
        if (uri.scheme != SCHEME || uri.authority != "open" || uri.pathSegments.size != 1) return null
        return tokens.consume(uri.lastPathSegment)
    }

    internal fun channels(context: Context) {
        val app = context.applicationContext
        val tag = app.resources.configuration.locales.toLanguageTags()
        if (channelsLocaleTag == tag) return
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_WATCH,
                app.getString(R.string.alerts_channel_watch),
                NotificationManager.IMPORTANCE_MIN
            )
                .apply {
                    description = app.getString(R.string.alerts_channel_watch_body)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ATTENTION,
                app.getString(R.string.alerts_channel_attention),
                NotificationManager.IMPORTANCE_HIGH
            )
                .apply {
                    description = app.getString(R.string.alerts_channel_attention_body)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
        )
        channelsLocaleTag = tag
    }

    /** Updates localized names and descriptions for notification channels that already exist. */
    internal fun refreshExistingChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_WATCH) != null ||
            manager.getNotificationChannel(CHANNEL_ATTENTION) != null
        ) {
            channels(context)
        }
    }

    internal const val CHANNEL_WATCH = "watch"
    internal const val CHANNEL_ATTENTION = "attention"
    internal const val EXTRA_HOST = "host"
    internal const val ACTION_STOP = "me.leaver.rexpocket.alerts.STOP"
    private const val ATTENTION_ID = 2
    private const val SCHEME = "rexpocket-alert"
}

/**
 * Holds the app in the foreground while it is away, so its connection - and the tailnet node it
 * runs over - stay up and Rex's status events keep arriving. It watches nothing itself: the
 * connection the screens already have does, and this only keeps it alive. It ends with the task.
 */
class WatchService : Service() {
    private var inForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Alerts.ACTION_STOP) {
            Alerts.enabled.value = false
            // Persist directly so tapping Stop from the notification survives when MainActivity is gone.
            HostStore.shared(applicationContext).setAlerts(false)
            // If started via startForegroundService() before startForeground() ran, satisfy the
            // foreground contract before stopping so Android never throws ForegroundServiceDidNotStartInTimeException.
            if (!inForeground) {
                Alerts.channels(applicationContext)
                startForeground(
                    WATCH_ID,
                    buildWatchNotification(""),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
                inForeground = true
            }
            stopSelf()
            return START_NOT_STICKY
        }
        Alerts.channels(applicationContext)
        val host = intent?.getStringExtra(Alerts.EXTRA_HOST).orEmpty()
        startForeground(
            WATCH_ID,
            buildWatchNotification(host),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        inForeground = true
        // Killed for memory, the connection is gone with the process; the app restarts it, not this.
        return START_NOT_STICKY
    }

    private fun buildWatchNotification(host: String): Notification {
        val stop = PendingIntent.getService(
            this, 0, Intent(this, WatchService::class.java).setAction(Alerts.ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stopAction = Notification.Action.Builder(null, getString(R.string.alerts_stop), stop).build()
        return Notification.Builder(this, Alerts.CHANNEL_WATCH)
            .setSmallIcon(R.drawable.ic_notifications)
            .setContentTitle(getString(R.string.alerts_title))
            .setContentText(getString(R.string.alerts_watching, host))
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .addAction(stopAction)
            .build()
    }

    private companion object {
        const val WATCH_ID = 1
    }
}
