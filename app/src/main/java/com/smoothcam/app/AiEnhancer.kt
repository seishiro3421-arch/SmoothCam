package com.smoothcam.app
import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.max
import kotlin.math.min

object AiEnhancer {
    // Gaya iPhone 17 Pro: Photonic Engine KW - Denoise + HDR lembut + Detail
    fun enhance(input: Bitmap): Bitmap {
        // Biar gak lama, proses max 2500px aja. Hasil akhir tetep jernih, bukan burik.
        val scale = min(1f, 2500f / max(input.width, input.height))
        val base = if (scale < 1f) Bitmap.createScaledBitmap(input, (input.width*scale).toInt(), (input.height*scale).toInt(), true) else input
        val w = base.width; val h = base.height
        val bmp = base.copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(w*h); bmp.getPixels(px, 0, w, 0, 0, w, h)

        // 1. Hitung percentile buat HDR iPhone: 1% - 99%, bukan min/max
        val lum = IntArray(px.size){ i -> (Color.red(px[i])*0.299 + Color.green(px[i])*0.587 + Color.blue(px[i])*0.114).toInt() }
        val s = lum.sorted()
        val black = s[(s.size*0.01).toInt()].toFloat()
        val white = s[(s.size*0.99).toInt()].toFloat()
        val range = max(1f, white - black)

        // 2. White Balance - dikunci biar kulit gak oren, langit gak biru elektrik
        var sr=0L; var sg=0L; var sb=0L
        for(p in px){ sr+=Color.red(p); sg+=Color.green(p); sb+=Color.blue(p) }
        val n = px.size.toFloat()
        val gray = (sr+sg+sb)/3f/n

        for(i in px.indices){
            var r = Color.red(px[i]).toFloat()
            var g = Color.green(px[i]).toFloat()
            var b = Color.blue(px[i]).toFloat()

            // WB super lembut, max 1.05x
            r *= (gray/max(1f, sr/n)).coerceIn(0.95f, 1.05f)
            g *= (gray/max(1f, sg/n)).coerceIn(0.95f, 1.05f)
            b *= (gray/max(1f, sb/n)).coerceIn(0.95f, 1.05f)

            // iPhone Tone Mapping: shadow diangkat, highlight di-rolloff (gak gosong)
            var l = (r*0.299f + g*0.587f + b*0.114f) / 255f
            // S-curve lembut khas iPhone, bukan stretch kasar
            l = l + (l*(1f-l)*(l-0.5f))* -0.18f // turunin kontras tengah dikit
            // Angkat shadow + turunin highlight
            l = l*0.92f + 0.04f
            l = l.coerceIn(0f, 1f)
            // Highlight rolloff: di atas 0.85 dikompres biar gak putih pecah
            if(l > 0.85f) l = 0.85f + (l-0.85f)*0.45f

            val ratio = if(r*0.299f+g*0.587f+b*0.114f > 1) (l*255f)/(r*0.299f+g*0.587f+b*0.114f) else 1f
            r*=ratio; g*=ratio; b*=ratio

            // Saturasi: cuma 1.06x, dan warna yang udah pekat gak ditambah lagi
            val maxC=max(r,max(g,b)); val minC=min(r,min(g,b))
            val sat = if(maxC>0) (maxC-minC)/maxC else 0f
            val boost = 1f + (1f-sat)*0.06f
            val gr=(r+g+b)/3f
            r=gr+(r-gr)*boost; g=gr+(g-gr)*boost; b=gr+(b-gr)*boost

            px[i]=Color.argb(255, r.toInt().coerceIn(0,255), g.toInt().coerceIn(0,255), b.toInt().coerceIn(0,255))
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)

        // 3. Denoise + Detail iPhone: blur halus buat ngilangin semut, terus detailnya dibalikin
        return denoiseAndDetail(bmp)
    }

    private fun denoiseAndDetail(src: Bitmap): Bitmap {
        val w=src.width; val h=src.height
        val px=IntArray(w*h); src.getPixels(px,0,w,0,0,w,h)
        val out=px.copyOf()
        // Denoise: rata-ratain 3x3 tapi cuma kalau beda warnanya kecil (biar pinggiran tetep tajem)
        for(y in 1 until h-1) for(x in 1 until w-1){
            val i=y*w+x
            var sr=0; var sg=0; var sb=0; var cnt=0
            for(dy in -1..1) for(dx in -1..1){
                val j=(y+dy)*w+(x+dx)
                // Kalau beda warna jauh (ini pinggiran objek), jangan di-blur
                if(kotlin.math.abs(Color.red(px[j])-Color.red(px[i]))<18){
                    sr+=Color.red(px[j]); sg+=Color.green(px[j]); sb+=Color.blue(px[j]); cnt++
                }
            }
            if(cnt>0){
                val dr = sr/cnt; val dg=sg/cnt; val db=sb/cnt
                // 60% hasil denoise + 40% asli = semut ilang, detail tetep ada
                out[i]=Color.argb(255, (Color.red(px[i])*0.4f+dr*0.6f).toInt(), (Color.green(px[i])*0.4f+dg*0.6f).toInt(), (Color.blue(px[i])*0.4f+db*0.6f).toInt())
            }
        }
        // Detail: sharpen super halus 0.12x aja, biar gak ada halo putih di pinggiran
        val finalPx=out.copyOf()
        for(y in 1 until h-1) for(x in 1 until w-1){
            val i=y*w+x
            var r=Color.red(out[i])*5-Color.red(out[i-1])-Color.red(out[i+1])-Color.red(out[i-w])-Color.red(out[i+w])
            var g=Color.green(out[i])*5-Color.green(out[i-1])-Color.green(out[i+1])-Color.green(out[i-w])-Color.green(out[i+w])
            var b=Color.blue(out[i])*5-Color.blue(out[i-1])-Color.blue(out[i+1])-Color.blue(out[i-w])-Color.blue(out[i+w])
            r=(Color.red(out[i])+(r-Color.red(out[i]))*0.12f).toInt()
            g=(Color.green(out[i])+(g-Color.green(out[i]))*0.12f).toInt()
            b=(Color.blue(out[i])+(b-Color.blue(out[i]))*0.12f).toInt()
            finalPx[i]=Color.argb(255, r.coerceIn(0,255), g.coerceIn(0,255), b.coerceIn(0,255))
        }
        val res=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        res.setPixels(finalPx,0,w,0,0,w,h)
        return res
    }
}
