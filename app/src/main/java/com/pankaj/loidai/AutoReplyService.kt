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
    companion object {
        @Volatile var lastIncomingMsg = ""
        @Volatile var lastSentReply = ""
        @Volatile var lastActionTime = 0L

        fun markReplied(sender: String, incoming: String, reply: String) {
            lastIncomingMsg = incoming.trim()
            lastSentReply = reply.trim()
            lastActionTime = System.currentTimeMillis()
        }
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var isProcessing = false
    private var lastListTapTime = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString() ?: return

        if (pkg != "com.snapchat.android" && pkg != "com.instagram.android") return
        if (event?.packageName?.toString() != pkg) return

        val prefs = BrainEngine.getPrefs(this)
        if (pkg == "com.snapchat.android" && !prefs.getBoolean("snap_on", false)) return
        if (pkg == "com.instagram.android" && !prefs.getBoolean("insta_on", false)) return

        val now = System.currentTimeMillis()
        val inputNode = findEditText(root)

        if (inputNode == null) {
            if (!isProcessing && now - lastListTapTime > 4500) {
                val unreadTarget = findUnreadChatTarget(root)
                if (unreadTarget != null) {
                    lastListTapTime = now
                    val rect = Rect()
                    unreadTarget.getBoundsInScreen(rect)
                    if (!unreadTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        tapAt(rect.exactCenterX(), rect.exactCenterY())
                    }
                    BrainEngine.addLog("📂 Auto-opening chat in ${if (pkg.contains("snap")) "Snap" else "Insta"}")
                }
            }
            return
        }

        if (isProcessing || now - lastActionTime < 7000) return

        val texts = mutableListOf<String>()
        collectTexts(root, texts)

        val ignore = setOf(
            "send a chat", "message...", "delivered", "opened", "received",
            "typing...", "camera", "chat", "snap", "today", "yesterday",
            "just now", "send", "active now", "seen", "new chat"
        )
        val validMsgs = texts.filter { t ->
            val low = t.lowercase().trim()
            low.length > 1 && low !in ignore && !low.matches(Regex("^\\d{1,2}:\\d{2}.*")) &&
                    !low.startsWith("active ") && !low.startsWith("seen ")
        }

        if (validMsgs.size < 2) return
        val sender = validMsgs.first().trim()
        val lastMsg = validMsgs.last().trim()

        if (lastMsg.equals(lastIncomingMsg, ignoreCase = true) ||
            lastMsg.equals(lastSentReply, ignoreCase = true) ||
            lastMsg.equals(sender, ignoreCase = true)) return

        isProcessing = true
        lastActionTime = now

        scope.launch {
            try {
                val tag = if (pkg.contains("snap")) "Snap" else "Insta"
                BrainEngine.addLog("📩 [$tag] $sender: $lastMsg")
                val reply = BrainEngine.askGroq(this@AutoReplyService, sender, lastMsg)
                if (reply.isNotEmpty()) {
                    markReplied(sender, lastMsg, reply)
                    withContext(Dispatchers.Main) {
                        val freshRoot = rootInActiveWindow
                        if (freshRoot?.packageName?.toString() != pkg) return@withContext
                        val freshInput = findEditText(freshRoot) ?: return@withContext

                        freshInput.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                        delay(150)
                        val args = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, reply)
                        }
                        freshInput.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                        delay(650)

                        val postRoot = rootInActiveWindow ?: freshRoot
                        val sendBtn = findSendButton(postRoot)
                        var sent = sendBtn?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true

                        if (!sent && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            sent = freshInput.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                        }

                        if (!sent) {
                            val rect = Rect()
                            if (sendBtn != null) {
                                sendBtn.getBoundsInScreen(rect)
                                tapAt(rect.exactCenterX(), rect.exactCenterY())
                            } else {
                                freshInput.getBoundsInScreen(rect)
                                val screenW = resources.displayMetrics.widthPixels.toFloat()
                                val tapX = (rect.right + 55f).coerceAtMost(screenW - 35f)
                                tapAt(tapX, rect.exactCenterY())
                            }
                        }

                        BrainEngine.addFeed(tag, sender, lastMsg, reply)
                        BrainEngine.addLog("✅ Replied ($sender): $reply")
                    }
                }
            } finally {
                delay(2000)
                isProcessing = false
            }
        }
    }

    private fun findUnreadChatTarget(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        val txt = node.text?.toString()?.lowercase()?.trim() ?: ""
        val desc = node.contentDescription?.toString()?.lowercase()?.trim() ?: ""
        val isUnread = txt.startsWith("new chat") || txt.startsWith("received") ||
                txt.contains("new message") || desc.contains("new chat") ||
                desc.contains("unread") || desc.contains("new message")
        if (isUnread) {
            var parent: AccessibilityNodeInfo? = node
            for (depth in 0..4) {
                if (parent == null) break
                if (parent.isClickable) return parent
                parent = parent.parent
            }
            return node
        }
        for (i in 0 until node.childCount) {
            findUnreadChatTarget(node.getChild(i))?.let { return it }
        }
        return null
    }

    private fun tapAt(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 70))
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
        if ((desc.contains("send") || txt == "send" || id.contains("send")) &&
            (node.isClickable || node.parent?.isClickable == true)) {
            return if (node.isClickable) node else node.parent
        }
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
