package com.vision.assistant.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.ArrayDeque

/**
 * Buffers recent incoming notifications in memory so Vision can read them aloud on request.
 */
class VisionNotificationListenerService : NotificationListenerService() {

    data class CapturedNotification(
        val appName: String,
        val packageName: String,
        val title: String,
        val text: String,
        val timestampMs: Long
    )

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) {
            instance = null
        }
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val pkg = sbn.packageName.orEmpty()
        if (pkg == packageName || sbn.isOngoing) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        val appLabel = runCatching {
            val pm = packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)

        synchronized(recentLock) {
            recent.addFirst(
                CapturedNotification(
                    appName = appLabel,
                    packageName = pkg,
                    title = title.take(80),
                    text = text.take(240),
                    timestampMs = sbn.postTime
                )
            )
            while (recent.size > MAX_ITEMS) {
                recent.removeLast()
            }
        }
    }

    companion object {
        private const val MAX_ITEMS = 30
        private val recentLock = Any()
        private val recent = ArrayDeque<CapturedNotification>(MAX_ITEMS)

        @Volatile
        var instance: VisionNotificationListenerService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val expected = ComponentName(context, VisionNotificationListenerService::class.java).flattenToString()
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                ?: return false
            return flat.split(':').any { it.equals(expected, ignoreCase = true) }
        }

        fun getRecent(limit: Int = 8): List<CapturedNotification> {
            synchronized(recentLock) {
                return recent.take(limit.coerceIn(1, MAX_ITEMS))
            }
        }
    }
}
