package com.pankaj.loidai

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*

class AutoReplyService : AccessibilityService() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var lastRepliedText = ""
    private var lastTriggerTime = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg != "com.snapchat.android" && pkg != "com.instagram.android") return
        val prefs = BrainEngine.getPrefs(this)
        if (pkg == "com.snapchat.android" && !prefs.getBoolean("snap_on", false)) return
        if (pkg == "com.instagram.android" && !prefs.getBoolean("insta_on", false)) return

        val now = System.currentTimeMillis()
        if (now - lastTriggerTime < 8000) return

        val root = rootInActiveWindow ?: return
        val inputNode = findEditText(root) ?: return
        val texts = mutableListOf<String>()
        collectTexts(root, texts)

        val ignore = setOf("send a chat", "message...", "delivered", "opened", "received", "typing...", "camera", "chat", "snap", "today", "yesterday", "just now")
        val validMsgs = texts.filter { t ->
            val low = t.lowercase().trim()
            low.length > 1 && low !in ignore && !low.matches(Regex("^[0-9.:%bBkKmMgG+\\s-]+")) && !low.startsWith("new snap") && !low.startsWith("tap to")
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
                    val r1 = rootInActiveWindow ?: root
                    val box = findEditText(r1) ?: inputNode
                    box.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    box.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    delay(150)
                    val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, reply) }
                    box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    delay(500)
                    val r2 = rootInActiveWindow ?: r1
                    val btn = findSendButton(r2)
                    if (btn != null) btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    else box.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    BrainEngine.addLog("✅ Replied ($sender): $reply")
                }
            }
        }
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
        if (desc.contains("send") || txt == "send") {
            if (node.isClickable) return node
            var pNode = node.parent
            while (pNode != null) {
                if (pNode.isClickable) return pNode
                pNode = pNode.parent
            }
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
