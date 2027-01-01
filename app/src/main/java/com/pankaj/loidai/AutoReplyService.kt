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
        @Volatile var lastActionTime = 0L
        val sentHistory = java.util.Collections.synchronizedSet(mutableSetOf<String>())

        fun markReplied(sender: String, incoming: String, reply: String) {
            lastIncomingMsg = incoming.trim().lowercase()
            sentHistory.add(reply.trim().lowercase())
            if (sentHistory.size > 40) sentHistory.clear()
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

        if (isProcessing || now - lastActionTime < 6000) return

        val screenW = resources.displayMetrics.widthPixels
        val allTexts = mutableListOf<String>()
        val incomingTexts = mutableListOf<String>()
        collectChatTexts(root, screenW, allTexts, incomingTexts)

        val ignore = setOf(
            "send a chat", "message...", "delivered", "opened", "received",
            "typing...", "camera", "chat", "snap", "today", "yesterday",
            "just now", "send", "active now", "seen", "new chat", "double tap to"
        )

        val validAll = allTexts.filter { isRealText(it, ignore) }
        val validIncoming = incomingTexts.filter { isRealText(it, ignore) }

        if (validAll.isEmpty() || validIncoming.isEmpty()) return
        val sender = validAll.first().trim()

        val absoluteLast = validAll.last().trim()
        if (sentHistory.contains(absoluteLast.lowercase())) return

        val lastMsg = validIncoming.last().trim()
        val lowLast = lastMsg.lowercase()

        if (lowLast == lastIncomingMsg ||
            sentHistory.contains(lowLast) ||
            lastMsg.equals(sender, ignoreCase = true) ||
            lowLast.startsWith("double tap")) return

        isProcessing = true
        lastActionTime = now
        scope.launch {
            try {
                val tag = if (pkg.contains("snap")) "Snap" else "Insta"
                val thinkMs = (4500L..6000L).random()
                BrainEngine.addLog("📩 [$tag] $sender: $lastMsg (Thinking ${thinkMs / 1000}s...)")
                delay(thinkMs)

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
                        delay((1000L..1600L).random())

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

    private fun isRealText(t: String, ignore: Set<String>): Boolean {
        val low = t.lowercase().trim()
        return low.length > 1 &&
                low !in ignore &&
                !low.matches(Regex("^\\d{1,2}:\\d{2}.*")) &&
                !low.startsWith("active ") &&
                !low.startsWith("seen ") &&
                !low.startsWith("double tap")
    }

    private fun collectChatTexts(
        node: AccessibilityNodeInfo?,
        screenW: Int,
        allOut: MutableList<String>,
        incomingOut: MutableList<String>
    ) {
        if (node == null) return
        val txt = node.text?.toString()?.trim()
        if (!txt.isNullOrEmpty() && node.className != "android.widget.EditText") {
            allOut.add(txt)
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val isLeftBubble = rect.left < (screenW * 0.38f) && rect.right < (screenW * 0.82f) && rect.top > (screenW * 0.22f)
            if (isLeftBubble) {
                incomingOut.add(txt)
            }
        }
        for (i in 0 until node.childCount) {
            collectChatTexts(node.getChild(i), screenW, allOut, incomingOut)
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

    override fun onInterrupt() {}
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
