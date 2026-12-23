package com.seaflow.tv

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.seaflow.shared.protocol.AssistantState
import com.seaflow.shared.protocol.AssistantSyncSnapshot
import com.seaflow.shared.ui.GlassAssistantPanel
import com.seaflow.shared.ui.SeaflowTheme
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Optional floating glass assistant overlay for Android TV.
 * Shown ONLY while a paired session reports WAKE, LISTENING, PROCESSING, or SPEAKING,
 * and never blocks TV navigation (FLAG_NOT_FOCUSABLE / FLAG_NOT_TOUCHABLE).
 */
class TvAssistantOverlayService : Service(), LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private var windowManager: WindowManager? = null
    private var overlayView: ComposeView? = null

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            removeOverlay()
            stopSelf()
            return START_NOT_STICKY
        }
        val show = intent?.getBooleanExtra(EXTRA_SHOW, false) ?: false
        if (show) {
            showOverlay()
        } else {
            removeOverlay()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun showOverlay() {
        if (overlayView != null) return
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = 42
            y = 42
        }

        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@TvAssistantOverlayService)
            setViewTreeSavedStateRegistryOwner(this@TvAssistantOverlayService)
            setContent {
                val snap by latestSnapshot.collectAsState()
                SeaflowTheme {
                    GlassAssistantPanel(
                        snapshot = snap,
                        syncConnected = true,
                        compactOverlay = true,
                        modifier = Modifier.width(420.dp)
                    )
                }
            }
        }
        overlayView = view
        runCatching { windowManager?.addView(view, params) }
    }

    private fun removeOverlay() {
        overlayView?.let { v ->
            runCatching { windowManager?.removeView(v) }
        }
        overlayView = null
    }

    override fun onDestroy() {
        removeOverlay()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val EXTRA_SHOW = "show"
        private val latestSnapshot = MutableStateFlow(AssistantSyncSnapshot())

        fun update(context: Context, snapshot: AssistantSyncSnapshot) {
            latestSnapshot.value = snapshot
            if (!Settings.canDrawOverlays(context)) return
            val shouldShow = snapshot.state.isActiveOverlayState
            if (shouldShow || snapshot.state == AssistantState.STANDBY) {
                runCatching {
                    context.startService(
                        Intent(context, TvAssistantOverlayService::class.java)
                            .putExtra(EXTRA_SHOW, shouldShow)
                    )
                }
            }
        }

        fun hide(context: Context) {
            runCatching { context.stopService(Intent(context, TvAssistantOverlayService::class.java)) }
        }
    }
}
