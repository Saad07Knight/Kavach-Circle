package com.kavachcircle.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager

/**
 * Protection against fake overlays and automated taps on the screens where one tap moves money:
 * the pause screen's "Continue" and a guardian's "Approve". See [TapRule] for the decision.
 */
object TouchGuard {

    /** Hides other apps' floating windows while [a] is in front (Android 12+). */
    fun hideOverlays(a: Activity) {
        if (Build.VERSION.SDK_INT >= 31) {
            try { a.window.setHideOverlayWindows(true) } catch (e: Exception) { }
        }
    }

    /** Wraps [onClick] so it only runs for a real, unobscured tap on [v]. */
    @SuppressLint("ClickableViewAccessibility")
    fun protect(v: View, onClick: () -> Unit) {
        v.filterTouchesWhenObscured = true
        if (Build.VERSION.SDK_INT >= 34) v.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        var lastTouch = -1L
        var obscured = false
        v.setOnTouchListener { _, e ->
            val flags = e.flags
            val hidden = (flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED) != 0 ||
                (Build.VERSION.SDK_INT >= 29 && (flags and MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0)
            if (e.actionMasked == MotionEvent.ACTION_DOWN) obscured = hidden
            if (hidden) obscured = true
            if (e.actionMasked == MotionEvent.ACTION_UP && !obscured) lastTouch = SystemClock.uptimeMillis()
            obscured // consume the gesture, so no click, if anything covered the screen during it
        }
        v.setOnClickListener {
            val since = if (lastTouch < 0) null else SystemClock.uptimeMillis() - lastTouch
            lastTouch = -1L
            if (TapRule.accept(false, since, Build.VERSION.SDK_INT, screenReaderOn(v.context))) onClick()
        }
    }

    private fun screenReaderOn(c: Context): Boolean = try {
        (c.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager).isTouchExplorationEnabled
    } catch (e: Exception) { false }
}
