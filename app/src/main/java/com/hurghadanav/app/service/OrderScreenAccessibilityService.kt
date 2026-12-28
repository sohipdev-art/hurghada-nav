package com.hurghadanav.app.service

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Fallback reader when Talabat / inDrive / DiDi shows an address or customer chat message
 * inside the app without posting a notification.
 * Strictly scoped via order_accessibility_config.xml AND runtime package check, with 1800ms debounce.
 */
class OrderScreenAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var pendingPkg: String = ""
    private var lastEmittedSignature: String = ""
    private var lastEmitMs: Long = 0L

    private val scanRunnable = Runnable {
        val pkg = pendingPkg
        if (!OrderCaptureParser.isSupportedWorkPackage(pkg)) return@Runnable
        val root = try { rootInActiveWindow } catch (_: Exception) { null } ?: return@Runnable
        val chunks = ArrayList<String>(24)
        try {
            collectText(root, chunks, depth = 0, limit = 120)
        } finally {
            try { root.recycle() } catch (_: Exception) {}
        }
        if (chunks.isEmpty()) return@Runnable

        val now = System.currentTimeMillis()
        for (line in chunks) {
            val event = OrderCaptureParser.parseWorkAppText(pkg, line) ?: continue
            val sig = "${event.sourceApp}|${event.extractedUrl.orEmpty()}|${event.extractedLandmark.orEmpty()}"
            if (sig == lastEmittedSignature && (now - lastEmitMs) < 15_000L) continue
            lastEmittedSignature = sig
            lastEmitMs = now
            OrderCaptureBus.events.tryEmit(event)
            break
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (!OrderCaptureParser.isSupportedWorkPackage(pkg)) return
        pendingPkg = pkg
        handler.removeCallbacks(scanRunnable)
        handler.postDelayed(scanRunnable, 1800L)
    }

    private fun collectText(node: AccessibilityNodeInfo?, out: MutableList<String>, depth: Int, limit: Int) {
        if (node == null || depth > 12 || out.size >= limit) return
        val txt = node.text?.toString()?.trim()
        if (!txt.isNullOrEmpty() && txt.length in 5..240) {
            out.add(txt)
        }
        val childCount = node.childCount
        for (i in 0 until childCount) {
            if (out.size >= limit) break
            val child = try { node.getChild(i) } catch (_: Exception) { null } ?: continue
            try {
                collectText(child, out, depth + 1, limit)
            } finally {
                try { child.recycle() } catch (_: Exception) {}
            }
        }
    }

    override fun onInterrupt() {
        handler.removeCallbacks(scanRunnable)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
