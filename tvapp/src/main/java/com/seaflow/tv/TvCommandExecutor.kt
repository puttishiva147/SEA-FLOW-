package com.seaflow.tv

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import com.seaflow.shared.protocol.MediaAction
import com.seaflow.shared.protocol.TvAppInfo
import com.seaflow.shared.protocol.VolumeAction
import com.seaflow.shared.voice.VoiceCommandParser

/** Result of executing a real action on the Android TV. */
data class TvCommandResult(
    val ok: Boolean,
    val action: String,
    val detail: String
)

/**
 * Executes authenticated commands directly on Android TV using public Android APIs
 * (PackageManager, AudioManager, Intents) plus optional user-enabled AccessibilityService.
 */
class TvCommandExecutor(context: Context) {
    private val appContext = context.applicationContext
    private val pm: PackageManager = appContext.packageManager
    private val audio: AudioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    @Suppress("DEPRECATION")
    fun listInstalledApps(): List<TvAppInfo> {
        val byPackage = linkedMapOf<String, TvAppInfo>()
        fun collect(category: String, isLeanback: Boolean) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                pm.queryIntentActivities(intent, 0)
            }
            for (info in resolved) {
                val pkg = info.activityInfo?.packageName ?: continue
                if (pkg == appContext.packageName) continue
                val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg).trim()
                if (!byPackage.containsKey(pkg)) {
                    byPackage[pkg] = TvAppInfo(pkg, label.ifBlank { pkg }, isLeanback)
                }
            }
        }
        collect(Intent.CATEGORY_LEANBACK_LAUNCHER, isLeanback = true)
        collect(Intent.CATEGORY_LAUNCHER, isLeanback = false)
        return byPackage.values.sortedWith(
            compareByDescending<TvAppInfo> { it.isLeanback }.thenBy { it.label.lowercase() }
        )
    }

    fun launchApp(packageOrQuery: String, fallbackUrl: String? = null): TvCommandResult {
        val query = packageOrQuery.trim()
        if (query.isEmpty()) return TvCommandResult(false, "Launch app", "App name is empty.")

        // 1. Exact package launch
        val directIntent = pm.getLeanbackLaunchIntentForPackage(query)
            ?: pm.getLaunchIntentForPackage(query)
        if (directIntent != null) {
            return startActivitySafe(directIntent, "Launched $query")
        }

        // 2. Fuzzy match against installed TV apps
        val normalized = query.lowercase()
        val apps = listInstalledApps()
        val matched = apps.firstOrNull { it.label.equals(query, ignoreCase = true) }
            ?: apps.firstOrNull { it.label.lowercase().contains(normalized) }
            ?: apps.firstOrNull { it.packageName.lowercase().contains(normalized) }

        if (matched != null) {
            val intent = pm.getLeanbackLaunchIntentForPackage(matched.packageName)
                ?: pm.getLaunchIntentForPackage(matched.packageName)
            if (intent != null) {
                return startActivitySafe(intent, "Launched ${matched.label}")
            }
        }

        // 3. Fallback URL / deep link
        if (!fallbackUrl.isNullOrBlank()) {
            return launchUrl(fallbackUrl)
        }

        return TvCommandResult(false, "Launch app", "Could not find an installed TV app matching '$query'.")
    }

    fun launchUrl(rawUrl: String): TvCommandResult {
        val url = rawUrl.trim()
        if (!(url.startsWith("https://") || url.startsWith("http://") || url.startsWith("intent://"))) {
            return TvCommandResult(false, "Open link", "Only http, https, or intent links are allowed.")
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        return startActivitySafe(intent, "Opened $url")
    }

    fun adjustVolume(action: VolumeAction, levelPercent: Int? = null): TvCommandResult {
        return try {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            when (action) {
                VolumeAction.UP -> {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                    TvCommandResult(true, "Volume up", "Volume ${(cur * 100) / max}%")
                }
                VolumeAction.DOWN -> {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                    TvCommandResult(true, "Volume down", "Volume ${(cur * 100) / max}%")
                }
                VolumeAction.MUTE -> {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                    TvCommandResult(true, "Mute", "TV audio muted")
                }
                VolumeAction.UNMUTE -> {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                    TvCommandResult(true, "Unmute", "TV audio unmuted")
                }
                VolumeAction.SET -> {
                    val pct = (levelPercent ?: 50).coerceIn(0, 100)
                    val target = ((pct * max) / 100.0).toInt().coerceIn(0, max)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
                    TvCommandResult(true, "Set volume", "Volume set to $pct%")
                }
            }
        } catch (error: Exception) {
            TvCommandResult(false, "Volume", error.localizedMessage ?: "Audio control blocked by system.")
        }
    }

    fun mediaAction(action: MediaAction): TvCommandResult {
        val keyCode = when (action) {
            MediaAction.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaAction.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaAction.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            MediaAction.STOP -> KeyEvent.KEYCODE_MEDIA_STOP
            MediaAction.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaAction.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            MediaAction.REWIND -> KeyEvent.KEYCODE_MEDIA_REWIND
            MediaAction.FAST_FORWARD -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
        }
        return try {
            val now = SystemClock.uptimeMillis()
            audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            audio.dispatchMediaKeyEvent(KeyEvent(now, now + 10, KeyEvent.ACTION_UP, keyCode, 0))
            TvCommandResult(true, action.name.replace('_', ' '), "Dispatched media key")
        } catch (error: Exception) {
            TvCommandResult(false, action.name, error.localizedMessage ?: "Media key dispatch failed.")
        }
    }

    fun pressKey(keyCode: Int): TvCommandResult {
        val a11y = SeaflowAccessibilityService.instance
        return when (keyCode) {
            VoiceCommandParser.KEY_HOME -> {
                if (a11y != null && a11y.performHome()) {
                    TvCommandResult(true, "Home", "Navigated Home")
                } else {
                    startActivitySafe(
                        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                        "Navigated Home"
                    )
                }
            }
            VoiceCommandParser.KEY_BACK -> {
                if (a11y != null && a11y.performBack()) {
                    TvCommandResult(true, "Back", "Went back")
                } else {
                    TvCommandResult(
                        false,
                        "Back",
                        "Enable 'SEA FLOW TV Navigation' in Accessibility settings or connect Android TV Remote v2 for Back."
                    )
                }
            }
            VoiceCommandParser.KEY_DPAD_UP -> moveDpad(View.FOCUS_UP, "Up")
            VoiceCommandParser.KEY_DPAD_DOWN -> moveDpad(View.FOCUS_DOWN, "Down")
            VoiceCommandParser.KEY_DPAD_LEFT -> moveDpad(View.FOCUS_LEFT, "Left")
            VoiceCommandParser.KEY_DPAD_RIGHT -> moveDpad(View.FOCUS_RIGHT, "Right")
            VoiceCommandParser.KEY_DPAD_CENTER -> {
                if (a11y != null && a11y.clickFocused()) {
                    TvCommandResult(true, "Select", "Clicked focused item")
                } else {
                    TvCommandResult(
                        false,
                        "Select",
                        "Enable 'SEA FLOW TV Navigation' in Accessibility settings or use Android TV Remote v2 for Select."
                    )
                }
            }
            VoiceCommandParser.KEY_MENU -> {
                if (a11y != null && a11y.performRecents()) {
                    TvCommandResult(true, "Menu", "Opened recents/menu")
                } else {
                    TvCommandResult(false, "Menu", "Menu requires Accessibility helper or Android TV Remote v2.")
                }
            }
            VoiceCommandParser.KEY_SETTINGS -> startActivitySafe(Intent(Settings.ACTION_SETTINGS), "Opened TV Settings")
            VoiceCommandParser.KEY_VOLUME_UP -> adjustVolume(VolumeAction.UP)
            VoiceCommandParser.KEY_VOLUME_DOWN -> adjustVolume(VolumeAction.DOWN)
            VoiceCommandParser.KEY_VOLUME_MUTE -> adjustVolume(VolumeAction.MUTE)
            VoiceCommandParser.KEY_MEDIA_PLAY_PAUSE -> mediaAction(MediaAction.PLAY_PAUSE)
            VoiceCommandParser.KEY_TV_POWER -> TvCommandResult(
                false,
                "Power",
                "Power off is restricted to Android TV Remote v2 or HDMI-CEC on most TVs."
            )
            else -> TvCommandResult(false, "Key $keyCode", "Key requires Android TV Remote v2 channel.")
        }
    }

    fun typeText(text: String): TvCommandResult {
        val a11y = SeaflowAccessibilityService.instance
            ?: return TvCommandResult(
                false,
                "Text entry",
                "Enable 'SEA FLOW TV Navigation' in Accessibility settings or use Android TV Remote v2 to type text."
            )
        return if (a11y.setFocusedText(text)) {
            TvCommandResult(true, "Text entry", "Entered text on TV")
        } else {
            TvCommandResult(false, "Text entry", "No editable field is currently focused on TV.")
        }
    }

    private fun moveDpad(direction: Int, label: String): TvCommandResult {
        val a11y = SeaflowAccessibilityService.instance
            ?: return TvCommandResult(
                false,
                label,
                "Enable 'SEA FLOW TV Navigation' in Accessibility settings or use Android TV Remote v2 for D-pad."
            )
        return if (a11y.moveFocus(direction)) {
            TvCommandResult(true, label, "Moved focus $label")
        } else {
            TvCommandResult(false, label, "No focusable view in direction $label.")
        }
    }

    private fun startActivitySafe(intent: Intent, successLabel: String): TvCommandResult = try {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        appContext.startActivity(intent)
        TvCommandResult(true, successLabel, successLabel)
    } catch (error: Exception) {
        TvCommandResult(false, successLabel, error.localizedMessage ?: "Activity launch failed.")
    }
}
