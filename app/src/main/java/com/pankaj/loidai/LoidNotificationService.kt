package com.pankaj.loidai

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class LoidNotificationService : NotificationListenerService() {
    private var lastNotifTime = 0L
    private var lastNotifKey = ""

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (pkg != "com.snapchat.android" && pkg != "com.instagram.android") return

        val prefs = BrainEngine.getPrefs(this)
        if (pkg == "com.snapchat.android" && !prefs.getBoolean("snap_on", false)) return
        if (pkg == "com.instagram.android" && !prefs.getBoolean("insta_on", false)) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence("android.title")?.toString() ?: ""
        val text = extras.getCharSequence("android.text")?.toString() ?: ""
        val key = "$pkg:$title:$text"

        val now = System.currentTimeMillis()
        if (key == lastNotifKey && now - lastNotifTime < 8000) return
        if (text.isBlank() || text.lowercase().contains("typing")) return

        lastNotifKey = key
        lastNotifTime = now

        try {
            val tag = if (pkg.contains("snap")) "Snap" else "Insta"
            BrainEngine.addLog("🔔 [$tag] Notif from $title -> Opening chat...")
            sbn.notification?.contentIntent?.send()
        } catch (e: Exception) {
            BrainEngine.addLog("⚠️ Notif open failed: ${e.message}")
        }
    }
}
