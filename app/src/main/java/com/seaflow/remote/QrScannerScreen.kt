package com.seaflow.remote

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.seaflow.shared.protocol.CompanionPairingProtocol
import com.seaflow.shared.protocol.QrCodeGenerator
import com.seaflow.shared.ui.GlassCard
import com.seaflow.shared.ui.SeaflowColors
import com.seaflow.shared.ui.TactileButton
import com.seaflow.shared.ui.rememberSeaflowHaptics
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Production Camera2 + multi-pass ZXing QR scanner engineered for TV displays:
 * - Lifecycle-aware open/close (ON_RESUME / ON_PAUSE)
 * - Aspect-correct preview transform (no stretching or sideways image)
 * - Best supported YUV_420_888 resolution near 1280x720
 * - Safe rowStride/pixelStride Y-plane extraction
 * - Working flashlight torch toggle & tap-to-focus trigger
 * - Duplicate-scan guard with automatic invalid-QR unlock + manual fallback
 */
@Composable
fun QrScannerScreen(
    onQrScanned: (String) -> Unit,
    onManualIpSubmit: (String) -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val haptics = rememberSeaflowHaptics()
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var invalidQrError by remember { mutableStateOf<String?>(null) }
    var torchOn by remember { mutableStateOf(false) }
    var hasTorch by remember { mutableStateOf(false) }
    var manualPayload by remember { mutableStateOf("") }
    var manualIp by remember { mutableStateOf("") }
    val scanningLocked = remember { AtomicBoolean(false) }
    val cameraHolder = remember { QrCameraController() }
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
        if (!granted) haptics.error()
    }

    fun handleCandidatePayload(raw: String, fromCamera: Boolean) {
        if (fromCamera && !scanningLocked.compareAndSet(false, true)) return
        val trimmed = raw.trim()
        try {
            CompanionPairingProtocol.decodeQrPayload(trimmed)
            invalidQrError = null
            haptics.success()
            onQrScanned(trimmed)
        } catch (err: Exception) {
            haptics.error()
            invalidQrError = err.localizedMessage ?: "Invalid SEA FLOW QR code."
            if (fromCamera) {
                // Unlock after brief pause so user can immediately scan the right QR.
                mainHandler.postDelayed({ scanningLocked.set(false) }, 1600L)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            "Scan TV QR Code",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = SeaflowColors.Charcoal
        )
        Text(
            "Point your camera at the QR code shown inside SEA FLOW TV. Keep phone and TV on the same Wi-Fi.",
            color = SeaflowColors.Slate,
            style = MaterialTheme.typography.bodyMedium
        )

        if (!hasPermission) {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Camera permission is required to scan the TV pairing QR code.",
                        color = SeaflowColors.Charcoal,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    TactileButton(
                        text = "Allow Camera Access",
                        accent = SeaflowColors.Teal,
                        haptics = haptics,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { launcher.launch(Manifest.permission.CAMERA) }
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(320.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color.Black)
                    .clickable {
                        haptics.tick()
                        cameraHolder.triggerFocus()
                    }
            ) {
                QrCameraPreview(
                    context = context,
                    holder = cameraHolder,
                    onTorchAvailable = { hasTorch = it },
                    onDecoded = { code -> handleCandidatePayload(code, fromCamera = true) },
                    onError = { err -> cameraError = err }
                )

                // Architectural reticle + animated teal scan beam
                ScannerOverlay()

                // Torch button
                if (hasTorch) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp)
                            .clickable {
                                torchOn = !torchOn
                                haptics.tick()
                                cameraHolder.setTorch(torchOn)
                            },
                        shape = RoundedCornerShape(999.dp),
                        color = if (torchOn) SeaflowColors.Amber else Color(0xCC111827)
                    ) {
                        Text(
                            text = if (torchOn) "Flash ON" else "Flash",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }

                // Bottom status pill inside viewfinder
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(12.dp),
                    shape = RoundedCornerShape(999.dp),
                    color = when {
                        invalidQrError != null || cameraError != null -> SeaflowColors.Coral
                        else -> Color(0xD9111827)
                    }
                ) {
                    Text(
                        text = invalidQrError ?: cameraError ?: "Hold steady · Tap preview to focus",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                    )
                }
            }

            if (invalidQrError != null) {
                TactileButton(
                    text = "Scan Again",
                    filled = false,
                    accent = SeaflowColors.Teal,
                    haptics = haptics,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        invalidQrError = null
                        scanningLocked.set(false)
                    }
                )
            }
        }

        // Manual IP fallback
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("MANUAL IP CONNECTION", color = SeaflowColors.Teal, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Text(
                    "Enter the IP address shown on your SEA FLOW TV screen if camera scanning isn't convenient.",
                    color = SeaflowColors.Muted,
                    style = MaterialTheme.typography.bodySmall
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = manualIp,
                        onValueChange = { manualIp = it.trim().take(64) },
                        modifier = Modifier.weight(1f),
                        label = { Text("TV IP (e.g. 192.168.1.25)") },
                        singleLine = true
                    )
                    TactileButton(
                        text = "Pair",
                        enabled = manualIp.isNotBlank() && manualIp.none(Char::isWhitespace),
                        accent = SeaflowColors.Charcoal,
                        haptics = haptics,
                        onClick = { onManualIpSubmit(manualIp.trim()) }
                    )
                }
            }
        }

        // Manual QR payload paste fallback
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("PASTE PAIRING PAYLOAD", color = SeaflowColors.Slate, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = manualPayload,
                    onValueChange = { manualPayload = it; invalidQrError = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("seaflow://pair?...") },
                    singleLine = true
                )
                TactileButton(
                    text = "Connect Using Payload",
                    enabled = manualPayload.isNotBlank(),
                    filled = false,
                    accent = SeaflowColors.Charcoal,
                    haptics = haptics,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { handleCandidatePayload(manualPayload, fromCamera = false) }
                )
            }
        }

        TactileButton(
            text = "Cancel",
            filled = false,
            accent = SeaflowColors.Slate,
            haptics = haptics,
            modifier = Modifier.fillMaxWidth(),
            onClick = onCancel
        )
    }
}

@Composable
private fun ScannerOverlay() {
    val transition = rememberInfiniteTransition(label = "qr_laser")
    val lineFraction by transition.animateFloat(
        initialValue = 0.12f,
        targetValue = 0.88f,
        animationSpec = infiniteRepeatable(
            tween(1800, easing = FastOutSlowInEasing),
            RepeatMode.Reverse
        ),
        label = "scan_line"
    )
    Canvas(modifier = Modifier.fillMaxSize()) {
        val boxSize = size.minDimension * 0.64f
        val left = (size.width - boxSize) / 2f
        val top = (size.height - boxSize) / 2f
        val right = left + boxSize
        val bottom = top + boxSize
        val corner = 26f
        val stroke = 5f
        val color = Color.White

        // Corner brackets
        drawLine(color, Offset(left, top), Offset(left + corner, top), stroke, StrokeCap.Round)
        drawLine(color, Offset(left, top), Offset(left, top + corner), stroke, StrokeCap.Round)
        drawLine(color, Offset(right, top), Offset(right - corner, top), stroke, StrokeCap.Round)
        drawLine(color, Offset(right, top), Offset(right, top + corner), stroke, StrokeCap.Round)
        drawLine(color, Offset(left, bottom), Offset(left + corner, bottom), stroke, StrokeCap.Round)
        drawLine(color, Offset(left, bottom), Offset(left, bottom - corner), stroke, StrokeCap.Round)
        drawLine(color, Offset(right, bottom), Offset(right - corner, bottom), stroke, StrokeCap.Round)
        drawLine(color, Offset(right, bottom), Offset(right, bottom - corner), stroke, StrokeCap.Round)

        // Sweeping teal laser line
        val y = top + boxSize * lineFraction
        drawLine(
            color = Color(0xFF28C3DE),
            start = Offset(left + 10f, y),
            end = Offset(right - 10f, y),
            strokeWidth = 3.5f,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun QrCameraPreview(
    context: Context,
    holder: QrCameraController,
    onTorchAvailable: (Boolean) -> Unit,
    onDecoded: (String) -> Unit,
    onError: (String) -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    val tv = textureViewRef
                    if (tv != null && tv.isAvailable) {
                        holder.open(context, tv, onTorchAvailable, { text ->
                            mainHandler.post { onDecoded(text) }
                        }, { err ->
                            mainHandler.post { onError(err) }
                        })
                    }
                }
                Lifecycle.Event.ON_PAUSE -> holder.close()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            holder.close()
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            TextureView(ctx).apply {
                textureViewRef = this
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        holder.open(context, this@apply, onTorchAvailable, { text ->
                            mainHandler.post { onDecoded(text) }
                        }, { err ->
                            mainHandler.post { onError(err) }
                        })
                    }

                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
                        holder.configureTransform(this@apply, width, height)
                    }

                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        holder.close()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
        }
    )
}

private class QrCameraController {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewBuilder: CaptureRequest.Builder? = null
    private var previewSize: Size = Size(1280, 720)
    private var torchEnabled: Boolean = false
    private var torchSupported: Boolean = false
    private var previewSurface: Surface? = null

    @SuppressLint("MissingPermission")
    fun open(
        context: Context,
        textureView: TextureView,
        onTorchAvailable: (Boolean) -> Unit,
        onDecoded: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        close()
        val surfaceTexture = textureView.surfaceTexture ?: return
        val bgThread = HandlerThread("seaflow-qr-cam").apply { start() }
        val bgHandler = Handler(bgThread.looper)
        thread = bgThread
        handler = bgHandler

        try {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull() ?: run {
                onError("No camera available on this phone.")
                return
            }

            val chars = manager.getCameraCharacteristics(cameraId)
            torchSupported = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            onTorchAvailable(torchSupported)

            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
            val chosen = pickOptimalSize(yuvSizes, targetW = 1280, targetH = 720)
            previewSize = chosen

            surfaceTexture.setDefaultBufferSize(chosen.width, chosen.height)
            configureTransform(textureView, textureView.width, textureView.height)
            val pSurface = Surface(surfaceTexture)
            previewSurface = pSurface

            val reader = ImageReader.newInstance(chosen.width, chosen.height, ImageFormat.YUV_420_888, 2)
            imageReader = reader
            var lastDecodeMs = 0L
            reader.setOnImageAvailableListener({ ir ->
                val image = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val now = System.currentTimeMillis()
                    if (now - lastDecodeMs < 180L) return@setOnImageAvailableListener
                    lastDecodeMs = now
                    val yBytes = extractYPlane(image)
                    val decoded = QrCodeGenerator.decodeFromYPlane(yBytes, image.width, image.height)
                    if (!decoded.isNullOrBlank()) {
                        onDecoded(decoded)
                    }
                } catch (_: Exception) {
                    // Skip malformed frame safely
                } finally {
                    image.close()
                }
            }, bgHandler)

            val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toSet().orEmpty()
            val preferredAf = when {
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE in afModes ->
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO in afModes ->
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                CaptureRequest.CONTROL_AF_MODE_AUTO in afModes ->
                    CaptureRequest.CONTROL_AF_MODE_AUTO
                else -> null
            }

            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(dev: CameraDevice) {
                    camera = dev
                    @Suppress("DEPRECATION")
                    runCatching {
                        dev.createCaptureSession(
                            listOf(pSurface, reader.surface),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(s: CameraCaptureSession) {
                                    session = s
                                    val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                        addTarget(pSurface)
                                        addTarget(reader.surface)
                                        if (preferredAf != null) set(CaptureRequest.CONTROL_AF_MODE, preferredAf)
                                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                        if (torchSupported && torchEnabled) {
                                            set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                                        }
                                    }
                                    previewBuilder = req
                                    runCatching { s.setRepeatingRequest(req.build(), null, bgHandler) }
                                }

                                override fun onConfigureFailed(s: CameraCaptureSession) {
                                    onError("Camera session failed. Try restarting scanner.")
                                }
                            },
                            bgHandler
                        )
                    }.onFailure { onError(it.localizedMessage ?: "Camera error.") }
                }

                override fun onDisconnected(dev: CameraDevice) {
                    dev.close()
                }

                override fun onError(dev: CameraDevice, error: Int) {
                    dev.close()
                    onError("Camera error ($error). Close other camera apps and retry.")
                }
            }, bgHandler)
        } catch (error: Exception) {
            onError(error.localizedMessage ?: "Could not open camera.")
        }
    }

    fun setTorch(enabled: Boolean) {
        torchEnabled = enabled
        val builder = previewBuilder ?: return
        val s = session ?: return
        val h = handler ?: return
        if (!torchSupported) return
        runCatching {
            builder.set(
                CaptureRequest.FLASH_MODE,
                if (enabled) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
            )
            s.setRepeatingRequest(builder.build(), null, h)
        }
    }

    fun triggerFocus() {
        val builder = previewBuilder ?: return
        val s = session ?: return
        val h = handler ?: return
        runCatching {
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            s.capture(builder.build(), null, h)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            s.setRepeatingRequest(builder.build(), null, h)
        }
    }

    fun configureTransform(textureView: TextureView, viewWidth: Int, viewHeight: Int) {
        if (viewWidth <= 0 || viewHeight <= 0) return
        val matrix = Matrix()
        val viewRect = RectF(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat())
        val bufferRect = RectF(0f, 0f, previewSize.height.toFloat(), previewSize.width.toFloat())
        val centerX = viewRect.centerX()
        val centerY = viewRect.centerY()
        bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY())
        matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
        val scale = maxOf(
            viewHeight.toFloat() / previewSize.height.toFloat(),
            viewWidth.toFloat() / previewSize.width.toFloat()
        )
        matrix.postScale(scale, scale, centerX, centerY)
        @Suppress("DEPRECATION")
        val rotation = (textureView.context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
            ?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        when (rotation) {
            Surface.ROTATION_90 -> matrix.postRotate(270f, centerX, centerY)
            Surface.ROTATION_270 -> matrix.postRotate(90f, centerX, centerY)
            Surface.ROTATION_180 -> matrix.postRotate(180f, centerX, centerY)
        }
        textureView.setTransform(matrix)
    }

    private fun extractYPlane(image: android.media.Image): ByteArray {
        val plane = image.planes[0]
        val buf = plane.buffer.duplicate()
        buf.rewind()
        val w = image.width
        val h = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val out = ByteArray(w * h)
        if (pixelStride == 1 && rowStride == w) {
            buf.get(out, 0, minOf(out.size, buf.remaining()))
            return out
        }
        val rowBytes = ByteArray(rowStride)
        for (y in 0 until h) {
            val remaining = buf.remaining()
            if (remaining <= 0) break
            val readLen = minOf(rowStride, remaining)
            buf.get(rowBytes, 0, readLen)
            val dstOffset = y * w
            if (pixelStride == 1) {
                System.arraycopy(rowBytes, 0, out, dstOffset, minOf(w, readLen))
            } else {
                var x = 0
                var srcIdx = 0
                while (x < w && srcIdx < readLen) {
                    out[dstOffset + x] = rowBytes[srcIdx]
                    x++
                    srcIdx += pixelStride
                }
            }
        }
        return out
    }

    private fun pickOptimalSize(choices: List<Size>, targetW: Int, targetH: Int): Size {
        if (choices.isEmpty()) return Size(targetW, targetH)
        return choices
            .filter { it.width in 640..1920 && it.height in 480..1080 }
            .minByOrNull { abs(it.width - targetW) + abs(it.height - targetH) }
            ?: choices.minByOrNull { abs(it.width - targetW) + abs(it.height - targetH) }
            ?: Size(640, 480)
    }

    fun close() {
        runCatching { session?.close() }
        session = null
        previewBuilder = null
        runCatching { camera?.close() }
        camera = null
        runCatching { previewSurface?.release() }
        previewSurface = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { thread?.quitSafely() }
        thread = null
        handler = null
    }
}
