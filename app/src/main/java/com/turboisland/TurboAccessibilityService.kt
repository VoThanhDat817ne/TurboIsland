package com.turboisland

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat

class TurboAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: TurboAccessibilityService? = null
            private set

        val isConnected: Boolean
            get() = instance != null

        fun performTap(x: Float, y: Float, durationMs: Long = 35L): Boolean {
            val svc = instance ?: return false
            if (x < 0f || y < 0f) return false
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(15L, 300L))
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            return svc.dispatchGesture(gesture, null, null)
        }
    }

    private var lastAutoLaunchedPkg: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName || pkg == "com.android.systemui" || pkg == "android") return

        if (!Prefs.isAutoLaunch(this)) return
        val games = Prefs.getConfiguredGamePackages(this)
        if (games.isEmpty()) return

        if (pkg in games) {
            if (!IslandService.isRunning && Settings.canDrawOverlays(this)) {
                lastAutoLaunchedPkg = pkg
                runCatching {
                    ContextCompat.startForegroundService(this, Intent(this, IslandService::class.java))
                }
            }
        } else if (lastAutoLaunchedPkg != null && isLauncherPackage(pkg)) {
            lastAutoLaunchedPkg = null
            if (IslandService.isRunning) {
                stopService(Intent(this, IslandService::class.java))
            }
        }
    }

    private fun isLauncherPackage(pkg: String): Boolean {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = packageManager.resolveActivity(homeIntent, 0)
        return resolved?.activityInfo?.packageName == pkg
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        instance = null
    }
}
