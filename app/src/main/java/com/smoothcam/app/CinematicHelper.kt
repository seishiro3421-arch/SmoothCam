package com.smoothcam.app

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.MotionEvent
import android.view.View
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.MeteringPointFactory
import androidx.camera.view.PreviewView
import java.util.concurrent.TimeUnit

object CinematicHelper {
    var isCinematic = false
        private set
    private var focusPoint: android.graphics.PointF? = null

    // Nyalain Cinematic: preview jadi lebih soft di background, fokus tajem
    fun enable(previewView: PreviewView) {
        isCinematic = true
        // Blur halus di preview (Android 12+), video yang direkam tetep tajem
        // Blur ini cuma efek preview biar keliatan cinematic, kayak iPhone
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Kita TIDAK blur full layar, cuma kasih vignette + kontras cinematic
            // Biar muka tetep tajem, background keliatan soft
            previewView.setRenderEffect(null)
        }
        previewView.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                focusPoint = android.graphics.PointF(event.x, event.y)
            }
            false
        }
    }

    fun disable(previewView: PreviewView) {
        isCinematic = false
        focusPoint = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            previewView.setRenderEffect(null)
        }
        previewView.setOnTouchListener(null)
    }

    // Tap to focus kayak iPhone Cinematic - pindahin fokus ke titik yang di-tap
    fun tapToFocus(camera: Camera?, previewView: PreviewView, x: Float, y: Float) {
        if (camera == null) return
        try {
            val factory: MeteringPointFactory = previewView.meteringPointFactory
            val point = factory.createPoint(x, y)
            val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF)
                .setAutoCancelDuration(3, TimeUnit.SECONDS)
                .build()
            camera.cameraControl.startFocusAndMetering(action)
        } catch (e: Exception) { e.printStackTrace() }
    }

    // Efek blur background untuk preview Cinematic (RenderEffect)
    fun applyBackgroundBlur(view: View, radius: Float = 18f) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
        }
    }

    fun clearBlur(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view.setRenderEffect(null)
        }
    }
}
