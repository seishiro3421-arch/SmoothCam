package com.smoothcam.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Rational
import android.view.View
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
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.roundToInt

enum class CameraMode(val label: String) {
    PHOTO("Foto"), CINEMATIC("Cinematic"), VIDEO("Video"),
    PORTRAIT("Potret"), NIGHT("Night"), PRO("Pro")
}
enum class AspectOpt(val label: String, val ratio: Rational?) {
    R_3_5("3:5", Rational(3, 5)), R_9_16("9:16", Rational(9, 16)), FULL("Full", null)
}
enum class FlashOpt(val label: String) { AUTO("Auto"), ON("On"), OFF("Off") }
enum class ConfigOpt(val label: String, val sat: Float, val warm: Float) {
    IPHONE("iPhone", 1.08f, 1.06f), SAMSUNG("Samsung", 1.22f, 1.02f), VIVO("Vivo", 1.12f, 1.08f)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize(), color = Color.Black) { SmoothCamRoot() }
            }
        }
    }
}

@Composable
fun SmoothCamRoot() {
    val context = LocalContext.current
    val perms = remember {
        buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }.toTypedArray()
    }
    var ok by remember { mutableStateOf(perms.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) }
    val req = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        ok = (res[Manifest.permission.CAMERA] == true || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) &&
            (res[Manifest.permission.RECORD_AUDIO] == true || ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    LaunchedEffect(Unit) { if (!ok) req.launch(perms) }
    if (ok) CameraUi() else Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        Button(onClick = { req.launch(perms) }) { Text("Izinkan Kamera & Mikrofon") }
    }
}

@SuppressLint("RestrictedApi", "UnsafeOptInUsageError")
@Composable
fun CameraUi() {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context) }

    var mode by remember { mutableStateOf(CameraMode.PHOTO) }
    var aspect by remember { mutableStateOf(AspectOpt.R_9_16) }
    var flash by remember { mutableStateOf(FlashOpt.AUTO) }
    var liveSmooth by remember { mutableStateOf(true) }
    var cfg by remember { mutableStateOf(ConfigOpt.IPHONE) }
    var backCam by remember { mutableStateOf(true) }

    var openSettings by remember { mutableStateOf(false) }
    var openConfig by remember { mutableStateOf(false) }
    var openSixDot by remember { mutableStateOf(false) }

    var showGrid by remember { mutableStateOf(true) }
    var hdrPlus by remember { mutableStateOf(true) }

    var pFocus by remember { mutableFloatStateOf(0.5f) }
    var pDist by remember { mutableFloatStateOf(0.45f) }
    var pSharp by remember { mutableFloatStateOf(0.65f) }

    var iso by remember { mutableFloatStateOf(400f) }
    var wbK by remember { mutableFloatStateOf(5500f) }
    var ev by remember { mutableIntStateOf(0) }

    var imgCap by remember { mutableStateOf<ImageCapture?>(null) }
    var vidCap by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var rec by remember { mutableStateOf<Recording?>(null) }
    var recording by remember { mutableStateOf(false) }

    fun updateGrade() {
        val cm = ColorMatrix().apply { setSaturation(cfg.sat * if (mode == CameraMode.CINEMATIC) 1.05f else 1f) }
        val w = cfg.warm + ((wbK - 5500f) / 10000f)
        cm.postConcat(ColorMatrix(floatArrayOf(w,0f,0f,0f,0f, 0f,1f,0f,0f,0f, 0f,0f,2f-w,0f,0f, 0f,0f,0f,1f,0f)))
        previewView.setLayerType(View.LAYER_TYPE_HARDWARE, Paint().apply { colorFilter = ColorMatrixColorFilter(cm) })
    }

    LaunchedEffect(mode, aspect, flash, cfg, backCam, hdrPlus, ev, pFocus) {
        updateGrade()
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
                cam.cameraControl.setExposureCompensationIndex(when (mode) { CameraMode.NIGHT -> 2; CameraMode.CINEMATIC -> if (hdrPlus) 1 else 0; CameraMode.PRO -> ev; else -> 0 })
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

    fun snapPhoto() {
        val ic = imgCap ?: return
        val name = "SmoothCam_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SmoothCam")
        }
        val opt = ImageCapture.OutputFileOptions.Builder(context.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv).build()
        ic.takePicture(opt, ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(r: ImageCapture.OutputFileResults) { Toast.makeText(context, "Foto tersimpan" + if (liveSmooth) " (Live)" else "", Toast.LENGTH_SHORT).show() }
            override fun onError(e: ImageCaptureException) { Toast.makeText(context, "Gagal foto", Toast.LENGTH_SHORT).show() }
        })
    }

    @SuppressLint("MissingPermission")
    fun toggleRec() {
        if (recording && rec != null) { rec?.stop(); rec = null; recording = false; return }
        val vc = vidCap ?: return
        val name = "SmoothCam_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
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
            val m = when (aspect) {
                AspectOpt.R_3_5 -> Modifier.fillMaxWidth().aspectRatio(3f / 5f)
                AspectOpt.R_9_16 -> Modifier.fillMaxWidth().aspectRatio(9f / 16f)
                AspectOpt.FULL -> Modifier.fillMaxSize()
            }
            Box(m.clip(RoundedCornerShape(12.dp))) {
                AndroidView({ previewView }, Modifier.fillMaxSize())
                if (showGrid) {
                    Column(Modifier.fillMaxSize()) {
                        repeat(2) { Box(Modifier.weight(1f).fillMaxWidth().border(0.5.dp, Color.White.copy(0.2f))) }
                        Box(Modifier.weight(1f).fillMaxWidth())
                    }
                }
                Text(mode.label + " · " + cfg.label + " · " + aspect.label, color = Color(0xFFFFC107), fontSize = 11.sp, modifier = Modifier.align(Alignment.TopStart).padding(10.dp).background(Color.Black.copy(0.55f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp))
            }
        }

        Column(Modifier.align(Alignment.TopCenter).statusBarsPadding().fillMaxWidth().background(Color.Black.copy(0.65f)).padding(8.dp)) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ChipBtn("Pengaturan", openSettings) { openSettings = !openSettings; openConfig = false; openSixDot = false }
                ChipBtn(if (liveSmooth) "Live: 13 Pro" else "Live: Off", liveSmooth) { liveSmooth = !liveSmooth }
                ChipBtn("Ukuran: " + aspect.label, false) { aspect = when (aspect) { AspectOpt.R_3_5 -> AspectOpt.R_9_16; AspectOpt.R_9_16 -> AspectOpt.FULL; AspectOpt.FULL -> AspectOpt.R_3_5 } }
                ChipBtn("Flash: " + flash.label, flash != FlashOpt.OFF) { flash = when (flash) { FlashOpt.AUTO -> FlashOpt.ON; FlashOpt.ON -> FlashOpt.OFF; FlashOpt.OFF -> FlashOpt.AUTO } }
                ChipBtn("Config: " + cfg.label, openConfig) { openConfig = !openConfig; openSettings = false; openSixDot = false }
            }
            if (openConfig) {
                Card(Modifier.padding(top = 6.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF161616))) {
                    Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ConfigOpt.entries.forEach { FilterChip(selected = cfg == it, onClick = { cfg = it }, label = { Text(it.label) }) }
                    }
                }
            }
            if (openSettings) {
                Card(Modifier.padding(top = 6.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF161616))) {
                    Column(Modifier.padding(10.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Grid", color = Color.White, fontSize = 12.sp); Switch(showGrid, { showGrid = it }) }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("HDR+ & Smooth 4K 120fps", color = Color.White, fontSize = 12.sp); Switch(hdrPlus, { hdrPlus = it }) }
                    }
                }
            }
        }

        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 140.dp).fillMaxWidth().padding(horizontal = 12.dp)) {
            if (openSixDot) {
                Card(Modifier.fillMaxWidth().padding(bottom = 8.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF181818)), border = BorderStroke(1.dp, Color(0xFFFFC107))) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Fitur Cepat (6-Dot)", color = Color(0xFFFFC107), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Live iPhone 13 Pro Smooth", color = Color.White, fontSize = 12.sp); Switch(liveSmooth, { liveSmooth = it }) }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("HDR+ Smooth", color = Color.White, fontSize = 12.sp); Switch(hdrPlus, { hdrPlus = it }) }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ConfigOpt.entries.forEach { FilterChip(selected = cfg == it, onClick = { cfg = it }, label = { Text(it.label, fontSize = 11.sp) }) }
                        }
                    }
                }
            }
            if (mode == CameraMode.PORTRAIT) {
                Card(colors = CardDefaults.cardColors(containerColor = Color.Black.copy(0.75f))) {
                    Column(Modifier.padding(10.dp)) {
                        Text("Potret · Fokus ${(pFocus*100).roundToInt()}% · Jarak ${(pDist*100).roundToInt()}% · Tajam ${(pSharp*100).roundToInt()}%", color = Color(0xFFFFC107), fontSize = 11.sp)
                        Slider(pFocus, { pFocus = it }); Slider(pDist, { pDist = it }); Slider(pSharp, { pSharp = it })
                    }
                }
            }
            if (mode == CameraMode.PRO) {
                Card(colors = CardDefaults.cardColors(containerColor = Color.Black.copy(0.75f))) {
                    Column(Modifier.padding(10.dp)) {
                        Text("Pro · ISO ${iso.roundToInt()} · WB ${wbK.roundToInt()}K · EV $ev", color = Color(0xFFFFC107), fontSize = 11.sp)
                        Slider(((iso - 100f) / 3100f).coerceIn(0f, 1f), { iso = 100f + it * 3100f })
                        Slider(((wbK - 2800f) / 5200f).coerceIn(0f, 1f), { wbK = 2800f + it * 5200f; updateGrade() })
                    }
                }
            }
        }

        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().fillMaxWidth().background(Color.Black.copy(0.82f)).padding(top = 8.dp, bottom = 10.dp)) {
            LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(horizontal = 16.dp)) {
                items(CameraMode.entries) { item ->
                    Text(item.label, color = if (mode == item) Color(0xFFFFC107) else Color.White.copy(0.75f), fontWeight = if (mode == item) FontWeight.Bold else FontWeight.Normal, fontSize = 13.sp, modifier = Modifier.clickable { mode = item }.padding(vertical = 4.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton({ backCam = !backCam }, Modifier.size(48.dp).background(Color.White.copy(0.15f), CircleShape)) {
                    Icon(Icons.Default.Refresh, "Switch", tint = Color.White)
                }
                val isVid = mode == CameraMode.CINEMATIC || mode == CameraMode.VIDEO
                Box(Modifier.size(76.dp).border(4.dp, Color.White, CircleShape).padding(6.dp).clip(CircleShape).background(if (recording || isVid) Color(0xFFE53935) else Color.White).clickable { if (isVid) toggleRec() else snapPhoto() }, contentAlignment = Alignment.Center) {
                    Icon(if (recording) Icons.Default.Close else if (isVid) Icons.Default.Add else Icons.Default.PlayArrow, "Shutter", tint = if (recording || isVid) Color.White else Color.Black, modifier = Modifier.size(28.dp))
                }
                IconButton({ openSixDot = !openSixDot; openConfig = false; openSettings = false }, Modifier.size(48.dp).background(if (openSixDot) Color(0xFFFFC107) else Color.White.copy(0.15f), CircleShape)) {
                    val dotColor = if (openSixDot) Color.Black else Color.White
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        repeat(3) {
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                repeat(2) {
                                    Box(Modifier.size(4.dp).clip(CircleShape).background(dotColor))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChipBtn(label: String, active: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = if (active) Color(0xFFFFC107).copy(0.22f) else Color.White.copy(0.1f), border = BorderStroke(1.dp, if (active) Color(0xFFFFC107) else Color.White.copy(0.22f))) {
        Text(label, color = if (active) Color(0xFFFFC107) else Color.White, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
    }
}
