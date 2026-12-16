package com.qualityverifier.ui.capture

import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableFloatStateOf
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.qualityverifier.text.markdownToPlainText
import java.io.File

/**
 * Guided capture: the instruction sits on top of the live preview.
 *
 * This is the reason the app has its own camera rather than handing off to the system
 * one. In a shop the user is holding a phone in one hand, is being watched by the person
 * who built the furniture, and has been told to frame something specific — "the joint
 * where the stretcher meets the leg, filling the frame". Sending them to a camera app
 * that has forgotten the instruction means they come back with the wrong photo, and the
 * assessment is built on it.
 *
 * The instruction shown is simply the assistant's last message, because the protocol
 * asks for exactly one photo at a time. No extra prompt machinery, and nothing to drift
 * out of sync.
 */
@Composable
fun CaptureScreen(
    instruction: String?,
    reviewPhotoPath: String?,
    warning: String?,
    createFile: () -> File?,
    onCaptured: (File) -> Unit,
    onKeep: () -> Unit,
    onRetake: () -> Unit,
    onClose: () -> Unit,
    /** "Shot 3 of 6" while working through a plan; null for a one-off photo. */
    counter: String? = null,
    /** Offered only inside a plan, where skipping a shot is a recorded outcome. */
    skipLabel: String? = null,
    onSkip: (() -> Unit)? = null,
    /**
     * Shots already taken in this run, oldest first. Shown as a strip above the shutter
     * so each capture visibly lands — without a confirm step, which would cost a tap per
     * photo on a seven-shot plan.
     */
    takenPaths: List<String> = emptyList(),
    /**
     * Whether the caller is still processing the last photograph. The shutter and the
     * skip wait for it: the shutter's own busy state ends when the file is saved, and a
     * second shot or a skip taken during processing would overtake the first. False
     * leaves the screen as it was, for a caller that does not report it.
     */
    processing: Boolean = false,
    /**
     * Takes the photo by itself once the phone is held still (UI revamp, December 2026). The
     * shutter still works. False, the default, leaves the screen as it was (Kagua).
     */
    autoCapture: Boolean = false,
    /** Shown above the shutter while the phone is being held still. */
    holdStillLabel: String = "Hold still…",
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torchOn by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var bindError by remember { mutableStateOf<String?>(null) }

    fun takePhoto() {
        val capture = imageCapture ?: return
        if (busy || processing) return
        val file = createFile() ?: return
        busy = true
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(),
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(
                    output: ImageCapture.OutputFileResults,
                ) {
                    busy = false
                    onCaptured(file)
                }

                override fun onError(exception: ImageCaptureException) {
                    busy = false
                    runCatching { file.delete() }
                    bindError = "That photo could not be saved. Try again."
                }
            },
        )
    }

    // Hold-still capture: the accelerometer, only while the shutter could be pressed.
    var steady by remember { mutableFloatStateOf(0f) }
    val trigger = remember { SteadyTrigger() }
    // The listener outlives a recomposition; it always takes the photo with the current shot.
    val takeNow by rememberUpdatedState({ takePhoto() })
    val canAuto = autoCapture && imageCapture != null && !busy && !processing && reviewPhotoPath == null && bindError == null
    DisposableEffect(canAuto) {
        if (!canAuto) {
            steady = 0f
            return@DisposableEffect onDispose { }
        }
        val sensors = context.getSystemService(android.content.Context.SENSOR_SERVICE) as? android.hardware.SensorManager
        val accelerometer = sensors?.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER)
        if (sensors == null || accelerometer == null) return@DisposableEffect onDispose { }
        val listener = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(event: android.hardware.SensorEvent) {
                val v = event.values
                steady = trigger.onSample(event.timestamp / 1_000_000, v[0], v[1], v[2])
                if (steady >= 1f) {
                    trigger.fired()
                    steady = 0f
                    takeNow()
                }
            }
            override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) {}
        }
        sensors.registerListener(listener, accelerometer, android.hardware.SensorManager.SENSOR_DELAY_UI)
        onDispose { sensors.unregisterListener(listener) }
    }

    /*
     * The camera permission, asked for here rather than by each app.
     *
     * This module declares CAMERA in its manifest, and a declaration is not a grant —
     * Android requires a runtime request for it. Kagua happened to ask before opening
     * this screen; Fundi Bora did not, and CameraX bound without complaint and rendered
     * a black rectangle. No exception, no log line, nothing to alert on: the maker just
     * could not take a photograph.
     *
     * So the module that opens the camera is the module that makes sure it may, for the
     * same reason it is the module that declares the permission. An app asking first is
     * harmless — a granted permission re-checked is a no-op.
     */
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var refused by remember { mutableStateOf(false) }
    val askForCamera = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { allowed ->
        granted = allowed
        refused = !allowed
    }

    LaunchedEffect(Unit) {
        if (!granted) askForCamera.launch(Manifest.permission.CAMERA)
    }

    // Said plainly rather than left as a black rectangle. English here matches the bind
    // failure below, which is the existing precedent in this file; both want the copy
    // review that issue #20 covers.
    LaunchedEffect(refused) {
        if (refused) {
            bindError = "Fundi Bora needs permission to use the camera before it can " +
                "look at a piece. Allow it when asked, or turn it on in Settings."
        }
    }

    // Keyed on the permission, not on Unit: before it is granted there is nothing to
    // bind to, and binding once at first composition would leave the preview dead even
    // after the maker says yes.
    LaunchedEffect(granted) {
        if (!granted) return@LaunchedEffect
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                runCatching {
                    val provider = future.get()
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    val capture = ImageCapture.Builder()
                        // A shed is dim, but a buyer with a phone held over an upturned
                        // stool cannot hold still for a long exposure. Latency wins;
                        // the blur check below catches what that costs.
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build()
                    provider.unbindAll()
                    camera = provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        capture,
                    )
                    imageCapture = capture
                }.onFailure {
                    bindError = "This phone's camera could not be opened. " +
                        "You can still choose a photo from your gallery."
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    DisposableEffect(Unit) {
        onDispose { runCatching { camera?.cameraControl?.enableTorch(false) } }
    }

    Surface(color = Color.Black, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            if (reviewPhotoPath != null) {
                AsyncImage(
                    model = File(reviewPhotoPath),
                    contentDescription = "The photo you just took",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
            }

            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                TopBar(
                    instruction = instruction,
                    counter = counter,
                    showTorch = reviewPhotoPath == null && camera?.cameraInfo?.hasFlashUnit() == true,
                    torchOn = torchOn,
                    onToggleTorch = {
                        torchOn = !torchOn
                        runCatching { camera?.cameraControl?.enableTorch(torchOn) }
                    },
                    onClose = onClose,
                )

                Spacer(Modifier.weight(1f))

                bindError?.let { message ->
                    Notice(message, Modifier.padding(16.dp))
                }

                if (reviewPhotoPath != null) {
                    ReviewControls(warning = warning, onKeep = onKeep, onRetake = onRetake)
                } else if (bindError == null) {
                    if (takenPaths.isNotEmpty()) {
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(takenPaths) { path ->
                                AsyncImage(
                                    model = File(path),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(RoundedCornerShape(6.dp)),
                                )
                            }
                        }
                    }
                    onSkip?.let { skip ->
                        if (skipLabel != null) {
                            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                                OutlinedButton(
                                    onClick = skip,
                                    enabled = !processing,
                                    modifier = Modifier.align(Alignment.Center),
                                ) { Text(skipLabel, color = Color.White) }
                            }
                        }
                    }
                    if (steady > 0f) {
                        Text(
                            holdStillLabel,
                            color = Color.White,
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                    Shutter(
                        busy = busy || processing,
                        enabled = imageCapture != null,
                        progress = steady,
                        onClick = { takePhoto() },
                    )
                }
            }
        }
    }
}

@Composable
private fun TopBar(
    instruction: String?,
    counter: String?,
    showTorch: Boolean,
    torchOn: Boolean,
    onToggleTorch: () -> Unit,
    onClose: () -> Unit,
) {
    var truncated by remember { mutableStateOf(false) }
    Column {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.Close, contentDescription = "Close the camera", tint = Color.White)
            }
            counter?.let { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                )
            }
            Spacer(Modifier.weight(1f))
            if (showTorch) {
                IconButton(onClick = onToggleTorch) {
                    Icon(
                        imageVector = if (torchOn) Icons.Filled.FlashOn else Icons.Filled.FlashOff,
                        contentDescription = if (torchOn) "Turn the light off" else "Turn the light on",
                        tint = Color.White,
                    )
                }
            }
        }
        instruction?.takeIf { it.isNotBlank() }?.let { text ->
            var expanded by remember { mutableStateOf(false) }
            Surface(
                color = Color.Black.copy(alpha = 0.65f),
                contentColor = Color.White,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .clickable { expanded = !expanded },
            ) {
                // Tighter than the 14 dp it had (row 39): the box sits over the viewfinder,
                // and every row of padding is a row of the piece the maker cannot see.
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    // Clipped by whole lines, not by height. A fixed-height scrolling box
                    // sliced the last line through the middle of the glyphs, which reads
                    // as a broken screen rather than as more text below.
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = instructionMaxLines(expanded),
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { result -> truncated = result.hasVisualOverflow },
                    )
                    if (truncated || expanded) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (expanded) "Tap to shorten" else "Tap to read it all",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.75f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Shutter(busy: Boolean, enabled: Boolean, onClick: () -> Unit, progress: Float = 0f) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (busy) {
            CircularProgressIndicator(color = Color.White)
        } else {
            // The hold-still ring fills around the shutter as the phone is held still.
            if (progress > 0f) {
                CircularProgressIndicator(
                    progress = { progress },
                    color = Color.White,
                    strokeWidth = 4.dp,
                    modifier = Modifier.size(92.dp),
                )
            }
            // A single large target: this is pressed one-handed, often at arm's length
            // under a piece of furniture.
            Box(
                Modifier
                    .size(76.dp)
                    .clip(CircleShape)
                    .background(if (enabled) Color.White else Color.White.copy(alpha = 0.4f)),
            ) {
                IconButton(
                    onClick = onClick,
                    enabled = enabled,
                    modifier = Modifier.fillMaxSize(),
                ) {}
            }
        }
    }
}

@Composable
private fun ReviewControls(warning: String?, onKeep: () -> Unit, onRetake: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        warning?.let { Notice(it, Modifier.fillMaxWidth()) }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onRetake, modifier = Modifier.weight(1f).height(56.dp)) {
                Text("Take it again")
            }
            OutlinedButton(onClick = onKeep, modifier = Modifier.weight(1f).height(56.dp)) {
                Text("Use it anyway")
            }
        }
    }
}

@Composable
private fun Notice(message: String, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(14.dp),
        )
    }
}

/**
 * Two lines leaves the viewfinder clear (row 39; Nathan, 20 November 2026: four covered too
 * much of the piece); twelve fits any single shot direction. The prompt writes each photo
 * instruction so where to stand and what to frame fit in those two lines (row 42).
 */
private const val COLLAPSED_LINES = 2
private const val EXPANDED_LINES = 12

/** How many lines of the instruction show, tapped open or not. */
internal fun instructionMaxLines(expanded: Boolean): Int = if (expanded) EXPANDED_LINES else COLLAPSED_LINES

/**
 * The instruction to show over the preview: the assistant's own words, flattened,
 * because markdown emphasis is noise at a glance and the overlay has no room for it.
 */
fun captureInstruction(assistantText: String?): String? =
    assistantText?.takeIf { it.isNotBlank() }?.let { markdownToPlainText(it).trim() }
        ?.takeIf { it.isNotEmpty() }
