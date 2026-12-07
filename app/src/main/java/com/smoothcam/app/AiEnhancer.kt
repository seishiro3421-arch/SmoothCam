package com.smoothcam.app
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
object AiEnhancer {
    fun enhance(src: Bitmap): Bitmap {
        var out = denoise(src)
        out = upscale(out, 1.5f)
        out = clarity(out)
        return out
    }
    private fun denoise(src: Bitmap): Bitmap {
        val blurred = Bitmap.createScaledBitmap(src, src.width / 2, src.height / 2, true)
        return Bitmap.createScaledBitmap(blurred, src.width, src.height, true)
    }
    private fun upscale(src: Bitmap, scale: Float): Bitmap {
        return Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true)
    }
    private fun clarity(src: Bitmap): Bitmap {
        val out = src.copy(src.config ?: Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val paint = Paint()
        val matrix = ColorMatrix()
        matrix.setSaturation(1.1f)
        paint.colorFilter = ColorMatrixColorFilter(matrix)
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }
}
