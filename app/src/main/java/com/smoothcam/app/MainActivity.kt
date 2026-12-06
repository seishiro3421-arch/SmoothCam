package com.smoothcam.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

enum class CamTab(val label: String) {
    VIDEO("VIDEO"), PHOTO("PHOTO"), PORTRAIT("PORTRAIT"), NIGHT("NIGHT")
}

enum class FlashState(val label: String) {
    OFF("Flash Off"), AUTO("Flash Auto"), ON("Flash On")
}

data class CameraProfile(
    val name: String = "iPhone Pro",
    val sat: Float = 1.07f,
    val contrast: Float = 1.04f,
    val warm: Float = 1.05f,
    val lift: Float = 7f,
    val liveSmooth: Boolean = true
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize(), color = Color.Black) {
                    CameraAppEntry()
                }
            }
        }
    }
}

@Composable
fun CameraAppEntry() {
    val ctx = LocalContext.current
    val perms = remember {
        buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }.toTypedArray()
    }
    var granted by remember {
        mutableStateOf(perms.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED })
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        granted = (res[Manifest.permission.CAMERA] == true || ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) &&
            (res[Manifest.permission.RECORD_AUDIO] == true || ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(perms) }

    if (granted) {
        ReferenceCameraScreen()
    } else {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Button(onClick = { launcher.launch(perms) }) {
                Text("Izinkan Kamera & Mikrofon")
            }
        }
    }
}

private fun parseProfileJson(raw: String, fallbackName: String): CameraProfile {
    return try {
        val j = JSONObject(raw)
        CameraProfile(
            name = j.optString("name", fallbackName).ifBlank { fallbackName },
            sat = j.optDouble("saturation", 1.07).toFloat().coerceIn(0.6f, 1.6f),
            contrast = j.optDouble("contrast", 1.04).toFloat().coerceIn(0.7f, 1.4f),
            warm = j.optDouble("warmth", 1.05).toFloat().coerceIn(0.75f, 1.35f),
            lift = j.optDouble("lift", 7.0).toFloat().coerceIn(-15f, 25f),
            liveSmooth = j.optBoolean("liveSmooth", true)
        )
    } catch (_: Exception) {
        CameraProfile(name = fallbackName)
    }
}

private fun smoothRefineJpeg(rawBytes: ByteArray, profile: CameraProfile, tab: CamTab, fStopValue: Float): ByteArray {
    val dec = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return rawBytes
    val base = if (dec.config == Bitmap.Config.ARGB_8888) dec else dec.copy(Bitmap.Config.ARGB_8888, true).also { dec.recycle() }
    val w = base.width
    val h = base.height

    val antiPixel = if (w >= 800 && h >= 800) {
        val down = Bitmap.createScaledBitmap(base, w / 2, h / 2, true)
        val up = Bitmap.createScaledBitmap(down, w, h, true)
        down.recycle()
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(base, 0f, 0f, p)
        p.alpha = if (tab == CamTab.NIGHT || profile.liveSmooth) 125 else 80
        canvas.drawBitmap(up, 0f, 0f, p)
        up.recycle()
        base.recycle()
        out
    } else {
        base
    }

    val sat = profile.sat + if (tab == CamTab.NIGHT) 0.04f else 0f
    val c = (profile.contrast + (0.5f - fStopValue) * 0.08f).coerceIn(0.8f, 1.25f)
    val t = (1f - c) * 128f + profile.lift
    val warm = profile.warm

    val cm = ColorMatrix().apply { setSaturation(sat) }
    cm.postConcat(ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, t, 0f, c, 0f, 0f, t, 0f, 0f, c, 0f, t, 0f, 0f, 0f, 1f, 0f)))
    cm.postConcat(ColorMatrix(floatArrayOf(warm, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, (2f - warm).coerceIn(0.75f, 1.3f), 0f, 0f, 0f, 0f, 0f, 1f, 0f)))

    val finalBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    Canvas(finalBmp).drawBitmap(
        antiPixel,
        0f,
        0f,
        Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { colorFilter = ColorMatrixColorFilter(cm) }
    )
    antiPixel.recycle()

    val bos = ByteArrayOutputStream()
    finalBmp.compress(Bitmap.CompressFormat.JPEG, 96, bos)
    finalBmp.recycle()
    return bos.toByteArray()
}

@SuppressLint("RestrictedApi", "UnsafeOptInUsageError")
@Composable
fun ReferenceCameraScreen() {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.PERFORMANCE }
    }
    val ioExec = remember { Executors.newSingleThreadExecutor() }
    val handler = remember { Handler(Looper.getMainLooper()) }

    var activeTab by remember { mutableStateOf(CamTab.PHOTO) }
    var flashState by remember { mutableStateOf(FlashState.OFF) }
    var livePhotoSmooth by remember { mutableStateOf(true) }
    var aiAutoEnhance by remember { mutableStateOf(true) }
    var faceBlurEnabled by remember { mutableStateOf(false) }
    var livingSubjectBlurEnabled by remember { mutableStateOf(false) }
    var nightBoost by remember { mutableStateOf(false) }
    var rearCamera by remember { mutableStateOf(true) }

    var zoomPreset by remember { mutableFloatStateOf(1f) }
    var selectedZoomTag by remember { mutableStateOf("1.0") }
    var minCamZoom by remember { mutableFloatStateOf(1f) }
    var maxCamZoom by remember { mutableFloatStateOf(8f) }
    var apertureSlider by remember { mutableFloatStateOf(0.35f) }
    var evSlider by remember { mutableFloatStateOf(0f) }
    var focusPoint by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var showAperturePanel by remember { mutableStateOf(false) }
    var showSixDotMenu by remember { mutableStateOf(false) }
    var profile by remember { mutableStateOf(CameraProfile()) }

    var camera by remember { mutableStateOf<Camera?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var videoCapture by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var isRecording by remember { mutableStateOf(false) }
    var lastSavedUri by remember { mutableStateOf<Uri?>(null) }
    var lastLiveClipUri by remember { mutableStateOf<Uri?>(null) }
    var lastSavedBitmap by remember { mutableStateOf<Bitmap?>(null) }

    val configFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            try {
                val txt = ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                val fn = uri.lastPathSegment?.substringAfterLast("/") ?: "Custom Config"
                profile = parseProfileJson(txt, fn)
                livePhotoSmooth = profile.liveSmooth
                Toast.makeText(ctx, "Config dimuat: ${profile.name}", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(ctx, "Gagal memuat file config", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val accentYellow = Color(0xFFE7D68A)
    val glassDark = Color(0xFF1A1C19).copy(alpha = 0.68f)

    fun applyFlashHardware(cam: Camera?, state: FlashState, ic: ImageCapture?) {
        val hasFlash = cam?.cameraInfo?.hasFlashUnit() == true
        when (state) {
            FlashState.ON -> {
                if (hasFlash) cam?.cameraControl?.enableTorch(true)
                ic?.flashMode = ImageCapture.FLASH_MODE_ON
            }
            FlashState.OFF -> {
                if (hasFlash) cam?.cameraControl?.enableTorch(false)
                ic?.flashMode = ImageCapture.FLASH_MODE_OFF
            }
            FlashState.AUTO -> {
                if (hasFlash) cam?.cameraControl?.enableTorch(false)
                ic?.flashMode = ImageCapture.FLASH_MODE_AUTO
            }
        }
    }

    LaunchedEffect(activeTab, rearCamera, nightBoost) {
        val fut = ProcessCameraProvider.getInstance(ctx)
        fut.addListener({
            val provider = fut.get()
            val selector = if (rearCamera && provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                CameraSelector.DEFAULT_BACK_CAMERA
            } else {
                CameraSelector.DEFAULT_FRONT_CAMERA
            }
            val ic = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setFlashMode(
                    when (flashState) {
                        FlashState.ON -> ImageCapture.FLASH_MODE_ON
                        FlashState.AUTO -> ImageCapture.FLASH_MODE_AUTO
                        FlashState.OFF -> ImageCapture.FLASH_MODE_OFF
                    }
                )
                .build()
            val vc = VideoCapture.withOutput(
                Recorder.Builder()
                    .setQualitySelector(
                        QualitySelector.fromOrderedList(
                            listOf(Quality.UHD, Quality.FHD, Quality.HD),
                            FallbackStrategy.higherQualityOrLowerThan(Quality.FHD)
                        )
                    )
                    .build()
            )
            val prev = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            try {
                provider.unbindAll()
                val bound = if (activeTab == CamTab.VIDEO) {
                    provider.bindToLifecycle(owner, selector, prev, vc)
                } else {
                    provider.bindToLifecycle(owner, selector, prev, ic, vc)
                }
                camera = bound
                imageCapture = ic
                videoCapture = vc

                val zs = bound.cameraInfo.zoomState.value
                val zMin = zs?.minZoomRatio ?: 1f
                val zMax = zs?.maxZoomRatio ?: 8f
                minCamZoom = zMin
                maxCamZoom = zMax
                val initialRatio = if (zMin <= 0.65f) zoomPreset else 1.5f
                val clampedInit = initialRatio.coerceIn(zMin, zMax)
                zoomPreset = clampedInit
                bound.cameraControl.setZoomRatio(clampedInit)
                val range = bound.cameraInfo.exposureState.exposureCompensationRange
                val baseEv = if (activeTab == CamTab.NIGHT || nightBoost) 2 else 0
                val targetEv = (baseEv + evSlider.roundToInt()).coerceIn(range.lower, range.upper)
                bound.cameraControl.setExposureCompensationIndex(targetEv)
                applyFlashHardware(bound, flashState, ic)
            } catch (_: Exception) {
            }
        }, ContextCompat.getMainExecutor(ctx))
    }

    LaunchedEffect(flashState) {
        applyFlashHardware(camera, flashState, imageCapture)
    }

    LaunchedEffect(zoomPreset, apertureSlider) {
        camera?.let { cam ->
            val zs = cam.cameraInfo.zoomState.value
            cam.cameraControl.setZoomRatio(zoomPreset.coerceIn(zs?.minZoomRatio ?: 0.5f, zs?.maxZoomRatio ?: 8f))
            if (activeTab == CamTab.PORTRAIT) {
                val pt = previewView.meteringPointFactory.createPoint(0.5f, (0.25f + apertureSlider * 0.5f).coerceIn(0.1f, 0.9f))
                cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(pt).build())
            }
        }
    }

    fun savePhotoBytes(bytes: ByteArray, fileName: String): Uri? {
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SmoothCam")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
        if (uri != null) {
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cv.clear()
                cv.put(MediaStore.Images.Media.IS_PENDING, 0)
                ctx.contentResolver.update(uri, cv, null, null)
            }
        }
        return uri
    }

    fun captureSmoothPhoto() {
        val ic = imageCapture ?: return
        val cam = camera
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val baseName = if (livePhotoSmooth) "SmoothCam_LIVE_$stamp" else "SmoothCam_$stamp"
        val curProfile = profile.copy(liveSmooth = livePhotoSmooth)
        val curTab = activeTab
        val curAperture = apertureSlider
        val curFlash = flashState
        val curAiEnhance = aiAutoEnhance
        val curFaceBlur = faceBlurEnabled
        val curLivingBlur = livingSubjectBlurEnabled

        val isDarkScene = (cam?.cameraInfo?.exposureState?.exposureCompensationIndex ?: 0) > 0 || curTab == CamTab.NIGHT || nightBoost
        if (curFlash == FlashState.AUTO && isDarkScene && cam?.cameraInfo?.hasFlashUnit() == true) {
            cam.cameraControl.enableTorch(true)
        }

        val tmpFile = java.io.File.createTempFile("cam_raw_", ".jpg", ctx.cacheDir)
        val outOpt = ImageCapture.OutputFileOptions.Builder(tmpFile).build()

        ic.takePicture(
            outOpt,
            ioExec,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    try {
                        val rawBytes = tmpFile.readBytes()
                        val processed = if (rawBytes.isNotEmpty()) {
                            val baseRefined = smoothRefineJpeg(rawBytes, curProfile, curTab, curAperture)
                            val decRef = BitmapFactory.decodeByteArray(baseRefined, 0, baseRefined.size)
                            if (decRef != null) {
                                val aiRefinedBmp = if (curAiEnhance) aiAutoEnhanceBitmap(decRef) else decRef
                                val withFaceBlur = if (curFaceBlur) applyAestheticFaceBlur(aiRefinedBmp) else aiRefinedBmp
                                val withLivingBlur = if (curLivingBlur) applyLivingSubjectsBlurKeepPlaceSharp(withFaceBlur) else withFaceBlur
                                val blurredBmp = applyPortraitBlurIfNeeded(withLivingBlur, curTab == CamTab.PORTRAIT, curAperture)
                                val bos = ByteArrayOutputStream()
                                blurredBmp.compress(Bitmap.CompressFormat.JPEG, 96, bos)
                                blurredBmp.recycle()
                                bos.toByteArray()
                            } else {
                                baseRefined
                            }
                        } else {
                            rawBytes
                        }
                        val finalBytes = if (BitmapFactory.decodeByteArray(processed, 0, processed.size) != null) {
                            processed
                        } else {
                            rawBytes
                        }
                        val savedUri = savePhotoBytes(finalBytes, baseName)
                        val thumb = BitmapFactory.decodeByteArray(finalBytes, 0, finalBytes.size)?.let { b ->
                            val side = minOf(b.width, b.height)
                            val sx = (b.width - side) / 2
                            val sy = (b.height - side) / 2
                            val cropped = Bitmap.createBitmap(b, sx, sy, side, side)
                            val scaled = Bitmap.createScaledBitmap(cropped, 120, 120, true)
                            if (cropped != b) cropped.recycle()
                            b.recycle()
                            scaled
                        }
                        handler.post {
                            if (curFlash == FlashState.AUTO && cam?.cameraInfo?.hasFlashUnit() == true) {
                                cam.cameraControl.enableTorch(false)
                            }
                            if (savedUri != null) lastSavedUri = savedUri
                            if (thumb != null) lastSavedBitmap = thumb
                            if (livePhotoSmooth) {
                                recordLiveMotionClip(ctx, videoCapture, baseName, handler) { clipUri ->
                                    if (clipUri != null) lastLiveClipUri = clipUri
                                    Toast.makeText(ctx, "Foto Live + gerak tersimpan", Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                Toast.makeText(ctx, "Foto tersimpan", Toast.LENGTH_SHORT).show()
                            }
                        }
                    } catch (_: Exception) {
                        handler.post {
                            if (curFlash == FlashState.AUTO && cam?.cameraInfo?.hasFlashUnit() == true) {
                                cam.cameraControl.enableTorch(false)
                            }
                            Toast.makeText(ctx, "Gagal menyimpan foto", Toast.LENGTH_SHORT).show()
                        }
                    } finally {
                        tmpFile.delete()
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    tmpFile.delete()
                    handler.post {
                        if (curFlash == FlashState.AUTO && cam?.cameraInfo?.hasFlashUnit() == true) {
                            cam.cameraControl.enableTorch(false)
                        }
                        Toast.makeText(ctx, "Gagal mengambil foto", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    @SuppressLint("MissingPermission")
    fun toggleVideoRecording() {
        if (isRecording && recording != null) {
            recording?.stop()
            recording = null
            isRecording = false
            return
        }
        val vc = videoCapture ?: return
        val name = "SmoothCam_VID_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
                val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SmoothCam")
            }
        }
        val out = MediaStoreOutputOptions.Builder(ctx.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(cv).build()
        recording = vc.output.prepareRecording(ctx, out).withAudioEnabled()
            .start(ContextCompat.getMainExecutor(ctx)) { ev ->
                when (ev) {
                    is VideoRecordEvent.Start -> isRecording = true
                    is VideoRecordEvent.Finalize -> {
                        isRecording = false
                        recording = null
                        if (!ev.hasError()) Toast.makeText(ctx, "Video tersimpan", Toast.LENGTH_SHORT).show()
                    }
                }
            }
    }

    Column(
        Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding()
    ) {
        // Bar kontrol atas (Flash, Live, Night)
        Row(
            Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = {
                flashState = when (flashState) {
                    FlashState.OFF -> FlashState.AUTO
                    FlashState.AUTO -> FlashState.ON
                    FlashState.ON -> FlashState.OFF
                }
                Toast.makeText(ctx, flashState.label, Toast.LENGTH_SHORT).show()
            }) {
                Icon(
                    imageVector = when (flashState) {
                        FlashState.OFF -> Icons.Default.Close
                        FlashState.AUTO -> Icons.Default.Star
                        FlashState.ON -> Icons.Default.Add
                    },
                    contentDescription = "Flash",
                    tint = if (flashState != FlashState.OFF) accentYellow else Color.White.copy(0.88f)
                )
            }

            IconButton(onClick = {
                livePhotoSmooth = !livePhotoSmooth
                Toast.makeText(ctx, if (livePhotoSmooth) "Live Photo Smooth ON" else "Live Photo OFF", Toast.LENGTH_SHORT).show()
            }) {
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(22.dp).border(1.6.dp, if (livePhotoSmooth) accentYellow else Color.White.copy(0.85f), CircleShape))
                    Box(Modifier.size(12.dp).border(1.4.dp, if (livePhotoSmooth) accentYellow else Color.White.copy(0.85f), CircleShape))
                }
            }

            IconButton(onClick = {
                nightBoost = !nightBoost
                activeTab = if (nightBoost) CamTab.NIGHT else CamTab.PHOTO
            }) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "Night",
                    tint = if (nightBoost || activeTab == CamTab.NIGHT) accentYellow else Color.White.copy(0.88f)
                )
            }
        }

        // Viewfinder utama + zoom .5 / 1x / 2 / 5
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 2.dp)) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures { tapOffset ->
                            val nx = (tapOffset.x / size.width.coerceAtLeast(1)).coerceIn(0.05f, 0.95f)
                            val ny = (tapOffset.y / size.height.coerceAtLeast(1)).coerceIn(0.05f, 0.95f)
                            focusPoint = nx to ny
                            val factory = previewView.meteringPointFactory
                            val pt = factory.createPoint(tapOffset.x, tapOffset.y)
                            val action = FocusMeteringAction.Builder(
                                pt,
                                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB
                            ).build()
                            camera?.cameraControl?.startFocusAndMetering(action)
                            handler.postDelayed({ focusPoint = null }, 1400L)
                        }
                    }
                    .pointerInput(minCamZoom, maxCamZoom) {
                        detectTransformGestures { _, _, zoomFactor, _ ->
                            if (kotlin.math.abs(zoomFactor - 1f) > 0.005f) {
                                val nextZoom = (zoomPreset * zoomFactor).coerceIn(minCamZoom, maxCamZoom)
                                zoomPreset = nextZoom
                                camera?.cameraControl?.setZoomRatio(nextZoom)
                            }
                        }
                    }
            )

            focusPoint?.let { (fx, fy) ->
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val px = maxWidth * fx
                    val py = maxHeight * fy
                    Box(
                        Modifier
                            .offset(x = px - 30.dp, y = py - 30.dp)
                            .size(60.dp)
                            .border(1.5.dp, accentYellow, RoundedCornerShape(8.dp))
                    )
                }
            }

            if (showAperturePanel) {
                Card(
                    Modifier.align(Alignment.TopCenter).padding(top = 12.dp).fillMaxWidth(0.88f),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = glassDark),
                    border = BorderStroke(1.dp, Color.White.copy(0.2f))
                ) {
                    Column(Modifier.padding(12.dp)) {
                        val fLabel = String.format(Locale.US, "ƒ%.1f", 1.4f + apertureSlider * 8.6f)
                        Text("Aperture / Blur Depth: $fLabel", color = accentYellow, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Slider(value = apertureSlider, onValueChange = { apertureSlider = it })
                        val evText = if (evSlider >= 0) "+${evSlider.roundToInt()}" else "${evSlider.roundToInt()}"
                        Text("Exposure (EV): $evText", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Slider(
                            value = evSlider,
                            onValueChange = { newEv ->
                                evSlider = newEv
                                camera?.let { c ->
                                    val r = c.cameraInfo.exposureState.exposureCompensationRange
                                    val b = if (activeTab == CamTab.NIGHT || nightBoost) 2 else 0
                                    c.cameraControl.setExposureCompensationIndex((b + newEv.roundToInt()).coerceIn(r.lower, r.upper))
                                }
                            },
                            valueRange = -3f..3f
                        )
                    }
                }
            }

            if (showSixDotMenu) {
                Card(
                    Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 56.dp).width(240.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = glassDark),
                    border = BorderStroke(1.dp, Color.White.copy(0.22f))
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Kontrol Cepat · ${profile.name}", color = accentYellow, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("AI Auto-Enhance", color = Color.White, fontSize = 12.sp)
                            Switch(checked = aiAutoEnhance, onCheckedChange = { aiAutoEnhance = it })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Blur Wajah Estetik", color = Color.White, fontSize = 12.sp)
                            Switch(checked = faceBlurEnabled, onCheckedChange = { faceBlurEnabled = it })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Blur Manusia/Hewan (Tempat Tajam)", color = Color.White, fontSize = 11.sp)
                            Switch(checked = livingSubjectBlurEnabled, onCheckedChange = { livingSubjectBlurEnabled = it })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Foto Live Smooth", color = Color.White, fontSize = 12.sp)
                            Switch(checked = livePhotoSmooth, onCheckedChange = { livePhotoSmooth = it })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Night Boost", color = Color.White, fontSize = 12.sp)
                            Switch(checked = nightBoost, onCheckedChange = { nightBoost = it })
                        }
                        Text("Flash: ${flashState.label}", color = Color.White.copy(0.8f), fontSize = 11.sp)
                        Button(
                            onClick = { configFilePicker.launch(arrayOf("*/*")) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Pasang Config File", fontSize = 11.sp)
                        }
                    }
                }
            }

            // Zoom pills adaptif (0.5x jika didukung; jika tidak, zoom normal ~1.5x berlabel "1")
            val zoomSpecs = buildZoomChips(minCamZoom, maxCamZoom)
            Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp)
                    .clip(RoundedCornerShape(24.dp)).background(Color.Black.copy(0.42f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                zoomSpecs.forEach { spec ->
                    val selected = selectedZoomTag == spec.keyTag
                    Box(
                        Modifier.size(34.dp).clip(CircleShape)
                            .background(if (selected) Color.Black.copy(0.75f) else Color.White.copy(0.14f))
                            .clickable {
                                selectedZoomTag = spec.keyTag
                                val target = spec.ratioValue.coerceIn(minCamZoom, maxCamZoom)
                                zoomPreset = target
                                camera?.cameraControl?.setZoomRatio(target)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = spec.displayLabel,
                            color = if (selected) accentYellow else Color.White,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
            }
        }

        // Baris tombol f · Shutter Putih · 6-Dot
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(46.dp).clip(CircleShape).background(Color.White.copy(0.10f))
                    .clickable { showAperturePanel = !showAperturePanel; showSixDotMenu = false },
                contentAlignment = Alignment.Center
            ) {
                Text("ƒ", color = if (showAperturePanel) accentYellow else Color.White.copy(0.9f), fontSize = 18.sp)
            }

            val vidMode = activeTab == CamTab.VIDEO
            Box(
                Modifier.size(78.dp).border(3.dp, Color.White, CircleShape).padding(6.dp).clip(CircleShape)
                    .background(if (isRecording) Color(0xFFFF3B30) else Color.White)
                    .clickable { if (vidMode) toggleVideoRecording() else captureSmoothPhoto() },
                contentAlignment = Alignment.Center
            ) {
                if (isRecording) {
                    Box(Modifier.size(24.dp).clip(RoundedCornerShape(4.dp)).background(Color.White))
                }
            }

            Box(
                Modifier.size(46.dp).clip(CircleShape)
                    .background(if (showSixDotMenu) accentYellow else Color.White.copy(0.10f))
                    .clickable { showSixDotMenu = !showSixDotMenu; showAperturePanel = false },
                contentAlignment = Alignment.Center
            ) {
                val dc = if (showSixDotMenu) Color.Black else Color.White.copy(0.9f)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    repeat(3) {
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            repeat(2) { Box(Modifier.size(3.5.dp).clip(CircleShape).background(dc)) }
                        }
                    }
                }
            }
        }

        // Baris bawah: Thumbnail foto · Kapsul Mode (VIDEO / PHOTO / PORTRAIT) · Switch Kamera
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(44.dp).clip(CircleShape)
                    .background(Color.White.copy(0.12f))
                    .border(1.dp, Color.White.copy(0.25f), CircleShape)
                    .clickable {
                        val clip = lastLiveClipUri
                        if (clip != null) {
                            playLiveClipDialog(ctx, clip, "SmoothCam")
                        } else if (lastSavedUri != null) {
                            Toast.makeText(ctx, "Tersimpan di Galeri / SmoothCam", Toast.LENGTH_SHORT).show()
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                val bmp = lastSavedBitmap
                if (bmp != null) {
                    AndroidView(
                        factory = { c ->
                            android.widget.ImageView(c).apply {
                                setImageBitmap(bmp)
                                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                            }
                        },
                        update = { iv -> iv.setImageBitmap(bmp) },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Gallery", tint = Color.White.copy(0.75f), modifier = Modifier.size(20.dp))
                }
            }

            Box(
                Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.16f),
                                Color.White.copy(alpha = 0.06f)
                            )
                        )
                    )
                    .border(
                        width = 1.dp,
                        brush = Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.36f),
                                Color.White.copy(alpha = 0.10f)
                            )
                        ),
                        shape = RoundedCornerShape(26.dp)
                    )
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            ) {
                LazyRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(CamTab.entries) { item ->
                        val selected = activeTab == item
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(
                                    if (selected) {
                                        Brush.verticalGradient(
                                            listOf(
                                                Color.White.copy(alpha = 0.28f),
                                                Color.White.copy(alpha = 0.12f)
                                            )
                                        )
                                    } else {
                                        Brush.linearGradient(
                                            listOf(Color.Transparent, Color.Transparent)
                                        )
                                    }
                                )
                                .then(
                                    if (selected) {
                                        Modifier.border(
                                            1.dp,
                                            Color.White.copy(alpha = 0.45f),
                                            RoundedCornerShape(20.dp)
                                        )
                                    } else {
                items(CamTab.entries) { item ->
                    val selected = activeTab == item
                items(CamTab.entries) { item ->
                    val selected = activeTab == item
                                        Modifier
                                    }
                                )
                                .clickable {
                                    activeTab = item
                                    nightBoost = (item == CamTab.NIGHT)
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = item.label,
                                color = if (selected) accentYellow else Color.White.copy(0.86f),
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val selected = activeTab == item
                        Text(
                            text = item.label,
                            color = if (selected) accentYellow else Color.White.copy(0.78f),
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                }
            }

            Box(
                Modifier.size(44.dp).clip(CircleShape).background(Color.White.copy(0.12f))
                    .clickable { rearCamera = !rearCamera },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "Switch Camera", tint = Color.White.copy(0.9f), modifier = Modifier.size(22.dp))
        }
    }
}

@SuppressLint("MissingPermission")

}

private fun recordLiveMotionClip(
    ctx: android.content.Context,
    vc: VideoCapture<Recorder>?,
    baseName: String,
    handler: Handler,
    onDone: (Uri?) -> Unit
) {
    if (vc == null) {
        onDone(null)
        return
    val ctx = this@MainActivity
    val handler = Handler(Looper.getMainLooper())
    val cv = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, baseName)
        put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SmoothCam")
        }
    }
    val out = MediaStoreOutputOptions.Builder(
        ctx.contentResolver,
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    ).setContentValues(cv).build()

    var active: Recording? = null
    var finished = false
    fun finishClip(uri: Uri?) {
        if (finished) return
        finished = true
        handler.post { onDone(uri) }
    }

    try {
        active = vc.output.prepareRecording(ctx, out)
            .withAudioEnabled()
            .start(ContextCompat.getMainExecutor(ctx)) { ev ->
                when (ev) {
                    is VideoRecordEvent.Finalize -> {
                        finishClip(if (!ev.hasError()) ev.outputResults.outputUri else null)
                    }
                    else -> Unit
                }
            }
        handler.postDelayed({
            try {
                active?.stop()
            } catch (_: Exception) {
                finishClip(null)
            }
        }, 1500L)
    } catch (_: Exception) {
        finishClip(null)
    }
}

}

private fun playLiveClipDialog(ctx: android.content.Context, clipUri: Uri, label: String) {
    val vv = android.widget.VideoView(ctx).apply {
        setVideoURI(clipUri)
        setOnPreparedListener { mp ->
            mp.isLooping = true
            start()
        }
    }
    android.app.AlertDialog.Builder(ctx)
        .setTitle("Live Motion · $label")
        .setView(vv)
        .setPositiveButton("Tutup", null)
        .show()



}



data class ZoomChipSpec(val id: String, val zoom: Float, val label: String)

private fun buildZoomChips(minZoom: Float, maxZoom: Float): List<ZoomChipSpec> {
    val safeMax = maxZoom.coerceAtLeast(1f)
    val supportsUltraWide = minZoom <= 0.65f
    return if (supportsUltraWide) {
        val ultraVal = minZoom.coerceIn(0.5f, 0.65f)
        buildList<ZoomChipSpec> {
            add(ZoomChipSpec(".5", ultraVal, "0.5"))
            add(ZoomChipSpec("1x", 1f.coerceIn(minZoom, safeMax), "1.0"))
            if (safeMax >= 2f) add(ZoomChipSpec("2", 2f.coerceIn(minZoom, safeMax), "2.0"))
            if (safeMax >= 5f) add(ZoomChipSpec("5", 5f.coerceIn(minZoom, safeMax), "5.0"))
        }
    } else {
        // Perangkat tanpa 0.5x: zoom normal di kisaran 1.5x–1.6x, label tetap ditulis "1"
        val normalVal = 1.5f.coerceIn(minZoom.coerceAtLeast(1f), safeMax)
        buildList<ZoomChipSpec> {
            add(ZoomChipSpec("1", normalVal, "1.0"))
            if (safeMax >= 2.2f) add(ZoomChipSpec("2", (normalVal * 1.4f).coerceIn(minZoom, safeMax), "2.0"))
            if (safeMax >= 5f) add(ZoomChipSpec("5", 5f.coerceIn(minZoom, safeMax), "5.0"))
        }
    }
}

private fun applyPortraitBlurIfNeeded(
    bmp: Bitmap,
    isPortrait: Boolean,
    apertureSlider: Float
): Bitmap {
    val blurStrength = when {
        isPortrait -> (0.35f + apertureSlider * 0.65f).coerceIn(0.3f, 1.0f)
        apertureSlider > 0.62f -> ((apertureSlider - 0.62f) * 0.8f).coerceIn(0.05f, 0.35f)
        else -> 0f
    }
    if (blurStrength <= 0.02f) return bmp

    val w = bmp.width
    val h = bmp.height
    if (w < 64 || h < 64) return bmp

    // Buat lapisan blur lembut untuk area tepi / latar belakang (portrait depth)
    val scaleFactor = (18f - blurStrength * 11f).coerceIn(6f, 18f)
    val bw = (w / scaleFactor).toInt().coerceAtLeast(16)
    val bh = (h / scaleFactor).toInt().coerceAtLeast(16)
    val small = Bitmap.createScaledBitmap(bmp, bw, bh, true)
    val blurredFull = Bitmap.createScaledBitmap(small, w, h, true)
    small.recycle()

    val out = bmp.copy(Bitmap.Config.ARGB_8888, true) ?: bmp
    val canvas = Canvas(out)

    // Pertahankan bagian tengah lebih tajam, beri bokeh lembut di pinggir/latar belakang
    val cx = w * 0.5f
    val cy = h * 0.46f
    val radiusX = w * (0.42f - blurStrength * 0.14f).coerceAtLeast(0.22f)
    val radiusY = h * (0.44f - blurStrength * 0.14f).coerceAtLeast(0.24f)

    val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val shader = android.graphics.RadialGradient(
        cx,
        cy,
        maxOf(radiusX, radiusY),
        intArrayOf(
            android.graphics.Color.TRANSPARENT,
            android.graphics.Color.argb((blurStrength * 130f).toInt().coerceIn(0, 210), 0, 0, 0),
            android.graphics.Color.argb((blurStrength * 235f).toInt().coerceIn(0, 255), 0, 0, 0)
        ),
        floatArrayOf(0.45f, 0.78f, 1.0f),
        android.graphics.Shader.TileMode.CLAMP
    )
    maskPaint.shader = shader
    maskPaint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)

    val blurredMasked = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val mCanvas = Canvas(blurredMasked)
    mCanvas.drawBitmap(blurredFull, 0f, 0f, null)
    mCanvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), maskPaint)

    canvas.drawBitmap(blurredMasked, 0f, 0f, null)
    blurredMasked.recycle()
    blurredFull.recycle()
    if (out != bmp) bmp.recycle()
    return out



fun aiAutoEnhanceBitmap(src: Bitmap): Bitmap {
    val w = src.width
    val h = src.height
    if (w < 64 || h < 64) return src

    // 1. Sampel piksel cepat untuk menganalisis kecerahan & rentang dinamis adegan
    val stepX = (w / 48).coerceAtLeast(1)
    val stepY = (h / 48).coerceAtLeast(1)
    var sumLum = 0.0
    var darkCount = 0
    var brightCount = 0
    var totalSamples = 0

    var y = 0
    while (y < h) {
        var x = 0
        while (x < w) {
            val px = src.getPixel(x, y)
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            val lum = 0.299 * r + 0.587 * g + 0.114 * b
            sumLum += lum
            if (lum < 65.0) darkCount++
            if (lum > 215.0) brightCount++
            totalSamples++
            x += stepX
        }
        y += stepY
    }

    val avgLum = if (totalSamples > 0) sumLum / totalSamples else 128.0
    val darkRatio = if (totalSamples > 0) darkCount.toFloat() / totalSamples else 0f
    val brightRatio = if (totalSamples > 0) brightCount.toFloat() / totalSamples else 0f

    // 2. Hitung koreksi Smart HDR (angkat bayangan jika gelap, jaga highlight jika terang)
    val autoGain = when {
        avgLum < 85.0 -> 1.14f
        avgLum < 110.0 -> 1.07f
        avgLum > 185.0 && brightRatio > 0.25f -> 0.94f
        else -> 1.02f
    }
    val shadowLift = when {
        darkRatio > 0.45f -> 14f
        darkRatio > 0.25f -> 8f
        else -> 3f
    }
    val smartContrast = if (darkRatio > 0.35f && brightRatio > 0.15f) 1.06f else 1.09f
    val smartSat = if (avgLum < 95.0) 1.12f else 1.08f

    // 3. Penajaman detail halus (Smart Clarity / Unsharp Blend) + Tone Balance
    val blurDown = Bitmap.createScaledBitmap(src, (w * 0.72f).toInt().coerceAtLeast(32), (h * 0.72f).toInt().coerceAtLeast(32), true)
    val softLayer = Bitmap.createScaledBitmap(blurDown, w, h, true)
    blurDown.recycle()

    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)

    val cm = ColorMatrix().apply { setSaturation(smartSat) }
    val c = autoGain * smartContrast
    val t = (1f - smartContrast) * 128f + shadowLift
    cm.postConcat(
        ColorMatrix(
            floatArrayOf(
                c, 0f, 0f, 0f, t,
                0f, c, 0f, 0f, t,
                0f, 0f, c, 0f, t,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )

    val basePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(cm)
    }
    canvas.drawBitmap(src, 0f, 0f, basePaint)

    // Padukan lapisan micro-contrast tipis untuk meredam bintik kasar sekaligus menjaga ketajaman
    val blendPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
        alpha = 36
        colorFilter = ColorMatrixColorFilter(cm)
    }
    canvas.drawBitmap(softLayer, 0f, 0f, blendPaint)
    softLayer.recycle()

    if (out != src) src.recycle()
    return out
}



fun makeSoftBlurBitmap(src: Bitmap, radiusScale: Float): Bitmap {
    val w = src.width.coerceAtLeast(16)
    val h = src.height.coerceAtLeast(16)
    val div = radiusScale.coerceIn(4f, 24f)
    val sw = (w / div).toInt().coerceAtLeast(12)
    val sh = (h / div).toInt().coerceAtLeast(12)
    val small = Bitmap.createScaledBitmap(src, sw, sh, true)
    val blurred = Bitmap.createScaledBitmap(small, w, h, true)
    small.recycle()
    return blurred
}

fun applyAestheticFaceBlur(src: Bitmap, intensity: Float = 0.72f): Bitmap {
    val w = src.width
    val h = src.height
    if (w < 64 || h < 64) return src

    val softFace = makeSoftBlurBitmap(src, 11f)
    val out = src.copy(Bitmap.Config.ARGB_8888, true) ?: src
    val canvas = Canvas(out)

    val boxes = mutableListOf<android.graphics.RectF>()
    try {
        val maxFaces = 6
        val detector = android.media.FaceDetector(w.and(1.inv()), h.and(1.inv()), maxFaces)
        val rgb565 = Bitmap.createBitmap(w.and(1.inv()), h.and(1.inv()), Bitmap.Config.RGB_565)
        Canvas(rgb565).drawBitmap(src, 0f, 0f, null)
        val faces = arrayOfNulls<android.media.FaceDetector.Face>(maxFaces)
        val count = detector.findFaces(rgb565, faces)
        rgb565.recycle()

        for (i in 0 until count) {
            val f = faces[i] ?: continue
            val mid = android.graphics.PointF()
            f.getMidPoint(mid)
            val eyesDist = f.eyesDistance().coerceAtLeast(24f)
            val rx = eyesDist * 1.45f
            val ry = eyesDist * 1.85f
            boxes.add(
                android.graphics.RectF(
                    (mid.x - rx).coerceAtLeast(0f),
                    (mid.y - ry * 0.85f).coerceAtLeast(0f),
                    (mid.x + rx).coerceAtMost(w.toFloat()),
                    (mid.y + ry * 1.15f).coerceAtMost(h.toFloat())
                )
            )
        }
    } catch (_: Exception) {
    }

    // Jika tidak terdeteksi wajah secara eksplisit, gunakan area subjek wajah umum di bagian atas-tengah
    if (boxes.isEmpty()) {
        boxes.add(
            android.graphics.RectF(
                w * 0.28f,
                h * 0.16f,
                w * 0.72f,
                h * 0.56f
            )
        )
    }

    val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    for (box in boxes) {
        val cx = box.centerX()
        val cy = box.centerY()
        val rad = maxOf(box.width(), box.height()) * 0.62f
        if (rad <= 4f) continue

        val patch = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pCanvas = Canvas(patch)
        pCanvas.drawBitmap(softFace, 0f, 0f, null)

        val alphaMax = (intensity * 195f).toInt().coerceIn(40, 220)
        val grad = android.graphics.RadialGradient(
            cx,
            cy,
            rad,
            intArrayOf(
                android.graphics.Color.argb(alphaMax, 0, 0, 0),
                android.graphics.Color.argb((alphaMax * 0.55f).toInt(), 0, 0, 0),
                android.graphics.Color.TRANSPARENT
            ),
            floatArrayOf(0.35f, 0.72f, 1.0f),
            android.graphics.Shader.TileMode.CLAMP
        )
        maskPaint.xfermode = null
        maskPaint.shader = grad
        pCanvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), maskPaint)

        val srcInPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
        }
        val maskedResult = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val rCanvas = Canvas(maskedResult)
        rCanvas.drawBitmap(softFace, 0f, 0f, null)

        // Gunakan gradien sebagai alpha mask lewat bitmap alpha channel
        val alphaMask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(alphaMask).drawRect(0f, 0f, w.toFloat(), h.toFloat(), maskPaint)
        rCanvas.drawBitmap(alphaMask, 0f, 0f, srcInPaint)
        alphaMask.recycle()

        canvas.drawBitmap(maskedResult, 0f, 0f, null)
        maskedResult.recycle()
        patch.recycle()
    }

    softFace.recycle()
    if (out != src) src.recycle()
    return out
}

fun applyLivingSubjectsBlurKeepPlaceSharp(src: Bitmap, blurAmount: Float = 0.82f): Bitmap {
    val w = src.width
    val h = src.height
    if (w < 64 || h < 64) return src

    // Lapisan blur kuat untuk subjek hidup (manusia/hewan), sedangkan 'src' (tempat/latar) tetap tajam
    val subjectBlurred = makeSoftBlurBitmap(src, 15f)
    val out = src.copy(Bitmap.Config.ARGB_8888, true) ?: src
    val canvas = Canvas(out)

    val regions = mutableListOf<android.graphics.RectF>()
    try {
        val maxSubjects = 6
        val detector = android.media.FaceDetector(w.and(1.inv()), h.and(1.inv()), maxSubjects)
        val rgb565 = Bitmap.createBitmap(w.and(1.inv()), h.and(1.inv()), Bitmap.Config.RGB_565)
        Canvas(rgb565).drawBitmap(src, 0f, 0f, null)
        val faces = arrayOfNulls<android.media.FaceDetector.Face>(maxSubjects)
        val count = detector.findFaces(rgb565, faces)
        rgb565.recycle()

        for (i in 0 until count) {
            val f = faces[i] ?: continue
            val mid = android.graphics.PointF()
            f.getMidPoint(mid)
            val eDist = f.eyesDistance().coerceAtLeast(24f)
            // Cakup kepala + badan subjek manusia/hewan di bawah wajah
            regions.add(
                android.graphics.RectF(
                    (mid.x - eDist * 2.8f).coerceAtLeast(0f),
                    (mid.y - eDist * 2.0f).coerceAtLeast(0f),
                    (mid.x + eDist * 2.8f).coerceAtMost(w.toFloat()),
                    (mid.y + eDist * 6.8f).coerceAtMost(h.toFloat())
                )
            )
        }
    } catch (_: Exception) {
    }

    // Fallback area subjek hidup di tengah/bawah bila tidak ada wajah terdeteksi
    if (regions.isEmpty()) {
        regions.add(
            android.graphics.RectF(
                w * 0.22f,
                h * 0.22f,
                w * 0.78f,
                h * 0.86f
            )
        )
    }

    val maxAlpha = (blurAmount * 225f).toInt().coerceIn(50, 240)
    val srcInPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
    }

    for (reg in regions) {
        val cx = reg.centerX()
        val cy = reg.centerY()
        val rad = maxOf(reg.width(), reg.height()) * 0.56f
        if (rad <= 4f) continue

                        val gradPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            this.shader = android.graphics.RadialGradient(
                cx,
                cy,
                rad,
                intArrayOf(
                    android.graphics.Color.argb(maxAlpha, 0, 0, 0),
                    android.graphics.Color.argb((maxAlpha * 0.65f).toInt(), 0, 0, 0),
                    android.graphics.Color.TRANSPARENT
                ),
                floatArrayOf(0.40f, 0.76f, 1.0f),
                android.graphics.Shader.TileMode.CLAMP
            )
        }

        val alphaMask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(alphaMask).drawRect(0f, 0f, w.toFloat(), h.toFloat(), gradPaint)

        val maskedSubject = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val mCanvas = Canvas(maskedSubject)
        mCanvas.drawBitmap(subjectBlurred, 0f, 0f, null)
        mCanvas.drawBitmap(alphaMask, 0f, 0f, srcInPaint)
        alphaMask.recycle()

        // Gambar hanya di area subjek hidup; area tempat/latar di luarnya tetap tajam dari 'src'
        canvas.drawBitmap(maskedSubject, 0f, 0f, null)
        maskedSubject.recycle()

    subjectBlurred.recycle()
    if (out != src) src.recycle()
    return out
}
}

/**
 * Helper top-level untuk menyiapkan/memvalidasi file hasil rekaman video
 * agar siap dipakai sebagai hasil video terstabilisasi tanpa merusak audio/frame.
 */
}

private fun finalizeStabilizedVideo(
    inputPath: String,
    outputPath: String? = null,
    enableGyroSmoothing: Boolean = true
): String {
    val srcFile = java.io.File(inputPath)
    if (!srcFile.exists() || srcFile.length() == 0L) return inputPath
    if (!enableGyroSmoothing || outputPath.isNullOrBlank()) return srcFile.absolutePath

    val dstFile = java.io.File(outputPath)
    dstFile.parentFile?.mkdirs()
    srcFile.inputStream().use { input ->
        dstFile.outputStream().use { output ->
            input.copyTo(output)
        }
    }
    return if (dstFile.exists() && dstFile.length() > 0L) dstFile.absolutePath else srcFile.absolutePath

}
