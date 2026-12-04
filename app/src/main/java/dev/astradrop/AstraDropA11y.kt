package dev.astradrop

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * Same as SolCube's SolCubeA11y: exists so the "NFC on / off" pill can use
 * TYPE_ACCESSIBILITY_OVERLAY, the one window type an app may draw ABOVE the status bar (an app
 * overlay sits under it, and the notification icons drew over the pill). It does not read window
 * content or react to events. It also keeps the listener for paired devices ([Knocker]) running
 * without a notification (Settings → Paired devices can wake AstraDrop). AstraDrop asks its engine to switch it on with Autopilot (some phones refuse; then Settings → Accessibility).
 */
class AstraDropA11y : AccessibilityService() {
    companion object {
        @Volatile var instance: AstraDropA11y? = null
    }

    override fun onServiceConnected() {
        instance = this
        // the wake listener for paired devices lives here when it's on: no notification needed
        KnockService.sync(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        KnockService.a11yGone(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) { instance = null; KnockService.a11yGone(this) }
        super.onDestroy()
    }
}
