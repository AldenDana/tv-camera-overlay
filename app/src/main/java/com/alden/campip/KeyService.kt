package com.alden.campip

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Listens to the remote. The chosen button:
 *   short press -> show / hide the camera
 *   long press  -> volume mode: Left/Right (or Down/Up) change the camera sound,
 *                  OK/Back or 4 s without a press closes it.
 * Every other key passes straight through to whatever app is on screen.
 */
class KeyService : AccessibilityService() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private var longFired = false
    private var swallowUpOf = 0

    private val longPress = Runnable {
        longFired = true
        volumeMode = true
        overlay { it.showVolume() }
    }

    override fun onServiceConnected() {
        prefs = Prefs(this)
        serviceInfo = serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        }
        instance = this
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onKeyEvent(e: KeyEvent): Boolean {
        val code = e.keyCode
        val down = e.action == KeyEvent.ACTION_DOWN

        // The other half of a key we already handled.
        if (!down && code == swallowUpOf) { swallowUpOf = 0; return true }

        // "Press the button you want to use" from the settings screen.
        learner?.let { cb ->
            if (down && e.repeatCount == 0) {
                learner = null
                if (code in RESERVED) {
                    main.post { cb(-code) } // negative = refused
                } else {
                    prefs.triggerKey = code
                    main.post { cb(code) }
                }
                swallowUpOf = code
                return true
            }
        }

        if (volumeMode && code != prefs.triggerKey) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (down) overlay { it.changeVolume(-10) }; return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP -> {
                    if (down) overlay { it.changeVolume(+10) }; return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BACK -> {
                    if (!down) overlay { it.hideVolumeNow() }; return true
                }
                else -> { volumeMode = false; overlay { it.hideVolumeNow() } }
            }
        }

        val trigger = prefs.triggerKey
        if (trigger != 0 && code == trigger) {
            if (down) {
                if (e.repeatCount == 0) {
                    longFired = false
                    main.postDelayed(longPress, LONG_PRESS_MS)
                }
            } else {
                main.removeCallbacks(longPress)
                if (!longFired) {
                    if (volumeMode) overlay { it.hideVolumeNow() } else overlay { it.toggle() }
                }
            }
            return true
        }
        return false
    }

    /** Run against the overlay service, starting it first if it is not running yet. */
    private fun overlay(block: (OverlayService) -> Unit) {
        val s = OverlayService.instance
        if (s != null) { block(s); return }
        OverlayService.send(this, null)
        main.postDelayed({ OverlayService.instance?.let(block) }, 500)
    }

    companion object {
        private const val LONG_PRESS_MS = 600L

        /** Buttons needed to move around the TV; never allowed as the camera button. */
        val RESERVED = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_POWER,
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE
        )

        @Volatile var instance: KeyService? = null
            private set

        @Volatile private var volumeMode = false

        /** Set by the settings screen; receives the learned key code (negative if refused). */
        @Volatile var learner: ((Int) -> Unit)? = null

        fun volumeModeEnded() { volumeMode = false }
    }
}
