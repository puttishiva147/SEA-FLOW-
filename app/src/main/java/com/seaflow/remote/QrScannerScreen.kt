package com.seaflow.remote

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.seaflow.shared.protocol.QrCodeGenerator
import com.seaflow.shared.ui.SeaflowColors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Offline Camera2 QR scanner using ZXing core (no Play Services dependency),
 * with clean permission flow and manual QR payload paste fallback.
 */
@Composable
fun QrScannerScreen(
    onQrScanned: (String) -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var manualPayload by remember { mutableStateOf("") }
    val delivered = remember { AtomicBoolean(false) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Scan TV Pairing QR", style = MaterialTheme.typography.headlineMedium, color = SeaflowColors.TextPrimary)
        Text(
            "Point your phone camera at the QR code shown inside the SEA FLOW TV app.",
            color = SeaflowColors.TextMuted,
            style = MaterialTheme.typography.bodyMedium
        )

        if (!hasPermission) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = SeaflowColors.OceanSurface,
                border = BorderStroke(1.dp, SeaflowColors.GlassBorder)
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Camera permission is needed to scan the TV QR code.", color = SeaflowColors.TextPrimary)
                    Button(
                        onClick = { launcher.launch(Manifest.permission.CAMERA) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Allow Camera")
                    }
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(300.dp)
                    .clip(RoundedCornerShape(20.dp))
            ) {
                Camera2QrPreview(
                    context = context,
                    onDecoded = { code ->
                        if (delivered.compareAndSet(false, true)) {
                            onQrScanned(code)
                        }
                    },
                    onError = { msg -> cameraError = msg }
                )
                Surface(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
                    shape = RoundedCornerShape(999.dp),
                    color = SeaflowColors.GlassSurface,
                    border = BorderStroke(1.dp, SeaflowColors.Aqua.copy(alpha = 0.6f))
                ) {
                    Text(
                        text = cameraError ?: "Align QR code inside frame",
                        color = if (cameraError != null) SeaflowColors.Error else SeaflowColors.AquaSoft,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(18.dp),
            color = SeaflowColors.OceanSurface
        ) {
            Column(
                Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Paste pairing QR payload (fallback)", color = SeaflowColors.TextMuted, style = MaterialTheme.typography.labelMedium)
                TextField(
                    value = manualPayload,
                    onValueChange = { manualPayload = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("seaflow://pair?...") },
                    singleLine = true
                )
                OutlinedButton(
                    onClick = {
                        if (manualPayload.isNotBlank()) onQrScanned(manualPayload.trim())
                    },
                    enabled = manualPayload.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Use Pairing Payload")
                }
            }
        }

        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
            Text("Back")
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun Camera2QrPreview(
    context: Context,
    onDecoded: (String) -> Unit,
    onError: (String) -> Unit
) {
    val holder = remember { CameraHolder() }
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

    DisposableEffect(Unit) {
        onDispose { holder.close() }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        holder.open(context, texture, { text ->
                            mainHandler.post { onDecoded(text) }
                        }, { err ->
                            mainHandler.post { onError(err) }
                        })
                    }

                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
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

private class CameraHolder {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null

    @SuppressLint("MissingPermission")
    fun open(
        context: Context,
        texture: SurfaceTexture,
        onDecoded: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        close()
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
                onError("No camera available on this device.")
                return
            }

            val reader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
            imageReader = reader
            var lastDecodeMs = 0L
            reader.setOnImageAvailableListener({ ir ->
                val image = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val now = System.currentTimeMillis()
                    if (now - lastDecodeMs < 220L) return@setOnImageAvailableListener
                    lastDecodeMs = now
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val rowStride = plane.rowStride
                    val w = image.width
                    val h = image.height
                    val yBytes = ByteArray(w * h)
                    if (rowStride == w) {
                        buffer.get(yBytes)
                    } else {
                        val row = ByteArray(rowStride)
                        for (r in 0 until h) {
                            buffer.get(row, 0, minOf(rowStride, buffer.remaining()))
                            System.arraycopy(row, 0, yBytes, r * w, w)
                        }
                    }
                    val decoded = QrCodeGenerator.decodeFromYPlane(yBytes, w, h)
                    if (!decoded.isNullOrBlank()) {
                        onDecoded(decoded)
                    }
                } finally {
                    image.close()
                }
            }, bgHandler)

            texture.setDefaultBufferSize(640, 480)
            val previewSurface = Surface(texture)

            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(dev: CameraDevice) {
                    camera = dev
                    @Suppress("DEPRECATION")
                    runCatching {
                        dev.createCaptureSession(
                            listOf(previewSurface, reader.surface),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(s: CameraCaptureSession) {
                                    session = s
                                    val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                        addTarget(previewSurface)
                                        addTarget(reader.surface)
                                        set(
                                            CaptureRequest.CONTROL_AF_MODE,
                                            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                                        )
                                    }
                                    runCatching { s.setRepeatingRequest(req.build(), null, bgHandler) }
                                }

                                override fun onConfigureFailed(s: CameraCaptureSession) {
                                    onError("Camera preview configuration failed.")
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
                    onError("Camera error code $error.")
                }
            }, bgHandler)
        } catch (error: Exception) {
            onError(error.localizedMessage ?: "Could not open camera.")
        }
    }

    fun close() {
        runCatching { session?.close() }
        session = null
        runCatching { camera?.close() }
        camera = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { thread?.quitSafely() }
        thread = null
        handler = null
    }
}
