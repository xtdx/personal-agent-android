package com.pagent.app.platform

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class WeChatAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        if (e.packageName?.toString() != "com.tencent.mm") return
        // 仅记录当前会话可见文本，供 agent 读取上下文；不做后台抓取
        lastWindowText = e.text?.joinToString(" ")?.take(300).orEmpty()
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** 在当前打开的聊天窗口写入并发送一条消息，返回是否成功。 */
    fun sendMessage(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val edit = findEditable(root) ?: return false
        val args = android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (!edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        val send = findSendButton(root) ?: return false
        send.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        return true
    }

    private fun findEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findEditable(child)?.let { return it }
        }
        return null
    }

    private fun findSendButton(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val label = node.text?.toString().orEmpty()
        if ((node.className?.toString()?.contains("Button") == true) && (label.contains("发送") || node.contentDescription?.toString()?.contains("发送") == true)) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findSendButton(child)?.let { return it }
        }
        return null
    }

    companion object {
        var instance: WeChatAccessibilityService? = null
            private set
        var lastWindowText: String = ""
            private set
    }
}
