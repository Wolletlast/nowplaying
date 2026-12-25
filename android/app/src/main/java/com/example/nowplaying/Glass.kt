package com.example.nowplaying

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ---------------------------------------------------------------- размытие

/** Размытие «ящиком» с краевым растягиванием; на маленьких картинках работает мгновенно. */
fun boxBlur(src: Bitmap, radius: Int, passes: Int = 2): Bitmap {
    val w = src.width
    val h = src.height
    var a = IntArray(w * h)
    src.getPixels(a, 0, w, 0, 0, w, h)
    if (radius >= 1) {
        var b = IntArray(w * h)
        repeat(passes) {
            blurPass(a, b, w, h, radius, true)
            blurPass(b, a, w, h, radius, false)
        }
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(a, 0, w, 0, 0, w, h)
    return out
}

private fun blurPass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
    val len = if (horizontal) w else h
    val lines = if (horizontal) h else w
    val div = 2 * r + 1
    for (line in 0 until lines) {
        var sa = 0
        var sr = 0
        var sg = 0
        var sb = 0
        for (k in -r..r) {
            val i = k.coerceIn(0, len - 1)
            val p = src[if (horizontal) line * w + i else i * w + line]
            sa += p ushr 24
            sr += (p shr 16) and 255
            sg += (p shr 8) and 255
            sb += p and 255
        }
        for (i in 0 until len) {
            val o = if (horizontal) line * w + i else i * w + line
            dst[o] = ((sa / div) shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
            val add = src[if (horizontal) line * w + min(i + r + 1, len - 1) else min(i + r + 1, len - 1) * w + line]
            val rem = src[if (horizontal) line * w + max(i - r, 0) else max(i - r, 0) * w + line]
            sa += (add ushr 24) - (rem ushr 24)
            sr += ((add shr 16) and 255) - ((rem shr 16) and 255)
            sg += ((add shr 8) and 255) - ((rem shr 8) and 255)
            sb += (add and 255) - (rem and 255)
        }
    }
}

/** Уменьшенная размытая копия обложки для фона: чем больше матовость, тем мягче. */
fun softCover(cover: Bitmap, frost: Int): Bitmap {
    val side = 72
    val k = side.toFloat() / max(cover.width, cover.height)
    val w = max(8, (cover.width * k).roundToInt())
    val h = max(8, (cover.height * k).roundToInt())
    val small = Bitmap.createScaledBitmap(cover, w, h, true)
    return boxBlur(small, (frost / 100f * 9f).roundToInt(), 2)
}

// ---------------------------------------------------------------- фон страницы

/** Фон экрана: градиент, по желанию «живые блики» и размытая обложка. Им же рисуется подложка для стекла. */
class PageBg : Drawable() {
    var top: Int = Color.BLACK
    var bottom: Int = Color.BLACK
    var orbs: Boolean = false
    var cover: Bitmap? = null
    var coverAlpha: Float = 0f
    var zoom: Float = 1f
    var sat: Float = 1.3f
    var bright: Float = 0.7f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val imgPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        canvas.save()
        canvas.translate(b.left.toFloat(), b.top.toFloat())
        canvas.clipRect(0f, 0f, w, h)

        paint.shader = LinearGradient(0f, 0f, 0f, h, top, bottom, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint)

        if (orbs) {
            val hsv = FloatArray(3)
            Color.colorToHSV(top, hsv)
            val a = Color.HSVToColor(floatArrayOf(hsv[0], 0.75f, 1f))
            val c = Color.HSVToColor(floatArrayOf((hsv[0] + 55f) % 360f, 0.7f, 1f))
            blob(canvas, w * 0.15f, h * 0.22f, max(w, h) * 0.55f, a, 0x66)
            blob(canvas, w * 0.9f, h * 0.62f, max(w, h) * 0.6f, c, 0x55)
            blob(canvas, w * 0.3f, h * 0.95f, max(w, h) * 0.5f, a, 0x40)
        }

        val cv = cover
        if (cv != null && !cv.isRecycled && coverAlpha > 0f) {
            val s = max(w / cv.width, h / cv.height) * zoom
            val cm = ColorMatrix().apply { setSaturation(sat) }
            cm.postConcat(ColorMatrix(floatArrayOf(bright, 0f, 0f, 0f, 0f, 0f, bright, 0f, 0f, 0f, 0f, 0f, bright, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
            imgPaint.colorFilter = ColorMatrixColorFilter(cm)
            imgPaint.alpha = (coverAlpha.coerceIn(0f, 1f) * 255).roundToInt()
            canvas.save()
            canvas.translate(w / 2f, h / 2f)
            canvas.scale(s, s)
            canvas.drawBitmap(cv, -cv.width / 2f, -cv.height / 2f, imgPaint)
            canvas.restore()
        }
        canvas.restore()
    }

    private fun blob(c: Canvas, cx: Float, cy: Float, r: Float, color: Int, alpha: Int) {
        paint.shader = RadialGradient(cx, cy, r, (color and 0xFFFFFF) or (alpha shl 24), color and 0xFFFFFF, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, paint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/**
 * Подложка для стекла: уменьшенный снимок фона страницы и его сильно размытая копия.
 * Стеклянные элементы берут из неё кусок, лежащий прямо под ними (с учётом прокрутки).
 */
class Backdrop(val page: View) {
    var sharp: Bitmap? = null
    var blurred: Bitmap? = null
    var scale: Float = 1f
    private val views = ArrayList<View>()
    private val loc = IntArray(2)
    private var key = ""

    fun register(v: View) {
        if (!views.contains(v)) views.add(v)
    }

    fun invalidateAll() {
        for (v in views) v.invalidate()
    }

    fun pageLocation(out: IntArray) = page.getLocationInWindow(out)

    /** Перерисовывает снимок, только если изменился фон или размер страницы. */
    fun rebuild(bg: PageBg, signature: String) {
        val w = page.width
        val h = page.height
        if (w <= 0 || h <= 0) return
        val k = "$signature|$w|$h"
        if (k == key && sharp != null) {
            invalidateAll()
            return
        }
        key = k
        val step = 6f
        val bw = max(8, (w / step).toInt())
        val bh = max(8, (h / step).toInt())
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val old = Rect(bg.bounds)
        bg.setBounds(0, 0, bw, bh)
        bg.draw(Canvas(bmp))
        bg.setBounds(old)
        sharp = bmp
        blurred = boxBlur(bmp, 5, 3)
        scale = bw.toFloat() / w
        invalidateAll()
    }
}

// ---------------------------------------------------------------- поверхность элемента

/**
 * Фон элемента: заливка, обводка, матовость и Liquid Glass. Стекло берёт кусок размытой подложки страницы
 * под собой, усиливает насыщенность, по краю слегка увеличивает (преломление) и добавляет блики.
 */
class StyledDrawable(
    private val view: View,
    var style: Style,
    private val density: Float,
    private val backdrop: () -> Backdrop?,
    var circle: Boolean = false
) : Drawable() {

    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val imgP = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val path = Path()
    private val ringInner = Path()
    private val rim = RectF()
    private val rimPath = Path()
    private val m = Matrix()
    private val loc = IntArray(2)
    private val ploc = IntArray(2)
    private var rimShader: Shader? = null
    private var rimKey = ""
    private var registered = false

    private fun radiusPx(): Float {
        val half = min(rect.width(), rect.height()) / 2f
        return if (circle) half else min(style.radius * density, half)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        rect.set(b)
        val r = radiusPx()
        path.reset()
        path.addRoundRect(rect, r, r, Path.Direction.CW)

        val st = style
        val frost = st.frost
        val bd = backdrop()
        if (!registered && bd != null) {
            bd.register(view)
            registered = true
        }
        val sharp = bd?.sharp
        val blurred = bd?.blurred
        val glass = st.glass
        val spec = ThemeStore.glass("specular") / 100f
        val sat = ThemeStore.glass("saturate") / 100f
        val refract = ThemeStore.glass("refract") / 100f

        if (bd != null && sharp != null && blurred != null && (glass || frost > 0)) {
            canvas.save()
            canvas.clipPath(path)
            imgP.colorFilter = if (glass) ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(sat) }) else null
            // размытие растёт с матовостью: чёткая подложка плавно переходит в размытую
            val mix = if (glass) (0.3f + 0.7f * frost / 100f) else frost / 100f
            if (glass) {
                imgP.alpha = 255
                slice(canvas, sharp, bd, 1f)
            }
            imgP.alpha = (mix.coerceIn(0f, 1f) * 255).roundToInt()
            slice(canvas, blurred, bd, 1f)
            canvas.restore()

            // преломление: по краю подложка слегка увеличена, как в линзе
            val minDim = min(rect.width(), rect.height())
            if (glass && refract > 0.05f && minDim > 24f * density) {
                val ring = min(10f * density, minDim * 0.25f)
                ringInner.reset()
                ringInner.addRoundRect(rect.left + ring, rect.top + ring, rect.right - ring, rect.bottom - ring, max(0f, r - ring), max(0f, r - ring), Path.Direction.CW)
                canvas.save()
                canvas.clipPath(path)
                canvas.clipOutPath(ringInner)
                imgP.alpha = 255
                slice(canvas, blurred, bd, 1f + 0.22f * refract)
                canvas.restore()
            }
        }

        if (Color.alpha(st.fill) > 0) {
            fillP.shader = null
            fillP.color = st.fill
            canvas.drawPath(path, fillP)
        }
        if (frost > 0 && !glass) {
            fillP.color = Color.argb((frost * 0.3f).roundToInt().coerceAtMost(40), 255, 255, 255)
            canvas.drawPath(path, fillP)
        }

        val lw = st.lineW * density
        if (lw > 0f && Color.alpha(st.line) > 0) {
            lineP.shader = null
            lineP.strokeWidth = lw
            lineP.color = st.line
            rim.set(rect.left + lw / 2f, rect.top + lw / 2f, rect.right - lw / 2f, rect.bottom - lw / 2f)
            val rr = max(0f, r - lw / 2f)
            rimPath.reset()
            rimPath.addRoundRect(rim, rr, rr, Path.Direction.CW)
            canvas.drawPath(rimPath, lineP)
        }

        if (glass && spec > 0.01f) drawSpecular(canvas, r, spec)
    }

    /** Блик по краю: яркий сверху слева, слабее снизу справа, плюс мягкое свечение внутри. */
    private fun drawSpecular(canvas: Canvas, r: Float, spec: Float) {
        val sw = max(1f, 1.4f * density)
        val key = "${rect.width()}|${rect.height()}|$spec"
        if (key != rimKey) {
            rimKey = key
            val hi = Color.argb((spec * 0.95f * 255).roundToInt().coerceIn(0, 255), 255, 255, 255)
            val lo = Color.argb((spec * 0.4f * 255).roundToInt().coerceIn(0, 255), 255, 255, 255)
            rimShader = LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                intArrayOf(hi, 0x00FFFFFF, 0x00FFFFFF, lo), floatArrayOf(0f, 0.38f, 0.62f, 1f), Shader.TileMode.CLAMP
            )
        }
        rim.set(rect.left + sw / 2f, rect.top + sw / 2f, rect.right - sw / 2f, rect.bottom - sw / 2f)
        val rr = max(0f, r - sw / 2f)
        rimPath.reset()
        rimPath.addRoundRect(rim, rr, rr, Path.Direction.CW)

        lineP.shader = rimShader
        lineP.color = Color.WHITE
        lineP.alpha = 255
        lineP.strokeWidth = sw
        canvas.drawPath(rimPath, lineP)

        lineP.alpha = (spec * 0.35f * 255).roundToInt().coerceIn(0, 255)
        lineP.strokeWidth = sw * 3.5f
        rim.set(rect.left + sw * 1.75f, rect.top + sw * 1.75f, rect.right - sw * 1.75f, rect.bottom - sw * 1.75f)
        val r2 = max(0f, r - sw * 1.75f)
        rimPath.reset()
        rimPath.addRoundRect(rim, r2, r2, Path.Direction.CW)
        canvas.drawPath(rimPath, lineP)
        lineP.shader = null
        lineP.alpha = 255
    }

    /** Рисует кусок подложки, лежащий под этим элементом; mag > 1 увеличивает его вокруг центра. */
    private fun slice(canvas: Canvas, bmp: Bitmap, bd: Backdrop, mag: Float) {
        view.getLocationInWindow(loc)
        bd.pageLocation(ploc)
        val ox = (loc[0] - ploc[0]).toFloat()
        val oy = (loc[1] - ploc[1]).toFloat()
        val cx = rect.centerX()
        val cy = rect.centerY()
        m.reset()
        m.postScale(mag / bd.scale, mag / bd.scale)
        m.postTranslate(-(ox + cx) * mag + cx, -(oy + cy) * mag + cy)
        canvas.drawBitmap(bmp, m, imgP)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
