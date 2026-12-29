package com.nova.assistant

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class NovaWhatsAppListener : NotificationListenerService() {

    companion object {
        var isConnected = false
        var lastProcessedKey: String = ""
        var onWhatsAppCommand: ((String, String, String) -> Unit)? = null
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
    }

    override fun onListenerDisconnected() {
        isConnected = false
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val pkg = sbn.packageName ?: return
        if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return

        val prefs = getSharedPreferences("nova_prefs", Context.MODE_PRIVATE)
        val allowedSender = prefs.getString("whatsapp_sender", "")?.trim()?.lowercase() ?: ""
        if (allowedSender.isEmpty()) return

        val extras = sbn.notification.extras ?: return
        val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: return
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim() ?: return
        if (text.isEmpty()) return

        // Only respond to the configured contact name
        if (!sender.lowercase().contains(allowedSender)) return

        // Deduplicate same notification update
        val dedupeKey = "${sbn.key}:$text"
        if (dedupeKey == lastProcessedKey) return
        lastProcessedKey = dedupeKey

        val replyAction = findReplyAction(sbn.notification) ?: return

        val service = NovaAccessibilityService.instance
        if (service != null && !NovaAccessibilityService.isGreyLocked) {
            FloatingOrbService.updateBubble("WA: $text")
            service.executeUserGoal(text) { reply ->
                val cleanReply = reply.replace(Regex("(?m)^.*Model:.*$"), "").trim()
                val report = "Task Complete!\n$cleanReply"
                sendDirectReply(replyAction, report)
                onWhatsAppCommand?.invoke(sender, text, report)
            }
        } else {
            sendDirectReply(
                replyAction,
                "Nova Accessibility ON karein ya phone unlocked rakhein, tabhi task chalega."
            )
        }
    }

    private fun findReplyAction(notification: Notification): Notification.Action? {
        val actions = notification.actions ?: return null
        return actions.firstOrNull { action ->
            val inputs = action.remoteInputs
            inputs != null && inputs.isNotEmpty()
        }
    }

    private fun sendDirectReply(action: Notification.Action, replyText: String) {
        val remoteInputs = action.remoteInputs ?: return
        val intent = Intent()
        val bundle = Bundle()
        for (input in remoteInputs) {
            bundle.putCharSequence(input.resultKey, replyText)
        }
        RemoteInput.addResultsToIntent(remoteInputs, intent, bundle)
        try {
            action.actionIntent.send(this, 0, intent)
        } catch (_: PendingIntent.CanceledException) {}
    }
}
