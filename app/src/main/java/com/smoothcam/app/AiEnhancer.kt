package com.smoothcam.app
import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.max
import kotlin.math.min

object AiEnhancer {
    // MODE UTAMA: Bikin Jernih + HD
    fun enhance(input: Bitmap): Bitmap {
        // 1. DENOISE dulu: ilangin bintik-bintik / noise
        var bmp = denoise(input)
        // 2. UPSCALE 2x: biar jadi HD (misal 1080p -> 2160p)
        bmp = upscale2x(bmp)
        // 3. DEBLUR + DETAIL: bikin tajem kayak HD
        bmp = deblurHD(bmp)
        // 4. AUTO HDR + JERNIH: warna + kontras otomatis
        bmp = autoClear(bmp)
        return bmp
    }

    // --- 1. DENOISE: rata-ratain pixel tetangga biar bersih tapi pinggiran tetep tajem ---
    private fun denoise(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val px = IntArray(w*h); src.getPixels(px, 0, w, 0, 0, w, h)
        val res = px.copyOf()
        for (y in 1 until h-1) for (x in 1 until w-1) {
            val i = y*w+x
            // Median-ish: ambil rata-rata 5 pixel, tapi kalau beda jauh sama pusat, jangan diikutin (biar pinggiran gak blur)
            var sr=0; var sg=0; var sb=0; var cnt=0
            val cr = Color.red(px[i]); val cg = Color.green(px[i]); val cb = Color.blue(px[i])
            val list = intArrayOf(i, i-1, i+1, i-w, i+w)
            for (j in list) {
                val r = Color.red(px[j]); val g = Color.green(px[j]); val b = Color.blue(px[j])
                val diff = kotlin.math.abs(r-cr) + kotlin.math.abs(g-cg) + kotlin.math.abs(b-cb)
                if (diff < 60) { sr+=r; sg+=g; sb+=b; cnt++ }
            }
            if (cnt > 0) res[i] = Color.argb(255, sr/cnt, sg/cnt, sb/cnt)
        }
        out.setPixels(res, 0, w, 0, 0, w, h)
        return out
    }

    // --- 2. UPSCALE 2x HD: tiap 1 pixel jadi 4 pixel, dihalusin biar gak kotak-kotak ---
    private fun upscale2x(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val nw = w * 2; val nh = h * 2
        val out = Bitmap.createBitmap(nw, nh, Bitmap.Config.ARGB_8888)
        val px = IntArray(w*h); src.getPixels(px, 0, w, 0, 0, w, h)
        val res = IntArray(nw*nh)
        for (y in 0 until nh) for (x in 0 until nw) {
            val sx = (x / 2f); val sy = (y / 2f)
            val x0 = sx.toInt().coerceIn(0, w-1); val y0 = sy.toInt().coerceIn(0, h-1)
            val x1 = (x0+1).coerceIn(0, w-1); val y1 = (y0+1).coerceIn(0, h-1)
            val fx = sx - x0; val fy = sy - y0
            // Bilinear interpolation
            fun mix(c00:Int, c10:Int, c01:Int, c11:Int): Int {
                val top = c00*(1-fx) + c10*fx
                val bot = c01*(1-fx) + c11*fx
                return (top*(1-fy) + bot*fy).toInt().coerceIn(0,255)
            }
            val p00 = px[y0*w+x0]; val p10 = px[y0*w+x1]; val p01 = px[y1*w+x0]; val p11 = px[y1*w+x1]
            res[y*nw+x] = Color.argb(255,
                mix(Color.red(p00), Color.red(p10), Color.red(p01), Color.red(p11)),
                mix(Color.green(p00), Color.green(p10), Color.green(p01), Color.green(p11)),
                mix(Color.blue(p00), Color.blue(p10), Color.blue(p01), Color.blue(p11)))
        }
        out.setPixels(res, 0, nw, 0, 0, nw, nh)
        return out
    }

    // --- 3. DEBLUR HD: Unsharp Mask kuat buat ngangkat detail ---
    private fun deblurHD(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val px = IntArray(w*h); src.getPixels(px, 0, w, 0, 0, w, h)
        val res = px.copyOf()
        for (y in 1 until h-1) for (x in 1 until w-1) {
            val i = y*w+x
            // Blur tetangga
            var br=0; var bg=0; var bb=0
            for (dy in -1..1) for (dx in -1..1) {
                br += Color.red(px[(y+dy)*w+(x+dx)]); bg += Color.green(px[(y+dy)*w+(x+dx)]); bb += Color.blue(px[(y+dy)*w+(x+dx)])
            }
            br/=9; bg/=9; bb/=9
            val cr = Color.red(px[i]); val cg = Color.green(px[i]); val cb = Color.blue(px[i])
            // Detail = asli - blur, terus ditambahin 1.6x biar tajem HD
            val r = (cr + (cr-br)*1.6f).toInt().coerceIn(0,255)
            val g = (cg + (cg-bg)*1.6f).toInt().coerceIn(0,255)
            val b = (cb + (cb-bb)*1.6f).toInt().coerceIn(0,255)
            res[i] = Color.argb(255, r, g, b)
        }
        out.setPixels(res, 0, w, 0, 0, w, h)
        return out
    }

    // --- 4. AUTO CLEAR: White Balance + Kontras + Vibrance ---
    private fun autoClear(input: Bitmap): Bitmap {
        val w = input.width; val h = input.height
        val bmp = input.copy(Bitmap.Config.ARGB_8888, true)
        val pixels = IntArray(w*h); bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        var sumR=0L; var sumG=0L; var sumB=0L
        for (p in pixels) { sumR+=Color.red(p); sumG+=Color.green(p); sumB+=Color.blue(p) }
        val n = pixels.size.toFloat()
        val avgR = sumR/n; val avgG = sumG/n; val avgB = sumB/n
        val avgGray = (avgR+avgG+avgB)/3f
        var minL=255; var maxL=0
        for (p in pixels) {
            val l = (Color.red(p)*0.299 + Color.green(p)*0.587 + Color.blue(p)*0.114).toInt()
            if (l<minL) minL=l; if (l>maxL) maxL=l
        }
        val range = max(1, maxL-minL)
        for (i in pixels.indices) {
            var r = Color.red(pixels[i]).toFloat(); var g = Color.green(pixels[i]).toFloat(); var b = Color.blue(pixels[i]).toFloat()
            r *= (avgGray / max(1f, avgR)); g *= (avgGray / max(1f, avgG)); b *= (avgGray / max(1f, avgB))
            val l = r*0.299f + g*0.587f + b*0.114f
            val stretched = ((l - minL)*255f/range).coerceIn(0f,255f)
            val corrected = 255f * Math.pow((stretched/255f).toDouble(), 0.88).toFloat()
            val ratio = if (l>1) corrected/l else 1f
            r*=ratio; g*=ratio; b*=ratio
            val maxC = max(r, max(g,b)); val minC = min(r, min(g,b))
            val sat = if (maxC>0) (maxC-minC)/maxC else 0f
            val boost = 1f + (1f-sat)*0.22f
            val gray = (r+g+b)/3f
            r = gray + (r-gray)*boost; g = gray + (g-gray)*boost; b = gray + (b-gray)*boost
            pixels[i] = Color.argb(255, r.toInt().coerceIn(0,255), g.toInt().coerceIn(0,255), b.toInt().coerceIn(0,255))
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return bmp
    }
}
