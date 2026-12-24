package com.seaflow.tv

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Optional, explicitly user-enabled AccessibilityService allowing a paired
 * SEA FLOW Phone to perform Back, Home, Select, Recents/Menu, and text entry.
 */
class SeaflowAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        onStateChanged?.invoke()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        onStateChanged?.invoke()
        super.onDestroy()
    }

    fun performBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun performHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    fun performRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    fun clickFocused(): Boolean {
        val focused = findFocusedNode() ?: return false
        return focused.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun setFocusedText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun moveFocus(direction: Int): Boolean {
        val focused = findFocusedNode() ?: return false
        val next = focused.focusSearch(direction) ?: return false
        return next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    }

    private fun findFocusedNode(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        return root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            ?: root
    }

    companion object {
        @Volatile
        var instance: SeaflowAccessibilityService? = null
            private set

        @Volatile
        var onStateChanged: (() -> Unit)? = null

        val isEnabled: Boolean
            get() = instance != null

        /** Checks both live bound instance AND Android system Settings.Secure. */
        fun isEnabledInSettings(context: Context): Boolean {
            if (instance != null) return true
            return runCatching {
                val enabled = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ).orEmpty()
                enabled.contains(context.packageName, ignoreCase = true) &&
                    enabled.contains("SeaflowAccessibilityService", ignoreCase = true)
            }.getOrDefault(false)
        }
    }
}
