package com.seaflow.tv

import android.Manifest
import android.app.SearchManager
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
import androidx.core.content.ContextCompat
import com.seaflow.shared.protocol.MediaAction
import com.seaflow.shared.protocol.TvAppInfo
import com.seaflow.shared.protocol.TvCapabilities
import com.seaflow.shared.protocol.VolumeAction
import com.seaflow.shared.voice.VoiceCommandParser
import java.net.URLEncoder

/** Honest result of executing a real command on Android TV. */
data class TvCommandResult(
    val ok: Boolean,
    val action: String,
    val detail: String
)

/**
 * Executes authenticated commands directly on Android TV using real platform APIs:
 * PackageManager, AudioManager, Search/View Intents, and optional AccessibilityService.
 * Never fakes success when Android or the TV manufacturer restricts an action.
 */
class TvCommandExecutor(context: Context) {
    private val appContext = context.applicationContext
    private val pm: PackageManager = appContext.packageManager
    private val audio: AudioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun currentCapabilities(): TvCapabilities {
        val a11y = SeaflowAccessibilityService.isEnabledInSettings(appContext)
        val overlay = Settings.canDrawOverlays(appContext)
        val mic = ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        return TvCapabilities(
            navigation = a11y,
            back = a11y,
            home = true,
            volume = true,
            media = true,
            apps = true,
            textInput = a11y,
            channels = false, // Requires TV Input / HDMI-CEC / ATV Remote v2 channel keys
            power = false,    // Restricted by Android TV OS to ATV Remote v2 / HDMI-CEC
            overlayAllowed = overlay,
            accessibilityEnabled = a11y,
            micPermission = mic
        )
    }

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

        // 2. Match against actually installed TV apps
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

        // 3. Fallback URL only if caller explicitly supplied one
        if (!fallbackUrl.isNullOrBlank()) {
            return launchUrl(fallbackUrl)
        }

        return TvCommandResult(false, "Launch app", "No installed TV app matches '$query'.")
    }

    fun launchUrl(rawUrl: String): TvCommandResult {
        val url = rawUrl.trim()
        if (!(url.startsWith("https://") || url.startsWith("http://") || url.startsWith("intent://"))) {
            return TvCommandResult(false, "Open link", "Only http, https, or intent links are allowed.")
        }
        return startActivitySafe(Intent(Intent.ACTION_VIEW, Uri.parse(url)), "Opened $url")
    }

    fun search(query: String): TvCommandResult {
        val clean = query.trim()
        if (clean.isEmpty()) return TvCommandResult(false, "Search", "Search query is empty.")
        val searchIntent = Intent(Intent.ACTION_SEARCH).apply {
            putExtra(SearchManager.QUERY, clean)
        }
        if (searchIntent.resolveActivity(pm) != null) {
            return startActivitySafe(searchIntent, "Searching TV for '$clean'")
        }
        val webSearch = "https://www.google.com/search?q=" + URLEncoder.encode(clean, "UTF-8")
        return launchUrl(webSearch)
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
            TvCommandResult(false, "Volume", error.localizedMessage ?: "Audio control restricted by TV.")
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
            TvCommandResult(true, action.name.replace('_', ' '), "Sent ${action.name.replace('_', ' ').lowercase()} key")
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
                        "Unsupported without Accessibility enabled on TV or Android TV Remote v2."
                    )
                }
            }
            VoiceCommandParser.KEY_DPAD_UP -> moveDpad(View.FOCUS_UP, "Up")
            VoiceCommandParser.KEY_DPAD_DOWN -> moveDpad(View.FOCUS_DOWN, "Down")
            VoiceCommandParser.KEY_DPAD_LEFT -> moveDpad(View.FOCUS_LEFT, "Left")
            VoiceCommandParser.KEY_DPAD_RIGHT -> moveDpad(View.FOCUS_RIGHT, "Right")
            VoiceCommandParser.KEY_DPAD_CENTER -> {
                if (a11y != null && a11y.clickFocused()) {
                    TvCommandResult(true, "Select", "Selected focused item")
                } else {
                    TvCommandResult(
                        false,
                        "Select",
                        "Enable 'SEA FLOW TV Navigation' in TV Accessibility settings or pair Android TV Remote v2."
                    )
                }
            }
            VoiceCommandParser.KEY_MENU -> {
                if (a11y != null && a11y.performRecents()) {
                    TvCommandResult(true, "Menu", "Opened recents")
                } else {
                    TvCommandResult(false, "Menu", "Menu requires TV Accessibility or Android TV Remote v2.")
                }
            }
            VoiceCommandParser.KEY_CHANNEL_UP, VoiceCommandParser.KEY_CHANNEL_DOWN -> {
                TvCommandResult(
                    false,
                    if (keyCode == VoiceCommandParser.KEY_CHANNEL_UP) "Channel +" else "Channel −",
                    "Channel tuning requires Android TV Remote v2 or a live TV tuner app."
                )
            }
            VoiceCommandParser.KEY_SETTINGS -> startActivitySafe(Intent(Settings.ACTION_SETTINGS), "Opened TV Settings")
            VoiceCommandParser.KEY_VOLUME_UP -> adjustVolume(VolumeAction.UP)
            VoiceCommandParser.KEY_VOLUME_DOWN -> adjustVolume(VolumeAction.DOWN)
            VoiceCommandParser.KEY_VOLUME_MUTE -> adjustVolume(VolumeAction.MUTE)
            VoiceCommandParser.KEY_MEDIA_PLAY_PAUSE -> mediaAction(MediaAction.PLAY_PAUSE)
            VoiceCommandParser.KEY_TV_POWER -> TvCommandResult(
                false,
                "Power",
                "Power control is restricted to Android TV Remote v2 or HDMI-CEC."
            )
            else -> TvCommandResult(false, "Key $keyCode", "Not supported via companion channel.")
        }
    }

    fun typeText(text: String): TvCommandResult {
        val a11y = SeaflowAccessibilityService.instance
            ?: return TvCommandResult(
                false,
                "Text input",
                "Enable 'SEA FLOW TV Navigation' in TV Accessibility settings or pair Android TV Remote v2."
            )
        return if (a11y.setFocusedText(text)) {
            TvCommandResult(true, "Text input", "Typed text on TV")
        } else {
            TvCommandResult(false, "Text input", "Focus an editable text field on the TV first.")
        }
    }

    private fun moveDpad(direction: Int, label: String): TvCommandResult {
        val a11y = SeaflowAccessibilityService.instance
            ?: return TvCommandResult(
                false,
                label,
                "Enable 'SEA FLOW TV Navigation' in TV Accessibility settings or pair Android TV Remote v2."
            )
        return if (a11y.moveFocus(direction)) {
            TvCommandResult(true, label, "Moved focus $label")
        } else {
            TvCommandResult(false, label, "No focusable item in direction $label.")
        }
    }

    private fun startActivitySafe(intent: Intent, successLabel: String): TvCommandResult = try {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        appContext.startActivity(intent)
        val balHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !Settings.canDrawOverlays(appContext)) {
            " (grant Overlay on TV if background launch is blocked)"
        } else ""
        TvCommandResult(true, successLabel, "$successLabel$balHint")
    } catch (error: Exception) {
        TvCommandResult(false, successLabel, error.localizedMessage ?: "Launch failed on TV.")
    }
}
