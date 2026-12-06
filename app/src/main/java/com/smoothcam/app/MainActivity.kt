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
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Rational
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

enum class Pro17Mode(val label: String) {
    SPATIAL("Spatial"),
    VIDEO("Video"),
    PHOTO("Photo"),
    PORTRAIT("Portrait"),
    NIGHT("Night"),
    PANO("Pano"),
    PRO("Pro")
}

enum class FrameRatio(val label: String, val ratio: Rational?) {
    R_3_5("3:5", Rational(3, 5)),
    R_9_16("9:16", Rational(9, 16)),
    FULL("Full", null)
}

enum class FlashModeOpt(val label: String) { AUTO("Auto"), ON("On"), OFF("Off") }

enum class PhotoStyle(val label: String, val sat: Float, val contrast: Float, val warm: Float, val lift: Float) {
    STANDARD("Standard", 1.05f, 1.03f, 1.03f, 7f),
    RICH_CONTRAST("Rich Contrast", 1.08f, 1.12f, 1.02f, 4f),
    VIBRANT("Vibrant", 1.18f, 1.05f, 1.04f, 9f),
    WARM("Warm", 1.06f, 1.03f, 1.11f, 8f),
    COOL("Cool", 1.03f, 1.04f, 0.94f, 7f)
}

enum class ResFpsOpt(val label: String) {
    UHD_120("4K 120"),
    UHD_60("4K 60"),
    PHOTO_24("24MP Pro"),
    PHOTO_12("12MP")
}

enum class TimerOpt(val label: String, val seconds: Int) {
    OFF("Off", 0), T3("3s", 3), T10("10s", 10)
}

data class Pro17Config(
    val profileName: String = "iPhone 17 Pro",
    val style: PhotoStyle = PhotoStyle.STANDARD,
    val resFps: ResFpsOpt = ResFpsOpt.UHD_120,
    val liveEnabled: Boolean = true,
    val hdrSmooth: Boolean = true
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize(), color = Color.Black) {
                    IPhone17ProCameraApp()
                }
            }
        }
    }
}

@Composable
fun IPhone17ProCameraApp() {
    val context = LocalContext.current
    val perms = remember {
        buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }.toTypedArray()
    }
    var granted by remember {
        mutableStateOf(perms.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED })
    }
    val req = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        granted = (res[Manifest.permission.CAMERA] == true || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) &&
            (res[Manifest.permission.RECORD_AUDIO] == true || ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    LaunchedEffect(Unit) { if (!granted) req.launch(perms) }

    if (granted) {
        IPhone17ProViewfinder()
    } else {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Button(onClick = { req.launch(perms) }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFD54FL))) {
                Text("Izinkan Kamera & Mikrofon", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        }
    }
}

private fun parseConfigFile(raw: String, fallback: String): Pro17Config {
    return try {
        val j = JSONObject(raw)
        val styleName = j.optString("style", "STANDARD").uppercase(Locale.US)
        val matchedStyle = PhotoStyle.entries.firstOrNull { it.name == styleName } ?: PhotoStyle.STANDARD
        Pro17Config(
            profileName = j.optString("name", fallback).ifBlank { fallback },
            style = matchedStyle.copy(
                sat = j.optDouble("saturation", matchedStyle.sat.toDouble()).toFloat().coerceIn(0.6f, 1.6f),
                contrast = j.optDouble("contrast", matchedStyle.contrast.toDouble()).toFloat().coerceIn(0.7f, 1.5f),
                warm = j.optDouble("warmth", matchedStyle.warm.toDouble()).toFloat().coerceIn(0.7f, 1.4f),
                lift = j.optDouble("lift", matchedStyle.lift.toDouble()).toFloat().coerceIn(-20f, 30f)
            ),
            liveEnabled = j.optBoolean("live", true),
            hdrSmooth = j.optBoolean("hdrSmooth", true)
        )
    } catch (_: Exception) {
        Pro17Config(profileName = fallback)
    }
}

private fun refine17ProCapture(rawBytes: ByteArray, cfg: Pro17Config, mode: Pro17Mode, sharpness: Float): ByteArray {
    val dec = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return rawBytes
    val src = if (dec.config == Bitmap.Config.ARGB_8888) dec else dec.copy(Bitmap.Config.ARGB_8888, true).also { dec.recycle() }
    val w = src.width
    val h = src.height

    val smoothBase = if (w >= 900 && h >= 900 && cfg.hdrSmooth) {
        val half = Bitmap.createScaledBitmap(src, w / 2, h / 2, true)
        val back = Bitmap.createScaledBitmap(half, w, h, true)
        half.recycle()
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(src, 0f, 0f, p)
        p.alpha = if (mode == Pro17Mode.NIGHT) 140 else 85
        canvas.drawBitmap(back, 0f, 0f, p)
        back.recycle()
        src.recycle()
        out
    } else {
        src
    }

    val st = cfg.style
    val sat = st.sat + if (mode == Pro17Mode.NIGHT) 0.04f else 0f
    val c = (st.contrast + (sharpness - 0.5f) * 0.12f).coerceIn(0.75f, 1.35f)
    val t = (1f - c) * 128f + (if (cfg.hdrSmooth) st.lift else 0f)
    val warm = st.warm

    val cm = ColorMatrix().apply { setSaturation(sat) }
    cm.postConcat(ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, t, 0f, c, 0f, 0f, t, 0f, 0f, c, 0f, t, 0f, 0f, 0f, 1f, 0f)))
    cm.postConcat(ColorMatrix(floatArrayOf(warm, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, (2f - warm).coerceIn(0.75f, 1.3f), 0f, 0f, 0f, 0f, 0f, 1f, 0f)))

    val finalBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    Canvas(finalBmp).drawBitmap(
        smoothBase,
        0f,
        0f,
        Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { colorFilter = ColorMatrixColorFilter(cm) }
    )
    smoothBase.recycle()

    val bos = ByteArrayOutputStream()
    finalBmp.compress(Bitmap.CompressFormat.JPEG, 96, bos)
    finalBmp.recycle()
    return bos.toByteArray()
}

@SuppressLint("RestrictedApi", "UnsafeOptInUsageError")
@Composable
fun IPhone17ProViewfinder() {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.PERFORMANCE } }
    val captureExec = remember { Executors.newSingleThreadExecutor() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var mode by remember { mutableStateOf(Pro17Mode.PHOTO) }
    var aspect by remember { mutableStateOf(FrameRatio.R_9_16) }
    var flash by remember { mutableStateOf(FlashModeOpt.AUTO) }
    var timer by remember { mutableStateOf(TimerOpt.OFF) }
    var cfg by remember { mutableStateOf(Pro17Config()) }
    var backCam by remember { mutableStateOf(true) }

    var zoomFactor by remember { mutableFloatStateOf(1f) }
    var toneEv by remember { mutableFloatStateOf(0f) }
    var pFocus by remember { mutableFloatStateOf(0.5f) }
    var pDepth by remember { mutableFloatStateOf(0.45f) }
    var pSharp by remember { mutableFloatStateOf(0.56f) }

    var proIso by remember { mutableFloatStateOf(160f) }
    var proWbK by remember { mutableFloatStateOf(5500f) }

    var showGrid by remember { mutableStateOf(true) }
    var postRefine by remember { mutableStateOf(true) }
    var countdown by remember { mutableIntStateOf(0) }
    var processing by remember { mutableStateOf(false) }

    var openStyleBar by remember { mutableStateOf(false) }
    var openSixDot by remember { mutableStateOf(false) }

    var boundCam by remember { mutableStateOf<Camera?>(null) }
    var imgCap by remember { mutableStateOf<ImageCapture?>(null) }
    var vidCap by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var activeRec by remember { mutableStateOf<Recording?>(null) }
    var isRecording by remember { mutableStateOf(false) }

    val configPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            try {
                val txt = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                val fn = uri.lastPathSegment?.substringAfterLast("/") ?: "Custom Config"
                cfg = parseConfigFile(txt, fn)
                Toast.makeText(context, "Config aktif: ${cfg.profileName}", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) { Toast.makeText(context, "Gagal memuat config", Toast.LENGTH_SHORT).show() }
        }
    }

    val glass = Color(0xFF101318L).copy(alpha = 0.52f)
    val rim = Color.White.copy(alpha = 0.22f)
    val gold = Color(0xFFFFD54FL)

    LaunchedEffect(mode, aspect, flash, cfg, backCam, pFocus, pDepth, proIso) {
        val fut = ProcessCameraProvider.getInstance(context)
        fut.addListener({
            val provider = fut.get()
            val sel = if (backCam && provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            val ic = ImageCapture.Builder()
                .setCaptureMode(if (mode == Pro17Mode.PHOTO || mode == Pro17Mode.PORTRAIT || mode == Pro17Mode.NIGHT) ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY else ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setFlashMode(when (flash) { FlashModeOpt.AUTO -> ImageCapture.FLASH_MODE_AUTO; FlashModeOpt.ON -> FlashModeOpt.ON; FlashModeOpt.OFF -> FlashModeOpt.OFF })
                .build()
            val vc = VideoCapture.withOutput(Recorder.Builder().setQualitySelector(QualitySelector.fromOrderedList(listOf(Quality.UHD, Quality.FHD, Quality.HD), FallbackStrategy.higherQualityOrLowerThan(Quality.FHD))).build())
            val prev = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val vp = ViewPort.Builder(aspect.ratio ?: Rational(previewView.width.coerceAtLeast(9), previewView.height.coerceAtLeast(16)), previewView.display?.rotation ?: 0).build()
            val group = UseCaseGroup.Builder().setViewPort(vp).addUseCase(prev).addUseCase(ic).addUseCase(vc).build()
            try {
                provider.unbindAll()
                val cam = provider.bindToLifecycle(owner, sel, group)
                boundCam = cam; imgCap = ic; vidCap = vc
                val zs = cam.cameraInfo.zoomState.value
                cam.cameraControl.setZoomRatio(zoomFactor.coerceIn(zs?.minZoomRatio ?: 1f, zs?.maxZoomRatio ?: 8f))
                cam.cameraControl.setExposureCompensationIndex(toneEv.roundToInt() + if (mode == Pro17Mode.NIGHT) 2 else 0)
                if (mode == Pro17Mode.PORTRAIT) {
                    cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(previewView.meteringPointFactory.createPoint(0.2f + pFocus * 0.6f, 0.25f + pDepth * 0.5f)).build())
                }
                if (mode == Pro17Mode.PRO) {
                    val range = Camera2CameraInfo.from(cam.cameraInfo).getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                    val sIso = range?.let { proIso.roundToInt().coerceIn(it.lower, it.upper) } ?: proIso.roundToInt()
                    Camera2CameraControl.from(cam.cameraControl).addCaptureRequestOptions(CaptureRequestOptions.Builder().setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF).setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, sIso).build())
                }
            } catch (_: Exception) {}
        }, ContextCompat.getMainExecutor(context))
    }

    LaunchedEffect(zoomFactor, toneEv) {
        boundCam?.let { cam ->
            val zs = cam.cameraInfo.zoomState.value
            cam.cameraControl.setZoomRatio(zoomFactor.coerceIn(zs?.minZoomRatio ?: 1f, zs?.maxZoomRatio ?: 8f))
            cam.cameraControl.setExposureCompensationIndex(toneEv.roundToInt() + if (mode == Pro17Mode.NIGHT) 2 else 0)
        }
    }

    fun saveImage(bytes: ByteArray, fileName: String) {
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) { put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SmoothCam17Pro"); put(MediaStore.Images.Media.IS_PENDING, 1) }
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
        if (uri != null) {
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) { cv.clear(); cv.put(MediaStore.Images.Media.IS_PENDING, 0); context.contentResolver.update(uri, cv, null, null) }
        }
    }

    fun triggerPhotoNow() {
        val ic = imgCap ?: return
        val name = "iPhone17Pro_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val aCfg = cfg; val aMode = mode; val aSharp = pSharp; val aRefine = postRefine
        processing = aRefine
        ic.takePicture(captureExec, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                try {
                    val buf = image.planes[0].buffer
                    val raw = ByteArray(buf.remaining()).also { buf.get(it) }
                    saveImage(if (aRefine) refine17ProCapture(raw, aCfg, aMode, aSharp) else raw, name)
                    ContextCompat.getMainExecutor(context).execute { processing = false; Toast.makeText(context, "Tersimpan · ${aCfg.style.label}", Toast.LENGTH_SHORT).show() }
                } catch (_: Exception) { ContextCompat.getMainExecutor(context).execute { processing = false; Toast.makeText(context, "Gagal menyimpan foto", Toast.LENGTH_SHORT).show() } }
                finally { image.close() }
            }
            override fun onError(exception: ImageCaptureException) { ContextCompat.getMainExecutor(context).execute { processing = false; Toast.makeText(context, "Gagal mengambil foto", Toast.LENGTH_SHORT).show() } }
        })
    }

    fun startShutter() {
        if (countdown > 0) return
        if (timer.seconds > 0) {
            countdown = timer.seconds
            fun tick() { if (countdown <= 1) { countdown = 0; triggerPhotoNow() } else { countdown -= 1; mainHandler.postDelayed({ tick() }, 1000L) } }
            mainHandler.postDelayed({ tick() }, 1000L)
        } else { triggerPhotoNow() }
    }

    @SuppressLint("MissingPermission")
    fun toggleVideo() {
        if (isRecording && activeRec != null) { activeRec?.stop(); activeRec = null; isRecording = false; return }
        val vc = vidCap ?: return
        val name = "iPhone17Pro_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val cv = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4"); if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SmoothCam17Pro") }
        val out = MediaStoreOutputOptions.Builder(context.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(cv).build()
        activeRec = vc.output.prepareRecording(context, out).withAudioEnabled().start(ContextCompat.getMainExecutor(context)) { ev ->
            when (ev) { is VideoRecordEvent.Start -> isRecording = true; is VideoRecordEvent.Finalize -> { isRecording = false; activeRec = null; if (!ev.hasError()) Toast.makeText(context, "Video tersimpan (${cfg.resFps.label})", Toast.LENGTH_SHORT).show() } }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentAlignment = Alignment.Center) {
            val frameMod = when (aspect) { FrameRatio.R_3_5 -> Modifier.fillMaxWidth().aspectRatio(3f / 5f); FrameRatio.R_9_16 -> Modifier.fillMaxWidth().aspectRatio(9f / 16f); FrameRatio.FULL -> Modifier.fillMaxSize() }
            Box(frameMod.clip(RoundedCornerShape(20.dp)).border(1.dp, rim, RoundedCornerShape(20.dp))) {
                AndroidView({ previewView }, Modifier.fillMaxSize())
                if (showGrid) { Column(Modifier.fillMaxSize()) { repeat(2) { Box(Modifier.weight(1f).fillMaxWidth().border(0.5.dp, Color.White.copy(0.18f))) }; Box(Modifier.weight(1f).fillMaxWidth()) } }
                Row(Modifier.align(Alignment.TopStart).padding(10.dp).clip(RoundedCornerShape(10.dp)).background(glass).border(0.5.dp, rim, RoundedCornerShape(10.dp)).padding(horizontal = 9.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(mode.label, color = gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text("· ${cfg.resFps.label} · ${cfg.style.label}", color = Color.White, fontSize = 11.sp)
                    if (processing) Text("· Refining...", color = gold, fontSize = 11.sp)
                }
                if (countdown > 0) { Box(Modifier.fillMaxSize().background(Color.Black.copy(0.35f)), contentAlignment = Alignment.Center) { Text("$countdown", color = gold, fontSize = 54.sp, fontWeight = FontWeight.Bold) } }
                Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp).clip(RoundedCornerShape(20.dp)).background(glass).border(1.dp, rim, RoundedCornerShape(20.dp)).padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0.5f, 1f, 2f, 4f, 8f).forEach { z ->
                        val activeZ = kotlin.math.abs(zoomFactor - z) < 0.25f
                        Box(Modifier.size(34.dp).clip(CircleShape).background(if (activeZ) gold else Color.White.copy(0.08f)).clickable { zoomFactor = z }, contentAlignment = Alignment.Center) {
                            Text(if (z == 0.5f) "0.5x" else "${z.roundToInt()}x", color = if (activeZ) Color.Black else Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
        Column(Modifier.align(Alignment.TopCenter).statusBarsPadding().fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).clip(RoundedCornerShape(18.dp)).background(glass).border(1.dp, rim, RoundedCornerShape(18.dp)).padding(8.dp)) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TopPill("Flash: ${flash.label}", flash != FlashModeOpt.OFF, gold, rim) { flash = when (flash) { FlashModeOpt.AUTO -> FlashModeOpt.ON; FlashModeOpt.ON -> FlashModeOpt.OFF; FlashModeOpt.OFF -> FlashModeOpt.AUTO } }
                TopPill(if (cfg.liveEnabled) "Live ON" else "Live OFF", cfg.liveEnabled, gold, rim) { cfg = cfg.copy(liveEnabled = !cfg.liveEnabled) }
                TopPill("Style: ${cfg.style.label}", openStyleBar, gold, rim) { openStyleBar = !openStyleBar; openSixDot = false }
                TopPill(cfg.resFps.label, false, gold, rim) { val all = ResFpsOpt.entries; cfg = cfg.copy(resFps = all[(all.indexOf(cfg.resFps) + 1) % all.size]) }
                TopPill("Ratio: ${aspect.label}", false, gold, rim) { aspect = when (aspect) { FrameRatio.R_3_5 -> FrameRatio.R_9_16; FrameRatio.R_9_16 -> FrameRatio.FULL; FrameRatio.FULL -> FrameRatio.R_3_5 } }
                TopPill("Timer: ${timer.label}", timer != TimerOpt.OFF, gold, rim) { timer = when (timer) { TimerOpt.OFF -> TimerOpt.T3; TimerOpt.T3 -> TimerOpt.T10; TimerOpt.T10 -> TimerOpt.OFF } }
            }
            if (openStyleBar) {
                Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PhotoStyle.entries.forEach { st -> FilterChip(selected = cfg.style == st, onClick = { cfg = cfg.copy(style = st) }, label = { Text(st.label, fontSize = 11.sp) }) }
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 148.dp).fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (openSixDot) {
                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = glass), border = BorderStroke(1.dp, gold.copy(0.7f))) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("17 Pro Controls & Config (6-Dot)", color = gold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Text("Grid Garis Bantu", color = Color.White, fontSize = 12.sp); Switch(showGrid, { showGrid = it }) }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Text("Smooth HDR+ Post-Refine", color = Color.White, fontSize = 12.sp); Switch(postRefine, { postRefine = it; cfg = cfg.copy(hdrSmooth = it) }) }
                        Text("Exposure Tone: ${String.format(Locale.US, "%+.1f", toneEv)}", color = Color.White, fontSize = 11.sp)
                        Slider(value = ((toneEv + 2f) / 4f).coerceIn(0f, 1f), onValueChange = { toneEv = -2f + it * 4f })
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { cfg = Pro17Config() }) { Text("Reset 17 Pro", fontSize = 11.sp) }
                            Button(onClick = { configPicker.launch(arrayOf("*/*")) }) { Text("Muat Config File", fontSize = 11.sp) }
                        }
                    }
                }
            }
            if (mode == Pro17Mode.PORTRAIT) {
                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = glass), border = BorderStroke(1.dp, rim)) {
                    Column(Modifier.padding(10.dp)) {
                        Text("Portrait · Focus ${(pFocus * 100).roundToInt()}% · Depth ${(pDepth * 100).roundToInt()}% · Sharp ${(pSharp * 100).roundToInt()}%", color = gold, fontSize = 11.sp)
                        Slider(pFocus, { pFocus = it }); Slider(pDepth, { pDepth = it }); Slider(pSharp, { pSharp = it })
                    }
                }
            }
            if (mode == Pro17Mode.PRO) {
                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = glass), border = BorderStroke(1.dp, rim)) {
                    Column(Modifier.padding(10.dp)) {
                        Text("Pro · ISO ${proIso.roundToInt()} · WB ${proWbK.roundToInt()}K · EV ${String.format(Locale.US, "%+.1f", toneEv)}", color = gold, fontSize = 11.sp)
                        Slider(((proIso - 50f) / 3150f).coerceIn(0f, 1f), { proIso = 50f + it * 3150f }); Slider(((toneEv + 2f) / 4f).coerceIn(0f, 1f), { toneEv = -2f + it * 4f })
                    }
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).clip(RoundedCornerShape(22.dp)).background(glass).border(1.dp, rim, RoundedCornerShape(22.dp)).padding(top = 8.dp, bottom = 10.dp)) {
            LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(horizontal = 16.dp)) {
                items(Pro17Mode.entries) { item -> Text(item.label, color = if (mode == item) gold else Color.White.copy(0.75f), fontWeight = if (mode == item) FontWeight.Bold else FontWeight.Normal, fontSize = 13.sp, modifier = Modifier.clickable { mode = item }.padding(vertical = 4.dp)) }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton({ backCam = !backCam }, Modifier.size(48.dp).clip(CircleShape).background(Color.White.copy(0.14f)).border(1.dp, rim, CircleShape)) { Icon(Icons.Default.Refresh, "Switch", tint = Color.White) }
                val videoActive = mode == Pro17Mode.VIDEO || mode == Pro17Mode.SPATIAL
                Box(Modifier.size(76.dp).border(3.dp, Color.White.copy(0.92f), CircleShape).padding(6.dp).clip(CircleShape).background(if (isRecording || videoActive) Color(0xFFFF3B30L) else Color.White).clickable { if (videoActive) toggleVideo() else startShutter() }, contentAlignment = Alignment.Center) {
                    Icon(if (isRecording) Icons.Default.Close else if (videoActive) Icons.Default.Add else Icons.Default.PlayArrow, "Shutter", tint = if (isRecording || videoActive) Color.White else Color.Black, modifier = Modifier.size(28.dp))
                }
                IconButton({ openSixDot = !openSixDot; openStyleBar = false }, Modifier.size(48.dp).clip(CircleShape).background(if (openSixDot) gold else Color.White.copy(0.14f)).border(1.dp, rim, CircleShape)) {
                    val dotTint = if (openSixDot) Color.Black else Color.White
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) { repeat(3) { Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) { repeat(2) { Box(Modifier.size(4.dp).clip(CircleShape).background(dotTint)) } } } }
                }
            }
        }
    }
}

@Composable
private fun TopPill(label: String, active: Boolean, gold: Color, rim: Color, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = if (active) gold.copy(0.22f) else Color.White.copy(0.08f), border = BorderStroke(1.dp, if (active) gold else rim)) {
        Text(label, color = if (active) gold else Color.White, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
    }
}
