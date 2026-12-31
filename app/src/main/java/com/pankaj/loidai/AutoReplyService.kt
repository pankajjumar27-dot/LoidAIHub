package com.pankaj.loidai

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*

class AutoReplyService : AccessibilityService() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var lastRepliedText = ""
    private var lastTriggerTime = 0L
    private var lastListTapTime = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString() ?: event?.packageName?.toString() ?: return
        if (pkg != "com.snapchat.android" && pkg != "com.instagram.android") return

        val prefs = BrainEngine.getPrefs(this)
        if (pkg == "com.snapchat.android" && !prefs.getBoolean("snap_on", false)) return
        if (pkg == "com.instagram.android" && !prefs.getBoolean("insta_on", false)) return

        val now = System.currentTimeMillis()
        val inputNode = findEditText(root)

        // Agar Chat Box khula nahi hai (Chat List screen par hain), to Unread Chat ko khud open karein
        if (inputNode == null) {
            if (now - lastListTapTime > 5000) {
                val unreadNode = findUnreadChatRow(root)
                if (unreadNode != null) {
                    lastListTapTime = now
                    val clicked = unreadNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    if (!clicked) {
                        val rect = Rect()
                        unreadNode.getBoundsInScreen(rect)
                        tapAt(rect.exactCenterX(), rect.exactCenterY())
                    }
                    BrainEngine.addLog("📂 Auto-opened unread chat in ${if (pkg.contains("snap")) "Snap" else "Insta"}")
                }
            }
            return
        }

        if (now - lastTriggerTime < 8000) return

        val texts = mutableListOf<String>()
        collectTexts(root, texts)

        val ignore = setOf(
            "send a chat", "message...", "delivered", "opened", "received",
            "typing...", "camera", "chat", "snap", "today", "yesterday", "just now", "send"
        )
        val validMsgs = texts.filter { t ->
            val low = t.lowercase().trim()
            low.length > 1 && low !in ignore && !low.matches(Regex("^\\d{1,2}:\\d{2}.*"))
        }

        if (validMsgs.size < 2) return
        val sender = validMsgs.first()
        val lastMsg = validMsgs.last()
        if (lastMsg == lastRepliedText || lastMsg.equals(sender, ignoreCase = true)) return
        lastTriggerTime = now

        scope.launch {
            val tag = if (pkg.contains("snap")) "Snap" else "Insta"
            BrainEngine.addLog("📩 [$tag] $sender: $lastMsg")
            val reply = BrainEngine.askGroq(this@AutoReplyService, sender, lastMsg)
            if (reply.isNotEmpty()) {
                lastRepliedText = reply
                withContext(Dispatchers.Main) {
                    val freshRoot = rootInActiveWindow ?: root
                    val freshInput = findEditText(freshRoot) ?: inputNode
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, reply)
                    }
                    freshInput.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    delay(500)

                    // Layer 1: Send Button Click
                    val sendBtn = findSendButton(rootInActiveWindow ?: freshRoot)
                    var sent = sendBtn?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true

                    // Layer 2: IME Enter Action (API 30+)
                    if (!sent && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        sent = freshInput.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    }

                    // Layer 3: Gesture Tap
                    if (!sent) {
                        val rect = Rect()
                        if (sendBtn != null) {
                            sendBtn.getBoundsInScreen(rect)
                            tapAt(rect.exactCenterX(), rect.exactCenterY())
                        } else {
                            freshInput.getBoundsInScreen(rect)
                            val tapX = (rect.right + 45f).coerceAtMost(resources.displayMetrics.widthPixels - 30f)
                            tapAt(tapX, rect.exactCenterY())
                        }
                    }

                    BrainEngine.addFeed(tag, sender, lastMsg, reply)
                    BrainEngine.addLog("✅ Replied ($sender): $reply")
                }
            }
        }
    }

    private fun findUnreadChatRow(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        val txt = node.text?.toString()?.lowercase() ?: ""
        val desc = node.contentDescription?.toString()?.lowercase() ?: ""
        val isUnread = txt.contains("new chat") || txt.contains("received") ||
                desc.contains("new chat") || desc.contains("unread") || desc.contains("new message")
        if (isUnread) {
            var target: AccessibilityNodeInfo? = node
            while (target != null && !target.isClickable) {
                target = target.parent
            }
            return target ?: node
        }
        for (i in 0 until node.childCount) {
            findUnreadChatRow(node.getChild(i))?.let { return it }
        }
        return null
    }

    private fun tapAt(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun findEditText(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.className == "android.widget.EditText" && node.isEditable) return node
        for (i in 0 until node.childCount) findEditText(node.getChild(i))?.let { return it }
        return null
    }

    private fun findSendButton(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        val desc = node.contentDescription?.toString()?.lowercase() ?: ""
        val txt = node.text?.toString()?.lowercase() ?: ""
        val id = node.viewIdResourceName?.lowercase() ?: ""
        if (node.isClickable && (desc.contains("send") || txt == "send" || id.contains("send"))) return node
        for (i in 0 until node.childCount) findSendButton(node.getChild(i))?.let { return it }
        return null
    }

    private fun collectTexts(node: AccessibilityNodeInfo?, out: MutableList<String>) {
        if (node == null) return
        node.text?.toString()?.trim()?.let { if (it.isNotEmpty()) out.add(it) }
        for (i in 0 until node.childCount) collectTexts(node.getChild(i), out)
    }

    override fun onInterrupt() {}
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
