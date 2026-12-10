package pad.lan.bridge.ui

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import pad.lan.bridge.BridgeRuntime
import pad.lan.bridge.Screen
import pad.lan.bridge.input.PadTracker

/**
 * Android takes the controller Xbox button as Home before an app can see it.
 * This filter keeps that one gamepad key while a session is open.
 */
class GuideKeyService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (!isControllerGuide(event)) return false
        val runtime = BridgeRuntime.from(this)
        if (runtime.screen.value !is Screen.Live) return false
        runtime.onKey(event)
        return true
    }

    companion object {
        fun enabled(context: Context): Boolean {
            val expected = ComponentName(context, GuideKeyService::class.java).flattenToString()
            val setting = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            return setting.split(':').any { it.equals(expected, ignoreCase = true) }
        }

        fun openSettings(context: Context) {
            val component = ComponentName(context, GuideKeyService::class.java)
            val details = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS").apply {
                putExtra(Intent.EXTRA_COMPONENT_NAME, component.flattenToString())
            }
            try {
                context.startActivity(details)
            } catch (_: Exception) {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        private fun isControllerGuide(event: KeyEvent): Boolean {
            if (event.keyCode != KeyEvent.KEYCODE_HOME && event.keyCode != KeyEvent.KEYCODE_BUTTON_MODE) return false
            val device = event.device ?: return false
            return PadTracker.isGamepad(device)
        }
    }
}
