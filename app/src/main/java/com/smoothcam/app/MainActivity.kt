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

enum class CameraMode(val label: String) {
    PHOTO("Foto"), CINEMATIC("Cinematic"), VIDEO("Video"),
    PORTRAIT("Potret"), NIGHT("Night"), PRO("Pro")
}

enum class AspectOpt(val label: String, val ratio: Rational?) {
    R_3_5("3:5", Rational(3, 5)), R_9_16("9:16", Rational(9, 16)), FULL("Full", null)
}

enum class FlashOpt(val label: String) { AUTO("Auto"), ON("On"), OFF("Off") }

data class CamConfig(
    val name: String = "13 Pro Max",
    val sat: Float = 1.06f,
    val contrast: Float = 1.04f,
    val warm: Float = 1.05f,
    val lift: Float = 8f,
    val hdrPlus: Boolean = true,
    val liveSmooth: Boolean = true
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize(), color = Color.Black) { SmoothCam13ProMaxRoot() }
            }
        }
    }
}

@Composable
fun SmoothCam13ProMaxRoot() {
    val context = LocalContext.current
    val perms = remember {
        buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }.toTypedArray()
    }
    var ok by remember {
        mutableStateOf(perms.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED })
    }
    val req = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        ok = (res[Manifest.permission.CAMERA] == true || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) &&
            (res[Manifest.permission.RECORD_AUDIO] == true || ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    LaunchedEffect(Unit) { if (!ok) req.launch(perms) }
    if (ok) Camera13ProMaxUi() else Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        Button(onClick = { req.launch(perms) }) { Text("Izinkan Kamera & Mikrofon") }
    }
}

private fun parseConfigFromText(raw: String, fallbackName: String): CamConfig {
    return try {
        val obj = JSONObject(raw)
        CamConfig(
            name = obj.optString("name", fallbackName).ifBlank { fallbackName },
            sat = obj.optDouble("saturation", 1.06).toFloat().coerceIn(0.5f, 1.8f),
            contrast = obj.optDouble("contrast", 1.04).toFloat().coerceIn(0.6f, 1.6f),
            warm = obj.optDouble("warmth", 1.05).toFloat().coerceIn(0.7f, 1.4f),
            lift = obj.optDouble("lift", 8.0).toFloat().coerceIn(-25f, 35f),
            hdrPlus = obj.optBoolean("hdrPlus", true),
            liveSmooth = obj.optBoolean("liveSmooth", true)
        )
    } catch (_: Exception) {
        val satMatch = Regex("saturation[\"']?\\s*[:=]\\s*([0-9.]+)").find(raw)?.groupValues?.getOrNull(1)?.toFloatOrNull()
        val conMatch = Regex("contrast[\"']?\\s*[:=]\\s*([0-9.]+)").find(raw)?.groupValues?.getOrNull(1)?.toFloatOrNull()
        val warmMatch = Regex("warmth[\"']?\\s*[:=]\\s*([0-9.]+)").find(raw)?.groupValues?.getOrNull(1)?.toFloatOrNull()
        CamConfig(
            name = fallbackName,
            sat = (satMatch ?: 1.06f).coerceIn(0.5f, 1.8f),
            contrast = (conMatch ?: 1.04f).coerceIn(0.6f, 1.6f),
            warm = (warmMatch ?: 1.05f).coerceIn(0.7f, 1.4f),
            lift = 8f,
            hdrPlus = true,
            liveSmooth = true
        )
    }
}

private fun process13ProMaxPhoto(
    rawBytes: ByteArray,
    cfg: CamConfig,
    mode: CameraMode,
    sharpness: Float
): ByteArray {
    val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return rawBytes
    val base = if (decoded.config == Bitmap.Config.ARGB_8888) decoded else decoded.copy(Bitmap.Config.ARGB_8888, true).also { decoded.recycle() }

    val w = base.width
    val h = base.height
    val denoised = if (w >= 800 && h >= 800) {
        val small = Bitmap.createScaledBitmap(base, w / 2, h / 2, true)
        val back = Bitmap.createScaledBitmap(small, w, h, true)
        small.recycle()
        val merged = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(merged)
        val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        c.drawBitmap(base, 0f, 0f, p)
        p.alpha = if (mode == CameraMode.NIGHT) 145 else 95
        c.drawBitmap(back, 0f, 0f, p)
        back.recycle()
        base.recycle()
        merged
    } else {
        base
    }

    val sat = cfg.sat + if (mode == CameraMode.NIGHT) 0.04f else 0f
    val cVal = (cfg.contrast + (sharpness - 0.5f) * 0.12f).coerceIn(0.75f, 1.35f)
    val offset = (1f - cVal) * 128f + (if (cfg.hdrPlus) cfg.lift else 0f)
    val warmVal = cfg.warm

    val cm = ColorMatrix().apply { setSaturation(sat) }
    cm.postConcat(
        ColorMatrix(
            floatArrayOf(
                cVal, 0f, 0f, 0f, offset,
                0f, cVal, 0f, 0f, offset,
                0f, 0f, cVal, 0f, offset,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )
    cm.postConcat(
        ColorMatrix(
            floatArrayOf(
                warmVal, 0f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f, 0f,
                0f, 0f, (2f - warmVal).coerceIn(0.75f, 1.3f), 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )

    val outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    Canvas(outBmp).drawBitmap(
        denoised,
        0f,
        0f,
        Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { colorFilter = ColorMatrixColorFilter(cm) }
    )
    denoised.recycle()

    val bos = ByteArrayOutputStream()
    outBmp.compress(Bitmap.CompressFormat.JPEG, 96, bos)
    outBmp.recycle()
    return bos.toByteArray()
}

@SuppressLint("RestrictedApi", "UnsafeOptInUsageError")
@Composable
fun Camera13ProMaxUi() {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.PERFORMANCE }
    }
    val photoExec = remember { Executors.newSingleThreadExecutor() }

    var mode by remember { mutableStateOf(CameraMode.PHOTO) }
    var aspect by remember { mutableStateOf(AspectOpt.R_9_16) }
    var flash by remember { mutableStateOf(FlashOpt.AUTO) }
    var cfg by remember { mutableStateOf(CamConfig()) }
    var backCam by remember { mutableStateOf(true) }

    var openSettings by remember { mutableStateOf(false) }
    var openConfig by remember { mutableStateOf(false) }
    var openSixDot by remember { mutableStateOf(false) }

    var showGrid by remember { mutableStateOf(true) }
    var postEnhance by remember { mutableStateOf(true) }
    var isProcessing by remember { mutableStateOf(false) }

    var pFocus by remember { mutableFloatStateOf(0.5f) }
    var pDist by remember { mutableFloatStateOf(0.45f) }
    var pSharp by remember { mutableFloatStateOf(0.56f) }

    var iso by remember { mutableFloatStateOf(160f) }
    var wbK by remember { mutableFloatStateOf(5500f) }
    var ev by remember { mutableIntStateOf(0) }

    var imgCap by remember { mutableStateOf<ImageCapture?>(null) }
    var vidCap by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var rec by remember { mutableStateOf<Recording?>(null) }
    var recording by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            try {
                val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                val fileName = uri.lastPathSegment?.substringAfterLast("/") ?: "Custom Config"
                cfg = parseConfigFromText(text, fileName)
                Toast.makeText(context, "Config dimuat: ${cfg.name}", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(context, "Gagal membaca file config", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val glassBg = Color(0xFF10141B).copy(alpha = 0.50f)
    val glassBorder = Color.White.copy(alpha = 0.22f)
    val accent = Color(0xFFFFD54F)

    LaunchedEffect(mode, aspect, flash, cfg, backCam, ev, pFocus) {
        val fut = ProcessCameraProvider.getInstance(context)
        fut.addListener({
            val provider = fut.get()
            val sel = if (backCam && provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            val ic = ImageCapture.Builder()
                .setCaptureMode(if (mode == CameraMode.PHOTO || mode == CameraMode.PORTRAIT || mode == CameraMode.NIGHT) ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY else ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setFlashMode(when (flash) { FlashOpt.AUTO -> ImageCapture.FLASH_MODE_AUTO; FlashOpt.ON -> ImageCapture.FLASH_MODE_ON; FlashOpt.OFF -> ImageCapture.FLASH_MODE_OFF })
                .build()
            val vc = VideoCapture.withOutput(
                Recorder.Builder().setQualitySelector(QualitySelector.fromOrderedList(listOf(Quality.UHD, Quality.FHD, Quality.HD), FallbackStrategy.higherQualityOrLowerThan(Quality.FHD))).build()
            )
            val prev = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val vp = ViewPort.Builder(aspect.ratio ?: Rational(previewView.width.coerceAtLeast(9), previewView.height.coerceAtLeast(16)), previewView.display?.rotation ?: 0).build()
            val group = UseCaseGroup.Builder().setViewPort(vp).addUseCase(prev).addUseCase(ic).addUseCase(vc).build()
            try {
                provider.unbindAll()
                val cam = provider.bindToLifecycle(owner, sel, group)
                imgCap = ic; vidCap = vc
                cam.cameraControl.setExposureCompensationIndex(when (mode) { CameraMode.NIGHT -> 2; CameraMode.CINEMATIC -> if (cfg.hdrPlus) 1 else 0; CameraMode.PRO -> ev; else -> 0 })
                if (mode == CameraMode.PORTRAIT) {
                    cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(previewView.meteringPointFactory.createPoint(0.2f + pFocus * 0.6f, 0.25f + pDist * 0.5f)).build())
                }
                if (mode == CameraMode.PRO) {
                    val range = Camera2CameraInfo.from(cam.cameraInfo).getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                    val sIso = range?.let { iso.roundToInt().coerceIn(it.lower, it.upper) } ?: iso.roundToInt()
                    Camera2CameraControl.from(cam.cameraControl).addCaptureRequestOptions(
                        CaptureRequestOptions.Builder().setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF).setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, sIso).build()
                    )
                }
            } catch (_: Exception) {}
        }, ContextCompat.getMainExecutor(context))
    }

    fun savePhoto(bytes: ByteArray, fileName: String) {
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SmoothCam")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
        if (uri != null) {
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cv.clear(); cv.put(MediaStore.Images.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, cv, null, null)
            }
        }
    }

    fun snapPhoto() {
        val ic = imgCap ?: return
        val name = "SmoothCam_13PM_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val aCfg = cfg; val aMode = mode; val aSharp = pSharp; val aEnh = postEnhance
        ic.takePicture(photoExec, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                try {
                    val buf = image.planes[0].buffer
                    val raw = ByteArray(buf.remaining()).also { buf.get(it) }
                    val finalBytes = if (aEnh) process13ProMaxPhoto(raw, aCfg, aMode, aSharp) else raw
                    savePhoto(finalBytes, name)
                    ContextCompat.getMainExecutor(context).execute {
                        isProcessing = false
                        Toast.makeText(context, "Tersimpan (${aCfg.name})", Toast.LENGTH_SHORT).show()
                    }
                } catch (_: Exception) {
                    ContextCompat.getMainExecutor(context).execute { isProcessing = false; Toast.makeText(context, "Gagal proses foto", Toast.LENGTH_SHORT).show() }
                } finally { image.close() }
            }
            override fun onError(exception: ImageCaptureException) {
                ContextCompat.getMainExecutor(context).execute { isProcessing = false; Toast.makeText(context, "Gagal ambil foto", Toast.LENGTH_SHORT).show() }
            }
        })
        isProcessing = aEnh
    }

    @SuppressLint("MissingPermission")
    fun toggleRec() {
        if (recording && rec != null) { rec?.stop(); rec = null; recording = false; return }
        val vc = vidCap ?: return
        val name = "SmoothCam_13PM_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SmoothCam")
        }
        val out = MediaStoreOutputOptions.Builder(context.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(cv).build()
        rec = vc.output.prepareRecording(context, out).withAudioEnabled().start(ContextCompat.getMainExecutor(context)) { evnt ->
            when (evnt) {
                is VideoRecordEvent.Start -> recording = true
                is VideoRecordEvent.Finalize -> { recording = false; rec = null; if (!evnt.hasError()) Toast.makeText(context, "Video tersimpan", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentAlignment = Alignment.Center) {
            val m = when (aspect) { AspectOpt.R_3_5 -> Modifier.fillMaxWidth().aspectRatio(3f / 5f); AspectOpt.R_9_16 -> Modifier.fillMaxWidth().aspectRatio(9f / 16f); AspectOpt.FULL -> Modifier.fillMaxSize() }
            Box(m.clip(RoundedCornerShape(18.dp)).border(1.dp, glassBorder, RoundedCornerShape(18.dp))) {
                AndroidView({ previewView }, Modifier.fillMaxSize())
                if (showGrid) {
                    Column(Modifier.fillMaxSize()) {
                        repeat(2) { Box(Modifier.weight(1f).fillMaxWidth().border(0.5.dp, Color.White.copy(0.18f))) }
                        Box(Modifier.weight(1f).fillMaxWidth())
                    }
                }
                Text(
                    text = mode.label + " · " + cfg.name + " · " + aspect.label + if (isProcessing) " · Proses..." else "",
                    color = accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp).clip(RoundedCornerShape(10.dp)).background(glassBg).border(0.5.dp, glassBorder, RoundedCornerShape(10.dp)).padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }
        }

        Column(Modifier.align(Alignment.TopCenter).statusBarsPadding().fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).clip(RoundedCornerShape(18.dp)).background(glassBg).border(1.dp, glassBorder, RoundedCornerShape(18.dp)).padding(8.dp)) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GlassChip("Pengaturan", openSettings, accent, glassBorder) { openSettings = !openSettings; openConfig = false; openSixDot = false }
                GlassChip(if (cfg.liveSmooth) "Live: 13 Pro" else "Live: Off", cfg.liveSmooth, accent, glassBorder) { cfg = cfg.copy(liveSmooth = !cfg.liveSmooth) }
                GlassChip("Ukuran: " + aspect.label, false, accent, glassBorder) { aspect = when (aspect) { AspectOpt.R_3_5 -> AspectOpt.R_9_16; AspectOpt.R_9_16 -> AspectOpt.FULL; AspectOpt.FULL -> AspectOpt.R_3_5 } }
                GlassChip("Flash: " + flash.label, flash != FlashOpt.OFF, accent, glassBorder) { flash = when (flash) { FlashOpt.AUTO -> FlashOpt.ON; FlashOpt.ON -> FlashOpt.OFF; FlashOpt.OFF -> FlashOpt.AUTO } }
                GlassChip("Config: " + cfg.name, openConfig, accent, glassBorder) { openConfig = !openConfig; openSettings = false; openSixDot = false }
            }
            if (openConfig) {
                Card(Modifier.padding(top = 8.dp), shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = glassBg), border = BorderStroke(1.dp, glassBorder)) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Kontras Pas 13 Pro Max & Config File", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { cfg = CamConfig() }) { Text("13 Pro Max", fontSize = 11.sp) }
                            Button(onClick = { filePicker.launch(arrayOf("*/*")) }) { Text("Muat File Config", fontSize = 11.sp) }
                        }
                        Text("Kontras: ${cfg.contrast} · Sat: ${cfg.sat} · HDR+: ${cfg.hdrPlus}", color = Color.White.copy(0.78f), fontSize = 11.sp)
                    }
                }
            }
            if (openSettings) {
                Card(Modifier.padding(top = 8.dp), shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = glassBg), border = BorderStroke(1.dp, glassBorder)) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Text("Sempurnakan Foto Setelah Jepret", color = Color.White, fontSize = 12.sp); Switch(postEnhance, { postEnhance = it }) }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Text("Grid Garis Bantu", color = Color.White, fontSize = 12.sp); Switch(showGrid, { showGrid = it }) }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Text("HDR+ Smooth", color = Color.White, fontSize = 12.sp); Switch(cfg.hdrPlus, { cfg = cfg.copy(hdrPlus = it) }) }
                    }
                }
            }
        }

        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 142.dp).fillMaxWidth().padding(horizontal = 12.dp)) {
            if (openSixDot) {
                Card(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = glassBg), border = BorderStroke(1.dp, accent.copy(0.7f))) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Menu Cepat (6-Dot)", color = accent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Text("Post-Enhance Anti-Pixel", color = Color.White, fontSize = 12.sp); Switch(postEnhance, { postEnhance = it }) }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Text("Live 13 Pro Smooth", color = Color.White, fontSize = 12.sp); Switch(cfg.liveSmooth, { cfg = cfg.copy(liveSmooth = it) }) }
                        Button(onClick = { filePicker.launch(arrayOf("*/*")) }) { Text("Pasang Config dari File (.json/.txt)", fontSize = 11.sp) }
                    }
                }
            }
            if (mode == CameraMode.PORTRAIT) {
                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = glassBg), border = BorderStroke(1.dp, glassBorder)) {
                    Column(Modifier.padding(10.dp)) {
                        Text("Potret · Fokus ${(pFocus * 100).roundToInt()}% · Jarak ${(pDist * 100).roundToInt()}% · Tajam ${(pSharp * 100).roundToInt()}%", color = accent, fontSize = 11.sp)
                        Slider(pFocus, { pFocus = it }); Slider(pDist, { pDist = it }); Slider(pSharp, { pSharp = it })
                    }
                }
            }
            if (mode == CameraMode.PRO) {
                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = glassBg), border = BorderStroke(1.dp, glassBorder)) {
                    Column(Modifier.padding(10.dp)) {
                        Text("Pro · ISO ${iso.roundToInt()} · WB ${wbK.roundToInt()}K · EV $ev", color = accent, fontSize = 11.sp)
                        Slider(((iso - 100f) / 3100f).coerceIn(0f, 1f), { iso = 100f + it * 3100f })
                        Slider(((wbK - 2800f) / 5200f).coerceIn(0f, 1f), { wbK = 2800f + it * 5200f })
                    }
                }
            }
        }

        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).clip(RoundedCornerShape(22.dp)).background(glassBg).border(1.dp, glassBorder, RoundedCornerShape(22.dp)).padding(top = 8.dp, bottom = 10.dp)) {
            LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(horizontal = 16.dp)) {
                items(CameraMode.entries) { item -> Text(item.label, color = if (mode == item) accent else Color.White.copy(0.78f), fontWeight = if (mode == item) FontWeight.Bold else FontWeight.Normal, fontSize = 13.sp, modifier = Modifier.clickable { mode = item }.padding(vertical = 4.dp)) }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton({ backCam = !backCam }, Modifier.size(48.dp).clip(CircleShape).background(Color.White.copy(0.14f)).border(1.dp, glassBorder, CircleShape)) { Icon(Icons.Default.Refresh, "Switch", tint = Color.White) }
                val isVid = mode == CameraMode.CINEMATIC || mode == CameraMode.VIDEO
                Box(Modifier.size(76.dp).border(3.dp, Color.White.copy(0.9f), CircleShape).padding(6.dp).clip(CircleShape).background(if (recording || isVid) Color(0xFFE53935) else Color.White).clickable { if (isVid) toggleRec() else snapPhoto() }, contentAlignment = Alignment.Center) {
                    Icon(if (recording) Icons.Default.Close else if (isVid) Icons.Default.Add else Icons.Default.PlayArrow, "Shutter", tint = if (recording || isVid) Color.White else Color.Black, modifier = Modifier.size(28.dp))
                }
                IconButton({ openSixDot = !openSixDot; openConfig = false; openSettings = false }, Modifier.size(48.dp).clip(CircleShape).background(if (openSixDot) accent else Color.White.copy(0.14f)).border(1.dp, glassBorder, CircleShape)) {
                    val dotColor = if (openSixDot) Color.Black else Color.White
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        repeat(3) { Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) { repeat(2) { Box(Modifier.size(4.dp).clip(CircleShape).background(dotColor)) } } }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassChip(label: String, active: Boolean, accent: Color, borderColor: Color, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = if (active) accent.copy(0.22f) else Color.White.copy(0.08f), border = BorderStroke(1.dp, if (active) accent else borderColor)) {
        Text(label, color = if (active) accent else Color.White, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
    }
}
