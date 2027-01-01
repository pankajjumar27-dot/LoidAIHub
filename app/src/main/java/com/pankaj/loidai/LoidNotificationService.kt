package com.pankaj.loidai

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.*

class LoidNotificationService : NotificationListenerService() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var lastNotifTime = 0L
    private var lastNotifKey = ""

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (pkg != "com.snapchat.android" && pkg != "com.instagram.android") return

        val prefs = BrainEngine.getPrefs(this)
        if (pkg == "com.snapchat.android" && !prefs.getBoolean("snap_on", false)) return
        if (pkg == "com.instagram.android" && !prefs.getBoolean("insta_on", false)) return

        val notif = sbn.notification ?: return
        val extras = notif.extras ?: return
        val title = extras.getCharSequence("android.title")?.toString()?.trim() ?: ""
        val text = extras.getCharSequence("android.text")?.toString()?.trim() ?: ""
        if (title.isBlank() || text.isBlank()) return

        val lowText = text.lowercase()
        if (lowText.contains("typing") || lowText.contains("sent a snap") || lowText.contains("opened")) return
        if (AutoReplyService.sentHistory.contains(lowText)) return

        val key = "$pkg:$title:$text"
        val now = System.currentTimeMillis()
        if (key == lastNotifKey && now - lastNotifTime < 10000) return
        lastNotifKey = key
        lastNotifTime = now

        val tag = if (pkg.contains("snap")) "Snap" else "Insta"
        val replyAction = notif.actions?.firstOrNull { act ->
            act.remoteInputs != null && act.remoteInputs.isNotEmpty()
        }

        if (replyAction != null) {
            scope.launch {
                val waitMs = (5500L..7500L).random()
                BrainEngine.addLog("🔔 [$tag] Notif ($title): $text (Replying in ${waitMs / 1000}s)")
                delay(waitMs)
                val aiReply = BrainEngine.askGroq(this@LoidNotificationService, title, text)
                if (aiReply.isNotEmpty()) {
                    try {
                        val intent = Intent()
                        val bundle = Bundle()
                        for (ri in replyAction.remoteInputs) {
                            bundle.putCharSequence(ri.resultKey, aiReply)
                        }
                        RemoteInput.addResultsToIntent(replyAction.remoteInputs, intent, bundle)
                        replyAction.actionIntent.send(this@LoidNotificationService, 0, intent)
                        AutoReplyService.markReplied(title, text, aiReply)
                        BrainEngine.addFeed(tag, title, text, aiReply)
                        BrainEngine.addLog("⚡ Direct Replied ($title): $aiReply")
                        cancelNotification(sbn.key)
                    } catch (e: Exception) {
                        openChatFromNotif(notif, tag, title)
                    }
                }
            }
        } else {
            openChatFromNotif(notif, tag, title)
        }
    }

    private fun openChatFromNotif(notif: Notification, tag: String, title: String) {
        try {
            BrainEngine.addLog("📲 [$tag] Opening chat for $title...")
            notif.contentIntent?.send()
        } catch (e: Exception) {
            BrainEngine.addLog("❌ Cannot open chat: ${e.message}")
        }
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
