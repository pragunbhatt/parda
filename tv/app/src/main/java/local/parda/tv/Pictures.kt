package local.parda.tv

import android.content.Context
import android.graphics.*
import android.media.FaceDetector
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.Size
import coil3.toBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlin.math.*

/** One film's still, developed for the screen: in colour, by moonlight, and as the soft light it throws on the room. */
class Art(val light: Bitmap, val moon: Bitmap, val glow: Bitmap, val crop: RectF, val look: Float) {
    val lightPaint = paintWith(light, light.width, light.height)
    val moonPaint = paintWith(moon, light.width, light.height)
    val shown = Glide(0f, 11f)
}

// Night
private const val NR = 8
private const val NG = 14
private const val NB = 27
private fun luma(c: Int) = (77 * (c shr 16 and 255) + 150 * (c shr 8 and 255) + 29 * (c and 255)) shr 8

private fun Bitmap.onChip(): Bitmap {
    setHasAlpha(false)
    return if (Build.VERSION.SDK_INT >= 26) copy(Bitmap.Config.HARDWARE, false) ?: this else this
}

/**
 * A paint that draws [b], or just its [crop] (as parts of 1), stretched over w × h. Rounded shapes then need no
 * clipping.
 */
fun paintWith(b: Bitmap, w: Int, h: Int, crop: RectF? = null) =
    Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        val from = crop?.let { RectF(it.left * b.width, it.top * b.height, it.right * b.width, it.bottom * b.height) }
            ?: RectF(0f, 0f, b.width.toFloat(), b.height.toFloat())
        shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(
                Matrix().apply { setRectToRect(from, RectF(0f, 0f, w.toFloat(), h.toFloat()), Matrix.ScaleToFit.FILL) }
            )
        }
    }

/**
 * Fetches and develops stills, a few at a time, starting with the ones you are looking at. [slim] is how much of a
 * still a closed fold shows.
 */
class Pictures(
    private val context: Context,
    private val mover: Mover,
    private val scope: CoroutineScope,
    private val w: Int,
    private val h: Int,
    private val slim: Float,
) {
    private val arts = mutableStateMapOf<String, Art>()
    private val recent = LinkedHashSet<String>()
    private val queue = ArrayDeque<Movie>()
    private val busy = HashSet<String>()
    private val room = Dispatchers.Default.limitedParallelism(2)
    private var big: Pair<String, Bitmap>? = null

    // the room's light when no film is chosen
    var night by mutableStateOf<Bitmap?>(null)
        private set
    var shade by mutableStateOf<Bitmap?>(null)
        private set

    init {
        scope.launch {
            withContext(room) {
                glow(FloatArray(GW * GH * 3) { i -> floatArrayOf(.20f, .27f, .42f)[i % 3] }, .11f) to nightfall()
            }.let { (a, b) ->
                night = a
                shade = b
            }
        }
    }

    operator fun get(m: Movie): Art? = arts[m.backdrop]

    fun want(films: List<Movie>) {
        for (m in films.asReversed()) if (recent.remove(m.backdrop)) recent += m.backdrop
        queue.clear()
        queue += films.filter { it.backdrop !in arts && it.backdrop !in busy }
        next()
    }

    private fun next() {
        while (busy.size < 2) {
            val m = queue.removeFirstOrNull() ?: return
            val k = m.backdrop
            busy += k
            scope.launch {
                val art = runCatching { fetch(k, 960, 540)?.let { withContext(room) { develop(it) } } }.getOrNull()
                if (art != null) {
                    arts[k] = art
                    recent += k
                    mover.send(art.shown, 1f)
                    trim(24)
                }
                busy -= k
                next()
            }
        }
    }

    /** Lets go of pictures that haven't been looked at lately. */
    fun trim(keep: Int) {
        while (recent.size > keep) {
            val old = recent.first()
            recent -= old
            arts -= old
        }
    }

    /** The full-size still behind a film's page. */
    suspend fun full(m: Movie): Bitmap? {
        big?.let { if (it.first == m.backdrop) return it.second }
        val r = SingletonImageLoader.get(context).execute(
            ImageRequest.Builder(context)
                .data(m.backdrop)
                .size(Size.ORIGINAL)
                .memoryCachePolicy(CachePolicy.DISABLED)
                .build()
        )
        return (r as? SuccessResult)?.image?.toBitmap()?.also { big = m.backdrop to it }
    }

    private suspend fun fetch(url: String, w: Int, h: Int): Bitmap? {
        val r = SingletonImageLoader.get(context).execute(
            ImageRequest.Builder(context)
                .data(url)
                .size(w, h)
                .scale(Scale.FILL)
                .precision(Precision.INEXACT)
                .allowHardware(false)
                .memoryCachePolicy(CachePolicy.DISABLED)
                .build()
        )
        return (r as? SuccessResult)?.image?.toBitmap()
    }

    private fun develop(raw: Bitmap): Art {
        // Leave out black bars above and below, then take a 16:9 piece from the middle.
        val line = IntArray(raw.width)
        fun black(y: Int): Boolean {
            raw.getPixels(line, 0, raw.width, 0, y, raw.width, 1)
            var lit = 0
            for (x in line.indices step 6) if (luma(line[x]) > 14) lit++
            return lit * 6 < raw.width * .03f
        }
        var top = 0
        while (top < raw.height / 5 && black(top)) top++
        var end = raw.height
        while (end > raw.height * 4 / 5 && black(end - 1)) end--
        if (top + raw.height - end < raw.height / 50) {
            top = 0
            end = raw.height
        } else {
            if (top > 0) top += 2
            if (end < raw.height) end -= 2
        }
        val ratio = w.toFloat() / h
        val cw = min(raw.width.toFloat(), (end - top) * ratio)
        val ch = cw / ratio
        val x0 = (raw.width - cw) / 2
        val y0 = top + (end - top - ch) * .4f
        val light = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(light).drawBitmap(
            raw,
            Rect(x0.roundToInt(), y0.roundToInt(), (x0 + cw).roundToInt(), (y0 + ch).roundToInt()),
            Rect(0, 0, w, h),
            Paint(Paint.FILTER_BITMAP_FLAG),
        )
        val px = IntArray(w * h)
        light.getPixels(px, 0, w, 0, 0, w, h)
        val look = whereToLook(light, px)
        return Art(
            light.onChip(),
            moon(px),
            glow(blocks(px)),
            RectF(x0 / raw.width, y0 / raw.height, (x0 + cw) / raw.width, (y0 + ch) / raw.height),
            look,
        )
    }

    /**
     * Blue-black moonlight, evened out so dark and bright films sit well together, and darker at the foot where the
     * name goes.
     */
    private fun moon(px: IntArray): Bitmap {
        val count = IntArray(256)
        for (c in px) count[luma(c)]++
        var seen = 0
        var bright = 255
        while (bright > 1 && seen < px.size * .03f) seen += count[bright--]
        val gain = (.76f * 255 / bright).coerceIn(.85f, 1.9f)
        val keep = .16f
        val ramp = Array(3) { IntArray(256) }
        val lo = intArrayOf(NR, NG, NB)
        val mid = intArrayOf(62, 88, 136)
        val hi = intArrayOf(214, 228, 255)
        for (i in 0..255) {
            val y = (i * gain / 255).coerceAtMost(1f)
            for (k in 0..2) {
                ramp[k][i] = ((
                    if (y < .5f) lo[k] + (mid[k] - lo[k]) * y * 2 else mid[k] + (hi[k] - mid[k]) * (y * 2 - 1)
                ) * (1 - keep)).toInt()
            }
        }
        val own = (gain * keep * 256).toInt()
        val out = IntArray(px.size)
        for (y in 0 until h) {
            val f = ((1 - .1f - .8f * smooth(.42f, 1.02f, (y + .5f) / h)) * 256).toInt()
            for (i in y * w until y * w + w) {
                val c = px[i]
                val l = luma(c)
                val r = min(255, ramp[0][l] + ((c shr 16 and 255) * own shr 8))
                val g = min(255, ramp[1][l] + ((c shr 8 and 255) * own shr 8))
                val b = min(255, ramp[2][l] + ((c and 255) * own shr 8))
                out[i] = (255 shl 24) or (NR + ((r - NR) * f shr 8) shl 16) or (NG + ((g - NG) * f shr 8) shl 8) or (
                    NB + ((b - NB) * f shr 8)
                )
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888).onChip()
    }

    /**
     * Which part of the still a closed fold shows: a face if there is one, otherwise the busiest part near the middle.
     */
    private fun whereToLook(b: Bitmap, px: IntArray): Float {
        val half = slim / 2
        runCatching {
            val s = b
                .copy(Bitmap.Config.RGB_565, false)
                .let { Bitmap.createScaledBitmap(it, w / 4 * 2, h / 2, true) }
                .let { if (it.config == Bitmap.Config.RGB_565) it else it.copy(Bitmap.Config.RGB_565, false) }
            val faces = arrayOfNulls<FaceDetector.Face>(4)
            val n = FaceDetector(s.width, s.height, 4).findFaces(s, faces)
            val at = PointF()
            faces.take(n).filterNotNull().filter { it.confidence() > .5f }.maxByOrNull { it.eyesDistance() }?.let {
                it.getMidPoint(at)
                return (at.x / s.width).coerceIn(half, 1 - half)
            }
        }
        val cols = FloatArray(64)
        for (y in 0 until h * 7 / 10 step 4) {
            for (x in 0 until w - 4 step 4) {
                val i = y * w + x
                cols[x * 64 / w] += abs(luma(px[i]) - luma(px[i + 4])) + luma(px[i]) * .06f
            }
        }
        val n = (64 * slim).roundToInt()
        var best = .5f
        var most = -1f
        for (a in 0..64 - n) {
            var sum = 0f
            for (i in a until a + n) sum += cols[i]
            val mid = (a + n / 2f) / 64
            sum *= 1 - .7f * abs(mid - .5f)
            if (sum > most) {
                most = sum
                best = mid
            }
        }
        return best.coerceIn(half, 1 - half)
    }

    private fun blocks(px: IntArray): FloatArray {
        val sum = FloatArray(GW * GH * 3)
        val n = IntArray(GW * GH)
        for (y in 0 until h step 3) {
            for (x in 0 until w step 3) {
                val c = px[y * w + x]
                val i = y * GH / h * GW + x * GW / w
                n[i]++
                sum[i * 3] += (c shr 16 and 255) / 255f
                sum[i * 3 + 1] += (c shr 8 and 255) / 255f
                sum[i * 3 + 2] += (c and 255) / 255f
            }
        }
        for (i in n.indices) for (k in 0..2) sum[i * 3 + k] /= max(1, n[i])
        // two soft passes, sideways then down
        val g = FloatArray(12) { exp(-it * it / 32f) }
        val mid = FloatArray(sum.size)
        fun pass(from: FloatArray, to: FloatArray, step: Int, len: (Int) -> Int, pos: (Int) -> Int) {
            for (i in 0 until GW * GH) {
                val p = pos(i)
                val l = len(i)
                for (k in 0..2) {
                    var s = 0f
                    var t = 0f
                    for (d in -11..11) {
                        val q = (p + d).coerceIn(0, l - 1)
                        val f = g[abs(d)]
                        s += from[(i + (q - p) * step) * 3 + k] * f
                        t += f
                    }
                    to[i * 3 + k] = s / t
                }
            }
        }
        pass(sum, mid, 1, { GW }, { it % GW })
        pass(mid, sum, GW, { GH }, { it / GW })
        return sum
    }

    /**
     * The film's own colours as faint light in a dark blue room. A little noise keeps the dark parts free of visible
     * steps.
     */
    private fun glow(c: FloatArray, strength: Float = .2f): Bitmap {
        val W = 480
        val H = 270
        val out = IntArray(W * H)
        var mean = 0f
        for (i in 0 until GW * GH) mean += .299f * c[i * 3] + .587f * c[i * 3 + 1] + .114f * c[i * 3 + 2]
        mean /= GW * GH
        val lift = (.30f / max(mean, .02f)).coerceIn(.7f, 2.6f)
        var seed = 12345
        fun rnd(): Float {
            seed = seed xor (seed shl 13)
            seed = seed xor (seed ushr 17)
            seed = seed xor (seed shl 5)
            return (seed and 0xFFFF) / 65536f
        }
        val cool = floatArrayOf(.54f, .80f, 1.24f)
        val base = floatArrayOf(NR.toFloat(), NG.toFloat(), NB.toFloat())
        val rgb = FloatArray(3)
        for (y in 0 until H) {
            for (x in 0 until W) {
                val fx = ((x + .5f) / W * GW - .5f).coerceIn(0f, GW - 1.001f)
                val fy = ((y + .5f) / H * GH - .5f).coerceIn(0f, GH - 1.001f)
                val ix = fx.toInt()
                val iy = fy.toInt()
                val ax = fx - ix
                val ay = fy - iy
                val i = (iy * GW + ix) * 3
                for (k in 0..2) {
                    val a = c[i + k] + (c[i + 3 + k] - c[i + k]) * ax
                    val j = i + GW * 3
                    val b = c[j + k] + (c[j + 3 + k] - c[j + k]) * ax
                    rgb[k] = a + (b - a) * ay
                }
                val l = .299f * rgb[0] + .587f * rgb[1] + .114f * rgb[2]
                val u = ((x + .5f) / W - .38f) * 1.1f
                val v = ((y + .5f) / H - .64f) * .95f
                val m = 255 * strength * lift * (1 - smooth(.28f, 1.02f, sqrt(u * u + v * v)))
                val n = (rnd() - rnd()) * 1.3f
                var p = 255 shl 24
                for (k in 0..2) {
                    p = p or (
                        (base[k] + (l + (rgb[k] - l) * .62f) * cool[k] * m + n).roundToInt().coerceIn(0, 255) shl (
                            16 - 8 * k
                        )
                    )
                }
                out[y * W + x] = p
            }
        }
        return Bitmap.createBitmap(out, W, H, Bitmap.Config.ARGB_8888).onChip()
    }

    /** Night falling from the left and from below, so words stay readable on any still. */
    private fun nightfall(): Bitmap {
        val W = 320
        val H = 180
        val out = IntArray(W * H)
        var seed = 777
        fun rnd(): Float {
            seed = seed xor (seed shl 13)
            seed = seed xor (seed ushr 17)
            seed = seed xor (seed shl 5)
            return (seed and 0xFFFF) / 65536f
        }
        for (y in 0 until H) {
            for (x in 0 until W) {
                val X = (x + .5f) / W
                val Y = (y + .5f) / H
                val clear = (1 - (1 - smooth(-.10f, .78f, X)) * .93f) * (1 - smooth(.36f, 1.04f, Y) * .96f) * (
                    .76f + .24f * smooth(-.02f, .16f, Y)
                )
                val a = ((1 - clear) * 255 + (rnd() - rnd()) * .8f).coerceIn(0f, 255f)
                out[y * W + x] = Color.argb(a.roundToInt(), NR, NG, NB)
            }
        }
        return Bitmap.createBitmap(out, W, H, Bitmap.Config.ARGB_8888).let {
            if (Build.VERSION.SDK_INT >= 26) it.copy(Bitmap.Config.HARDWARE, false) else it
        }
    }

    private companion object {
        const val GW = 48
        const val GH = 27
    }
}

/**
 * What lies behind every screen: the soft light of the film you are on, and its still, which grows out of its fold to
 * fill the screen.
 */
class Stage(private val mover: Mover, private val pictures: Pictures, private val scope: CoroutineScope) {
    private var last by mutableStateOf<Bitmap?>(null)
    val under get() = last ?: pictures.night
    var over by mutableStateOf<Bitmap?>(null)
        private set
    val mix = Glide(1f, 6f)
    var art by mutableStateOf<Art?>(null)
        private set
    var full by mutableStateOf<Bitmap?>(null)
        private set
    val sharp = Glide(0f, 13f)
    private val grow = Glide(0f, 12.5f)

    /** 0 in the row, 1 filling the screen. Arrives a touch early, so the edges don't linger. */
    val wide get() = (grow.value * 1.045f).coerceIn(0f, 1f)
    var from = RectF()
    var covered by mutableStateOf(false) // true while a film hides all of this, so none of it is drawn
    val shade get() = pictures.shade
    private var job: Job? = null

    fun glow(b: Bitmap) {
        if (b === (over ?: under)) return
        if (mix.value > .5f) over?.let { last = it }
        over = b
        mix.jump(0f)
        mover.send(mix, 1f)
    }

    fun open(m: Movie, rect: RectF?) {
        job?.cancel()
        if (rect != null) from = rect
        art = pictures[m]
        full = null
        sharp.jump(0f)
        mover.send(grow, 1f)
        job = scope.launch {
            if (art == null) {
                pictures.want(listOf(m))
                art = snapshotFlow { pictures[m] }.filterNotNull().first()
            }
            full = pictures.full(m) ?: return@launch
            mover.send(sharp, 1f)
        }
    }

    fun close(rect: RectF?) {
        job?.cancel()
        if (rect != null) from = rect
        mover.send(grow, 0f)
    }
}

/** The soft light at the very back. */
@Composable
fun StageLight(stage: Stage) {
    val soft = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    val all = remember { RectF() }
    Canvas(Modifier.fillMaxSize()) {
        if (stage.art != null && stage.wide >= 1f) return@Canvas // the film's still covers it
        all.set(0f, 0f, size.width, size.height)
        val mix = stage.mix.value
        val under = stage.under
        val over = stage.over
        drawIntoCanvas { c ->
            val n = c.nativeCanvas
            if (under != null && (over == null || mix < 1f)) {
                soft.alpha = 255
                n.drawBitmap(under, null, all, soft)
            }
            if (over != null) {
                soft.alpha = (mix * 255).roundToInt()
                n.drawBitmap(over, null, all, soft)
            }
        }
    }
}

/** The still of the film you opened. It comes forward from its place in the row until it fills the screen. */
@Composable
fun StagePicture(stage: Stage) {
    val art = stage.art ?: return
    val veil = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    val all = remember { RectF() }
    val box = remember { RectF() }
    val sharpPaint =
        remember(stage.full, art) { stage.full?.let { paintWith(it, art.light.width, art.light.height, art.crop) } }
    Canvas(Modifier.fillMaxSize()) {
        val grow = stage.wide
        if (grow <= .002f) return@Canvas
        val f = stage.from
        all.set(0f, 0f, size.width, size.height)
        box.set(
            f.left * (1 - grow),
            f.top * (1 - grow),
            f.right + (all.right - f.right) * grow,
            f.bottom + (all.bottom - f.bottom) * grow,
        )
        val k = box.width() / art.light.width
        val r = 8 * density * (1 - grow) / k
        val sharp = stage.sharp.value
        drawIntoCanvas { c ->
            val n = c.nativeCanvas
            n.save()
            n.translate(box.left, box.top)
            n.scale(k, box.height() / art.light.height)
            box.set(0f, 0f, art.light.width.toFloat(), art.light.height.toFloat())
            if (sharpPaint == null || sharp < 1f) {
                art.lightPaint.alpha = 255
                if (r < .1f) n.drawRect(box, art.lightPaint) else n.drawRoundRect(box, r, r, art.lightPaint)
            }
            if (sharpPaint != null && sharp > 0f) {
                sharpPaint.alpha = (sharp * 255).roundToInt()
                if (r < .1f) n.drawRect(box, sharpPaint) else n.drawRoundRect(box, r, r, sharpPaint)
            }
            stage.shade?.let {
                veil.alpha = (smooth(.1f, 1f, grow) * 255).roundToInt()
                if (r < .1f) {
                    n.drawBitmap(it, null, box, veil)
                } else {
                    n.clipRect(box)
                    n.drawBitmap(it, null, box, veil)
                }
            }
            n.restore()
        }
    }
}
