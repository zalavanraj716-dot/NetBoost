package com.netboost.app

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

object ModeAutoClicker {
    @Volatile
    var pendingLabel: String? = null
    @Volatile
    var expiresAt: Long = 0L
    @Volatile
    var step: Int = 0 // 0=idle, 1=open spinner, 2=select item
    @Volatile
    var scrollAttempts: Int = 0

    fun arm(targetRadioInfoLabel: String) {
        pendingLabel = targetRadioInfoLabel
        expiresAt = System.currentTimeMillis() + 12_000L
        step = 1
        scrollAttempts = 0
    }

    fun clear() {
        pendingLabel = null
        expiresAt = 0L
        step = 0
        scrollAttempts = 0
    }

    fun isServiceEnabled(context: Context): Boolean {
        return try {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val target = ComponentName(context, NetworkModeAutoService::class.java).flattenToString()
            enabled.contains(target, ignoreCase = true) ||
                enabled.contains("${context.packageName}/.NetworkModeAutoService", ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }
}

class NetworkModeAutoService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var lastActionTime = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val target = ModeAutoClicker.pendingLabel ?: return
        if (System.currentTimeMillis() > ModeAutoClicker.expiresAt) {
            ModeAutoClicker.clear()
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastActionTime < 220L) return

        val roots = collectRoots()
        if (roots.isEmpty()) return

        if (ModeAutoClicker.step == 1) {
            for (root in roots) {
                val spinner = findPreferredNetworkSpinner(root)
                if (spinner != null) {
                    val currentText = extractNodeText(spinner)
                    if (currentText.equals(target, ignoreCase = true)) {
                        ModeAutoClicker.clear()
                        handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_BACK) }, 250L)
                        return
                    }
                    lastActionTime = now
                    if (clickNodeOrParent(spinner)) {
                        ModeAutoClicker.step = 2
                        ModeAutoClicker.scrollAttempts = 0
                        return
                    }
                }
            }
            // Spinner might be slightly below fold -> scroll down once
            if (ModeAutoClicker.scrollAttempts < 3) {
                for (root in roots) {
                    val scrollable = findScrollable(root)
                    if (scrollable != null) {
                        lastActionTime = now
                        ModeAutoClicker.scrollAttempts++
                        scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                        return
                    }
                }
            }
        } else if (ModeAutoClicker.step == 2) {
            for (root in roots) {
                val match = findExactTextNode(root, target)
                if (match != null) {
                    lastActionTime = now
                    if (clickNodeOrParent(match)) {
                        ModeAutoClicker.clear()
                        handler.postDelayed({ performGlobalAction(GLOBAL_ACTION_BACK) }, 450L)
                        return
                    }
                }
            }
            // Scroll popup dropdown list if target isn't visible yet
            if (ModeAutoClicker.scrollAttempts < 10) {
                for (root in roots) {
                    val listNode = findPopupList(root)
                    if (listNode != null) {
                        lastActionTime = now
                        ModeAutoClicker.scrollAttempts++
                        val dir = if (ModeAutoClicker.scrollAttempts <= 5) {
                            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        } else {
                            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        }
                        listNode.performAction(dir)
                        return
                    }
                }
            }
        }
    }

    override fun onInterrupt() {
        ModeAutoClicker.clear()
    }

    private fun collectRoots(): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        try {
            windows?.forEach { w -> w.root?.let { list.add(it) } }
        } catch (_: Exception) {
        }
        rootInActiveWindow?.let { if (!list.contains(it)) list.add(it) }
        return list
    }

    private fun findPreferredNetworkSpinner(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val spinners = mutableListOf<AccessibilityNodeInfo>()
        traverse(root) { node ->
            val cls = node.className?.toString() ?: ""
            if (cls.contains("Spinner", ignoreCase = true)) {
                spinners.add(node)
            }
        }
        if (spinners.isEmpty()) return null
        // Skip "Phone 0" / "Phone 1" index spinner; pick the network type spinner
        val matched = spinners.firstOrNull { sp ->
            val txt = extractNodeText(sp)
            !txt.startsWith("Phone", ignoreCase = true) && (
                txt.contains("NR", ignoreCase = true) ||
                    txt.contains("LTE", ignoreCase = true) ||
                    txt.contains("GSM", ignoreCase = true) ||
                    txt.contains("WCDMA", ignoreCase = true) ||
                    txt.contains("CDMA", ignoreCase = true) ||
                    txt.contains("Unknown", ignoreCase = true)
                )
        }
        return matched ?: if (spinners.size >= 2) spinners[1] else null
    }

    private fun findExactTextNode(root: AccessibilityNodeInfo, target: String): AccessibilityNodeInfo? {
        var found: AccessibilityNodeInfo? = null
        traverse(root) { node ->
            if (found != null) return@traverse
            val txt = node.text?.toString()?.trim() ?: return@traverse
            val cls = node.className?.toString() ?: ""
            if (txt.equals(target, ignoreCase = true) && !cls.contains("Spinner", ignoreCase = true)) {
                found = node
            }
        }
        return found
    }

    private fun findScrollable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var found: AccessibilityNodeInfo? = null
        traverse(root) { node ->
            if (found == null && node.isScrollable) found = node
        }
        return found
    }

    private fun findPopupList(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var found: AccessibilityNodeInfo? = null
        traverse(root) { node ->
            if (found != null) return@traverse
            val cls = node.className?.toString() ?: ""
            if (node.isScrollable && (cls.contains("ListView", ignoreCase = true) || cls.contains("RecyclerView", ignoreCase = true))) {
                found = node
            }
        }
        return found
    }

    private fun extractNodeText(node: AccessibilityNodeInfo): String {
        val direct = node.text?.toString()?.trim()
        if (!direct.isNullOrEmpty()) return direct
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val t = extractNodeText(child)
            if (t.isNotEmpty()) return t
        }
        return ""
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 4) {
            if (cur.isClickable) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = cur.parent
            depth++
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun traverse(node: AccessibilityNodeInfo, block: (AccessibilityNodeInfo) -> Unit) {
        block(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            traverse(child, block)
        }
    }
}
