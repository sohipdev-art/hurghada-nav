package com.hurghadanav.app.service

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Reads incoming order / customer chat notifications STRICTLY from Talabat, inDrive, and DiDi.
 * Every other app notification is ignored immediately without storing or inspecting its contents.
 */
class WorkAppNotificationListener : NotificationListenerService() {

    private var lastText = ""
    private var lastEmitMs = 0L

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn ?: return
        val pkg = n.packageName ?: return
        if (!OrderCaptureParser.isSupportedWorkPackage(pkg)) return

        val extras = n.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val combined = listOf(title, bigText.ifBlank { text })
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
        if (combined.length < 3) return

        val now = System.currentTimeMillis()
        if (combined == lastText && (now - lastEmitMs) < 10_000L) return

        val parsed = OrderCaptureParser.parseWorkAppText(pkg, combined) ?: return
        lastText = combined
        lastEmitMs = now
        OrderCaptureBus.events.tryEmit(parsed)
    }
}
