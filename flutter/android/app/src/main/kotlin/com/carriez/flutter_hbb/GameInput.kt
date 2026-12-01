package com.carriez.flutter_hbb

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import io.flutter.plugin.common.MethodChannel

/** Owned by the outgoing session. Only reserved shortcuts use the accessibility filter. */
class GameShortcutService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { GameInput.foreground?.release() }
    override fun onDestroy() {
        GameInput.foreground?.release()
        super.onDestroy()
    }
    override fun onKeyEvent(event: KeyEvent): Boolean =
        GameInput.foreground?.shortcut(event) == true
}

class GameInput(
    private val activity: MainActivity,
    private val view: View,
    private val channel: MethodChannel
) {
    companion object {
        var foreground: GameInput? = null
            private set
    }

    private var session = false
    private var mouseSupported = false
    private var requested = false
    private var toggleKeyDown = false
    private var buttons = 0
    private val keys = mutableMapOf<Pair<Int, Int>, Int>()

    init {
        if (Build.VERSION.SDK_INT >= 26) {
            view.setOnCapturedPointerListener { _, e -> pointer(e) }
        }
        channel.setMethodCallHandler { call, result ->
            when (call.method) {
                "session" -> {
                    session = call.argument<Boolean>("active") == true
                    mouseSupported = call.argument<Boolean>("mouse") == true
                    focus(activity.hasWindowFocus())
                    result.success(null)
                }
                "toggle" -> { toggle(); result.success(null) }
                "settings" -> {
                    activity.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    result.success(null)
                }
                else -> result.notImplemented()
            }
        }
    }

    fun focus(focused: Boolean) {
        if (focused && session) foreground = this else {
            if (foreground === this) foreground = null
            release()
        }
    }

    fun release() {
        requested = false
        toggleKeyDown = false
        releaseButtons()
        keys.forEach { (key, scan) -> keyEvent(key.second, scan, false) }
        keys.clear()
        if (Build.VERSION.SDK_INT >= 26 && view.hasPointerCapture()) view.releasePointerCapture()
    }

    fun dispose() {
        session = false
        focus(false)
        channel.setMethodCallHandler(null)
        if (Build.VERSION.SDK_INT >= 26) view.setOnCapturedPointerListener(null)
    }

    private fun toggle() {
        if (foreground !== this || !activity.hasWindowFocus()) return
        if (Build.VERSION.SDK_INT < 26 || !mouseSupported) {
            Toast.makeText(activity, R.string.game_mouse_unsupported, Toast.LENGTH_SHORT).show()
            return
        }
        requested = !(requested || view.hasPointerCapture())
        if (requested) {
            view.requestFocus()
            view.requestPointerCapture()
            view.postDelayed({
                if (!view.hasPointerCapture()) requested = false
            }, 500)
        } else view.releasePointerCapture()
    }

    fun captureChanged(captured: Boolean) {
        requested = captured
        if (!captured) releaseButtons()
        channel.invokeMethod("captured", captured)
    }

    private fun releaseButtons() {
        if (buttons != 0) {
            buttons = 0
            channel.invokeMethod("buttons", 0)
        }
    }

    private fun pointer(e: MotionEvent): Boolean {
        if (!requested || foreground !== this || !activity.hasWindowFocus()) return false
        if (e.actionMasked == MotionEvent.ACTION_CANCEL) {
            releaseButtons()
            return true
        }
        if (e.actionMasked == MotionEvent.ACTION_MOVE || e.actionMasked == MotionEvent.ACTION_HOVER_MOVE) {
            val mouse = e.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)
            fun axis(index: Int, historical: Boolean, x: Boolean): Float {
                val axis = if (mouse) {
                    if (x) MotionEvent.AXIS_X else MotionEvent.AXIS_Y
                } else if (x) MotionEvent.AXIS_RELATIVE_X else MotionEvent.AXIS_RELATIVE_Y
                return if (historical) e.getHistoricalAxisValue(axis, index) else e.getAxisValue(axis)
            }
            var dx = axis(0, false, true)
            var dy = axis(0, false, false)
            for (i in 0 until e.historySize) {
                dx += axis(i, true, true)
                dy += axis(i, true, false)
            }
            if (dx != 0f || dy != 0f) channel.invokeMethod("move", listOf(dx.toDouble(), dy.toDouble()))
        }
        if (buttons != e.buttonState) {
            buttons = e.buttonState
            channel.invokeMethod("buttons", buttons)
        }
        if (e.actionMasked == MotionEvent.ACTION_SCROLL) {
            channel.invokeMethod("wheel", listOf(e.getAxisValue(MotionEvent.AXIS_HSCROLL).toDouble(),
                e.getAxisValue(MotionEvent.AXIS_VSCROLL).toDouble()))
        }
        return true
    }

    private fun keyEvent(code: Int, scan: Int, down: Boolean) {
        channel.invokeMethod("key", listOf(code, scan, down))
    }

    fun shortcut(e: KeyEvent): Boolean {
        if (foreground !== this || !activity.hasWindowFocus() ||
            e.flags and KeyEvent.FLAG_SOFT_KEYBOARD != 0 ||
            !e.isFromSource(InputDevice.SOURCE_KEYBOARD)) return false
        val down = e.action == KeyEvent.ACTION_DOWN
        if (!down && e.action != KeyEvent.ACTION_UP) return false
        val code = e.keyCode
        if (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (toggleKeyDown || (down && e.isCtrlPressed && e.isShiftPressed && !e.isAltPressed && !e.isMetaPressed)) {
                if (down && !toggleKeyDown && e.repeatCount == 0) toggle()
                toggleKeyDown = down
                return true
            }
        }
        val key = e.deviceId to code
        val meta = code == KeyEvent.KEYCODE_META_LEFT || code == KeyEvent.KEYCODE_META_RIGHT
        val alt = code == KeyEvent.KEYCODE_ALT_LEFT || code == KeyEvent.KEYCODE_ALT_RIGHT
        val chord = e.isMetaPressed || (e.isAltPressed && code == KeyEvent.KEYCODE_TAB)
        if (!meta && !alt && !chord && key !in keys) return false
        if (e.isSystem && !meta && code != KeyEvent.KEYCODE_TAB) return false
        if (down) {
            keys[key] = e.scanCode
            keyEvent(code, e.scanCode, true)
        } else {
            val scan = keys.remove(key) ?: return false
            keyEvent(code, scan, false)
        }
        return true
    }
}
