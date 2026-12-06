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
    SPATIAL("Spatial"), VIDEO("Video"), PHOTO("Photo"),
    PORTRAIT("Portrait"), NIGHT("Night"), PANO("Pano"), PRO("Pro")
}
enum class FrameRatio(val label: String, val ratio: Rational?) {
    R_3_5("3:5", Rational(3, 5)), R_9_16("9:16", Rational(9, 16)), FULL("Full", null)
}
enum class FlashModeOpt(val label: String) { AUTO("Auto"), ON("On"), OFF("Off") }
enum class PhotoStyle(val label: String, val sat: Float) {
    STANDARD("Standard", 1.05f), RICH("Rich Contrast", 1.09f),
    VIBRANT("Vibrant", 1.18f), WARM("Warm", 1.07f), COOL("Cool", 1.03f)
}
enum class ResFpsOpt(val label: String) { UHD_120("4K 120"), UHD_60("4K 60"), MP_24("24MP Pro"), MP_12("12MP") }
enum class TimerOpt(val label: String, val sec: Int) { OFF("Off", 0), T3("3s", 3), T10("10s", 10) }

data class Pro17Cfg(
    val name: String = "iPhone 17 Pro",
    val style: PhotoStyle = PhotoStyle.STANDARD,
    val resFps: ResFpsOpt = ResFpsOpt.UHD_120,
    val live: Boolean = true,
    val hdrSmooth: Boolean = true
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize(), color = Color.Black) { Cam17Root() }
            }
        }
    }
}

@Composable
fun Cam17Root() {
    val ctx = LocalContext.current
    val perms = remember {
        buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }.toTypedArray()
    }
    var ok by remember { mutableStateOf(perms.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }) }
    val req = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        ok = (r[Manifest.permission.CAMERA] == true || ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) &&
            (r[Manifest.permission.RECORD_AUDIO] == true || ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    LaunchedEffect(Unit) { if (!ok) req.launch(perms) }
    if (ok) Cam17Ui() else Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        Button(onClick = { req.launch(perms) }) { Text("Izinkan Kamera & Mikrofon") }
    }
}

private fun parseCfg(raw: String, fallback: String): Pro17Cfg {
    return try {
        val j = JSONObject(raw)
        val st = PhotoStyle.entries.firstOrNull { it.name.equals(j.optString("style", "STANDARD"), true) } ?: PhotoStyle.STANDARD
        Pro17Cfg(j.optString("name", fallback).ifBlank { fallback }, st, ResFpsOpt.UHD_120, j.optBoolean("live", true), j.optBoolean("hdrSmooth", true))
    } catch (_: Exception) { Pro17Cfg(name = fallback) }
}

private fun refinePhoto(bytes: ByteArray, cfg: Pro17Cfg, mode: Pro17Mode): ByteArray {
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return bytes
    val src = if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true).also { bmp.recycle() }
    val w = src.width; val h = src.height
    val base = if (w >= 900 && h >= 900 && cfg.hdrSmooth) {
        val half = Bitmap.createScaledBitmap(src, w / 2, h / 2, true)
        val up = Bitmap.createScaledBitmap(half, w, h, true); half.recycle()
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out); val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        c.drawBitmap(src, 0f, 0f, p); p.alpha = if (mode == Pro17Mode.NIGHT) 140 else 85; c.drawBitmap(up, 0f, 0f, p)
        up.recycle(); src.recycle(); out
    } else src

    val cm = ColorMatrix().apply { setSaturation(cfg.style.sat + if (mode == Pro17Mode.NIGHT) 0.04f else 0f) }
    val res = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    Canvas(res).drawBitmap(base, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { colorFilter = ColorMatrixColorFilter(cm) })
    base.recycle()
    val bos = ByteArrayOutputStream(); res.compress(Bitmap.CompressFormat.JPEG, 96, bos); res.recycle()
    return bos.toByteArray()
}

@SuppressLint("RestrictedApi", "UnsafeOptInUsageError")
@Composable
fun Cam17Ui() {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.PERFORMANCE } }
    val exec = remember { Executors.newSingleThreadExecutor() }
    val handler = remember { Handler(Looper.getMainLooper()) }

    var mode by remember { mutableStateOf(Pro17Mode.PHOTO) }
    var aspect by remember { mutableStateOf(FrameRatio.R_9_16) }
    var flash by remember { mutableStateOf(FlashModeOpt.AUTO) }
    var timer by remember { mutableStateOf(TimerOpt.OFF) }
    var cfg by remember { mutableStateOf(Pro17Cfg()) }
    var backCam by remember { mutableStateOf(true) }

    var zoom by remember { mutableFloatStateOf(1f) }
    var evTone by remember { mutableFloatStateOf(0f) }
    var pFocus by remember { mutableFloatStateOf(0.5f) }
    var pDepth by remember { mutableFloatStateOf(0.45f) }
    var pSharp by remember { mutableFloatStateOf(0.55f) }
    var iso by remember { mutableFloatStateOf(160f) }

    var showGrid by remember { mutableStateOf(true) }
    var refine by remember { mutableStateOf(true) }
    var cd by remember { mutableIntStateOf(0) }
    var openStyle by remember { mutableStateOf(false) }
    var openSixDot by remember { mutableStateOf(false) }

    var camRef by remember { mutableStateOf<Camera?>(null) }
    var imgCap by remember { mutableStateOf<ImageCapture?>(null) }
    var vidCap by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var rec by remember { mutableStateOf<Recording?>(null) }
    var recording by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            try {
                val txt = ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                cfg = parseCfg(txt, uri.lastPathSegment?.substringAfterLast("/") ?: "Custom Config")
                Toast.makeText(ctx, "Config: ${cfg.name}", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) { Toast.makeText(ctx, "Gagal baca config", Toast.LENGTH_SHORT).show() }
        }
    }

    val glass = Color(0xFF101318).copy(alpha = 0.52f)
    val rim = Color.White.copy(alpha = 0.22f)
    val gold = Color(0xFFFFD54F)

    LaunchedEffect(mode, aspect, flash, cfg, backCam, pFocus, pDepth, iso) {
        val fut = ProcessCameraProvider.getInstance(ctx)
        fut.addListener({
            val p = fut.get()
            val sel = if (backCam && p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            val ic = ImageCapture.Builder()
                .setCaptureMode(if (mode == Pro17Mode.PHOTO || mode == Pro17Mode.PORTRAIT || mode == Pro17Mode.NIGHT) ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY else ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setFlashMode(when (flash) { FlashModeOpt.AUTO -> ImageCapture.FLASH_MODE_AUTO; FlashModeOpt.ON -> ImageCapture.FLASH_MODE_ON; FlashModeOpt.OFF -> ImageCapture.FLASH_MODE_OFF })
                .build()
            val vc = VideoCapture.withOutput(Recorder.Builder().setQualitySelector(QualitySelector.fromOrderedList(listOf(Quality.UHD, Quality.FHD, Quality.HD), FallbackStrategy.higherQualityOrLowerThan(Quality.FHD))).build())
            val prev = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val vp = ViewPort.Builder(aspect.ratio ?: Rational(previewView.width.coerceAtLeast(9), previewView.height.coerceAtLeast(16)), previewView.display?.rotation ?: 0).build()
            val grp = UseCaseGroup.Builder().setViewPort(vp).addUseCase(prev).addUseCase(ic).addUseCase(vc).build()
            try {
                p.unbindAll()
                val cam = p.bindToLifecycle(owner, sel, grp)
                camRef = cam; imgCap = ic; vidCap = vc
                val zs = cam.cameraInfo.zoomState.value
                cam.cameraControl.setZoomRatio(zoom.coerceIn(zs?.minZoomRatio ?: 1f, zs?.maxZoomRatio ?: 8f))
                cam.cameraControl.setExposureCompensationIndex(evTone.roundToInt() + if (mode == Pro17Mode.NIGHT) 2 else 0)
                if (mode == Pro17Mode.PORTRAIT) cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(previewView.meteringPointFactory.createPoint(0.2f + pFocus * 0.6f, 0.25f + pDepth * 0.5f)).build())
                if (mode == Pro17Mode.PRO) {
                    val rng = Camera2CameraInfo.from(cam.cameraInfo).getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                    val sIso = rng?.let { iso.roundToInt().coerceIn(it.lower, it.upper) } ?: iso.roundToInt()
                    Camera2CameraControl.from(cam.cameraControl).addCaptureRequestOptions(CaptureRequestOptions.Builder().setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF).setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, sIso).build())
                }
            } catch (_: Exception) {}
        }, ContextCompat.getMainExecutor(ctx))
    }

    LaunchedEffect(zoom, evTone) {
        camRef?.let { cam ->
            val zs = cam.cameraInfo.zoomState.value
            cam.cameraControl.setZoomRatio(zoom.coerceIn(zs?.minZoomRatio ?: 1f, zs?.maxZoomRatio ?: 8f))
            cam.cameraControl.setExposureCompensationIndex(evTone.roundToInt() + if (mode == Pro17Mode.NIGHT) 2 else 0)
        }
    }

    fun saveImg(bytes: ByteArray, fname: String) {
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fname); put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) { put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SmoothCam17Pro"); put(MediaStore.Images.Media.IS_PENDING, 1) }
        }
        val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
        if (uri != null) {
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) { cv.clear(); cv.put(MediaStore.Images.Media.IS_PENDING, 0); ctx.contentResolver.update(uri, cv, null, null) }
        }
    }

    fun takeNow() {
        val ic = imgCap ?: return
        val fname = "iPhone17Pro_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val aCfg = cfg; val aMode = mode; val aRef = refine
        ic.takePicture(exec, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                try {
                    val b = image.planes[0].buffer; val raw = ByteArray(b.remaining()).also { b.get(it) }
                    saveImg(if (aRef) refinePhoto(raw, aCfg, aMode) else raw, fname)
                    ContextCompat.getMainExecutor(ctx).execute { Toast.makeText(ctx, "Tersimpan · ${aCfg.style.label}", Toast.LENGTH_SHORT).show() }
                } catch (_: Exception) { ContextCompat.getMainExecutor(ctx).execute { Toast.makeText(ctx, "Gagal simpan foto", Toast.LENGTH_SHORT).show() } }
                finally { image.close() }
            }
            override fun onError(e: ImageCaptureException) { ContextCompat.getMainExecutor(ctx).execute { Toast.makeText(ctx, "Gagal ambil foto", Toast.LENGTH_SHORT).show() } }
        })
    }

    fun onShutter() {
        if (cd > 0) return
        if (timer.sec > 0) {
            cd = timer.sec
            fun step() { if (cd <= 1) { cd = 0; takeNow() } else { cd -= 1; handler.postDelayed({ step() }, 1000L) } }
            handler.postDelayed({ step() }, 1000L)
        } else takeNow()
    }

    @SuppressLint("MissingPermission")
    fun onVideo() {
        if (recording && rec != null) { rec?.stop(); rec = null; recording = false; return }
        val vc = vidCap ?: return
        val fname = "iPhone17Pro_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val cv = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, fname); put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4"); if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SmoothCam17Pro") }
        val out = MediaStoreOutputOptions.Builder(ctx.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(cv).build()
        rec = vc.output.prepareRecording(ctx, out).withAudioEnabled().start(ContextCompat.getMainExecutor(ctx)) { ev ->
            when (ev) { is VideoRecordEvent.Start -> recording = true; is VideoRecordEvent.Finalize -> { recording = false; rec = null; if (!ev.hasError()) Toast.makeText(ctx, "Video tersimpan", Toast.LENGTH_SHORT).show() } }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentAlignment = Alignment.Center) {
            val fm = when (aspect) { FrameRatio.R_3_5 -> Modifier.fillMaxWidth().aspectRatio(3f / 5f); FrameRatio.R_9_16 -> Modifier.fillMaxWidth().aspectRatio(9f / 16f); FrameRatio.FULL -> Modifier.fillMaxSize() }
            Box(fm.clip(RoundedCornerShape(20.dp)).border(1.dp, rim, RoundedCornerShape(20.dp))) {
                AndroidView({ previewView }, Modifier.fillMaxSize())
                if (showGrid) Column(Modifier.fillMaxSize()) { repeat(2) { Box(Modifier.weight(1f).fillMaxWidth().border(0.5.dp, Color.White.copy(0.18f))) }; Box(Modifier.weight(1f).fillMaxWidth()) }
                Text("${mode.label} · ${cfg.resFps.label} · ${cfg.style.label}", color = gold, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.TopStart).padding(10.dp).clip(RoundedCornerShape(10.dp)).background(glass).border(0.5.dp, rim, RoundedCornerShape(10.dp)).padding(horizontal = 9.dp, vertical = 4.dp))
                if (cd > 0) Box(Modifier.fillMaxSize().background(Color.Black.copy(0.35f)), contentAlignment = Alignment.Center) { Text("$cd", color = gold, fontSize = 54.sp, fontWeight = FontWeight.Bold) }
                Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp).clip(RoundedCornerShape(20.dp)).background(glass).border(1.dp, rim, RoundedCornerShape(20.dp)).padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0.5f, 1f, 2f, 4f, 8f).forEach { z ->
                        val act = kotlin.math.abs(zoom - z) < 0.25f
                        Box(Modifier.size(34.dp).clip(CircleShape).background(if (act) gold else Color.White.copy(0.08f)).clickable { zoom = z }, contentAlignment = Alignment.Center) {
                            Text(if (z == 0.5f) "0.5x" else "${z.roundToInt()}x", color = if (act) Color.Black else Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
        Column(Modifier.align(Alignment.TopCenter).statusBarsPadding().fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).clip(RoundedCornerShape(18.dp)).background(glass).border(1.dp, rim, RoundedCornerShape(18.dp)).padding(8.dp)) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PillBtn("Flash: ${flash.label}", flash != FlashModeOpt.OFF, gold, rim) { flash = when (flash) { FlashModeOpt.AUTO -> FlashModeOpt.ON; FlashModeOpt.ON -> FlashModeOpt.OFF; FlashModeOpt.OFF -> FlashModeOpt.AUTO } }
                PillBtn(if (cfg.live) "Live ON" else "Live OFF", cfg.live, gold, rim) { cfg = cfg.copy(live = !cfg.live) }
                PillBtn("Style: ${cfg.style.label}", openStyle, gold, rim) { openStyle = !openStyle; openSixDot = false }
                PillBtn(cfg.resFps.label, false, gold, rim) { val all = ResFpsOpt.entries; cfg = cfg.copy(resFps = all[(all.indexOf(cfg.resFps) + 1) % all.size]) }
                PillBtn("Ratio: ${aspect.label}", false, gold, rim) { aspect = when (aspect) { FrameRatio.R_3_5 -> FrameRatio.R_9_16; FrameRatio.R_9_16 -> FrameRatio.FULL; FrameRatio.FULL -> FrameRatio.R_3_5 } }
                PillBtn("Timer: ${timer.label}", timer != TimerOpt.OFF, gold, rim) { timer = when (timer) { TimerOpt.OFF -> TimerOpt.T3; TimerOpt.T3 -> TimerOpt.T10; TimerOpt.T10 -> TimerOpt.OFF } }
            }
            if (openStyle) Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PhotoStyle.entries.forEach { st -> FilterChip(selected = cfg.style == st, onClick = { cfg = cfg.copy(style = st) }, label = { Text(st.label, fontSize = 11.sp) }) }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 148.dp).fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (openSixDot) {
                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = glass), border = BorderStroke(1.dp, gold.copy(0.7f))) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("17 Pro Controls & Config (6-Dot)", color = gold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Grid", color = Color.White, fontSize = 12.sp); Switch(showGrid, { showGrid = it }) }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("HDR+ Post-Refine", color = Color.White, fontSize = 12.sp); Switch(refine, { refine = it; cfg = cfg.copy(hdrSmooth = it) }) }
                        Slider(value = ((evTone + 2f) / 4f).coerceIn(0f, 1f), onValueChange = { evTone = -2f + it * 4f })
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { cfg = Pro17Cfg() }) { Text("Reset 17 Pro", fontSize = 11.sp) }
                            Button(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Muat Config", fontSize = 11.sp) }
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
                        Text("Pro · ISO ${iso.roundToInt()} · EV ${String.format(Locale.US, "%+.1f", evTone)}", color = gold, fontSize = 11.sp)
                        Slider(((iso - 50f) / 3150f).coerceIn(0f, 1f), { iso = 50f + it * 3150f })
                        Slider(((evTone + 2f) / 4f).coerceIn(0f, 1f), { evTone = -2f + it * 4f })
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
                val vidAct = mode == Pro17Mode.VIDEO || mode == Pro17Mode.SPATIAL
                Box(Modifier.size(76.dp).border(3.dp, Color.White.copy(0.92f), CircleShape).padding(6.dp).clip(CircleShape).background(if (recording || vidAct) Color(0xFFFF3B30L) else Color.White).clickable { if (vidAct) onVideo() else onShutter() }, contentAlignment = Alignment.Center) {
                    Icon(if (recording) Icons.Default.Close else if (vidAct) Icons.Default.Add else Icons.Default.PlayArrow, "Shutter", tint = if (recording || vidAct) Color.White else Color.Black, modifier = Modifier.size(28.dp))
                }
                IconButton({ openSixDot = !openSixDot; openStyle = false }, Modifier.size(48.dp).clip(CircleShape).background(if (openSixDot) gold else Color.White.copy(0.14f)).border(1.dp, rim, CircleShape)) {
                    val dc = if (openSixDot) Color.Black else Color.White
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) { repeat(3) { Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) { repeat(2) { Box(Modifier.size(4.dp).clip(CircleShape).background(dc)) } } } }
                }
            }
        }
    }
}

@Composable
private fun PillBtn(label: String, active: Boolean, gold: Color, rim: Color, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = if (active) gold.copy(0.22f) else Color.White.copy(0.08f), border = BorderStroke(1.dp, if (active) gold else rim)) {
        Text(label, color = if (active) gold else Color.White, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
    }
}
