package app.neokit.input

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import app.neokit.link.LinkService

/**
 * Optional (user enables it in Android settings): receives hardware keys even while another app is in front.
 * Only keys that are mapped (or all keys in learn mode) are consumed; everything else passes through.
 */
class KeyAccessibilityService : AccessibilityService() {
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (LinkService.instance == null && KeyRouter.learnListener == null) return false
        return KeyRouter.handleKeyEvent(event)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}
