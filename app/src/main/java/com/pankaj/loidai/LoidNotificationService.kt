package com.pankaj.loidai

import android.app.ActivityOptions
import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Build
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
        val lowTitle = title.lowercase()

        val ignoreWords = listOf(
            "typing", "sent a snap", "new snap", "opened", "delivered",
            "(edited)", "more new chats", "new messages", "is calling",
            "missed video", "missed audio", "reacted", "liked a message"
        )
        if (ignoreWords.any { lowText.contains(it) }) return
        if (lowTitle == "snapchat" || lowTitle == "instagram") return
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
                BrainEngine.addLog("🔔 [$tag] Notif ($title): $text (Direct Reply in ${waitMs / 1000}s)")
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
                        BrainEngine.addLog("⚠️ Direct reply failed, opening chat...")
                        openChatFromNotif(notif, pkg, tag, title)
                    }
                }
            }
        } else {
            openChatFromNotif(notif, pkg, tag, title)
        }
    }

    private fun openChatFromNotif(notif: Notification, pkg: String, tag: String, title: String) {
        try {
            BrainEngine.addLog("📲 [$tag] Auto-opening chat for $title...")
            val ci = notif.contentIntent
            if (ci != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val opts = ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(
                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                        )
                    ci.send(this, 0, null, null, null, null, opts.toBundle())
                } else {
                    ci.send()
                }
            } else {
                launchAppFallback(pkg, tag)
            }
        } catch (e: Exception) {
            BrainEngine.addLog("⚠️ Notif intent blocked, launching $tag app...")
            launchAppFallback(pkg, tag)
        }
    }

    private fun launchAppFallback(pkg: String, tag: String) {
        try {
            val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                startActivity(launchIntent)
            }
        } catch (e: Exception) {
            BrainEngine.addLog("❌ Cannot open $tag: ${e.message}")
        }
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
