package local.parda.tv

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// A dark room at night. The app itself is only night blue and moonlight; colour comes from the films.
val Night = Color(0xFF080E1B)
val Dusk = Color(0xFF131E36)
val Moon = Color(0xFFEEF3FC)
val Haze = Color(0xFF93A5C6)
val EdgeX = 56.dp

// One typeface, Anek, used at three widths: wide for titles, plain for reading, slim for names on folds.
val Wide = FontFamily(Font(R.font.anek_wide))
val WideMid = FontFamily(Font(R.font.anek_wide_mid))
val Plain = FontFamily(Font(R.font.anek_text, FontWeight.Normal), Font(R.font.anek_medium, FontWeight.Medium))
val Slim = FontFamily(Font(R.font.anek_slim))

fun type(size: Float, font: FontFamily = Plain, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontSize = size.sp,
    lineHeight = (size * if (font === Plain) 1.34f else 1.1f).sp,
    fontFamily = font,
    fontWeight = weight,
    letterSpacing = if (font === Wide) (-.012f).em else TextUnit.Unspecified,
    fontFeatureSettings = if (font === Plain) "tnum" else null,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

/** Text. [ink] is only read while drawing, so a colour can change every frame at almost no cost. */
@Composable
fun T(
    text: String,
    size: Float = 16f,
    color: Color = Moon,
    weight: FontWeight = FontWeight.Normal,
    font: FontFamily = Plain,
    modifier: Modifier = Modifier,
    lines: Int = Int.MAX_VALUE,
    align: TextAlign = TextAlign.Unspecified,
    ink: (() -> Color)? = null,
) = BasicText(
    text,
    modifier,
    remember(size, font, weight, align) { type(size, font, weight).copy(textAlign = align) },
    overflow = TextOverflow.Ellipsis,
    maxLines = lines,
    color = ink?.let { ColorProducer(it) } ?: ColorProducer { color },
)

/** A title in the biggest of [sizes] that fits on one line, or on two lines at the smallest. */
@Composable
fun Title(
    text: String,
    sizes: List<Float>,
    width: Dp,
    modifier: Modifier = Modifier,
    align: TextAlign = TextAlign.Unspecified,
) {
    val measure = rememberTextMeasurer(1)
    val room = with(LocalDensity.current) { width.roundToPx() }
    val size = remember(text) {
        sizes.firstOrNull { measure.measure(text, type(it, Wide), softWrap = false, maxLines = 1).size.width <= room }
    }
    T(
        text,
        size ?: sizes.last(),
        font = Wide,
        modifier = modifier.widthIn(max = width),
        lines = if (size == null) 2 else 1,
        align = align,
    )
}

// ---- Motion ----

/** A value that glides to wherever it is sent and can change course half way without a jolt. */
class Glide(start: Float, private val pace: Float = 16f) {
    var value by mutableFloatStateOf(start)
        private set
    var target = start
        internal set
    private var speed = 0f

    fun jump(to: Float) {
        target = to
        speed = 0f
        value = to
    }

    internal fun step(dt: Float): Boolean {
        val off = value - target
        val push = speed + pace * off
        val fall = exp(-pace * dt)
        speed = (speed - pace * push * dt) * fall
        val next = target + (off + push * dt) * fall
        if (abs(next - target) < .0006f * max(1f, abs(target)) && abs(speed) < .02f * max(1f, abs(target))) {
            jump(target)
            return true
        }
        value = next
        return false
    }
}

/** Moves every [Glide] on one shared frame clock. */
class Mover(private val scope: CoroutineScope) {
    private val moving = LinkedHashSet<Glide>()
    private var run: Job? = null

    fun send(g: Glide, to: Float) {
        if (g.value == to && g.target == to) return g.jump(to)
        g.target = to
        moving += g
        if (run?.isActive != true) {
            run = scope.launch {
                var last = 0L
                while (moving.isNotEmpty()) {
                    withFrameNanos { t ->
                        val dt = if (last == 0L) .0167f else ((t - last) / 1e9f).coerceIn(.001f, .04f)
                        last = t
                        moving.removeAll { it.step(dt) }
                    }
                }
            }
        }
    }
}

val LocalMover = staticCompositionLocalOf<Mover> { error("no mover") }

/** Keeps [v] between the two, even when rounding makes them cross. */
fun within(v: Float, lo: Float, hi: Float) = max(lo, min(hi, v))

fun smooth(a: Float, b: Float, x: Float): Float {
    val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
    return t * t * (3 - 2 * t)
}

/** Shows [content] with a soft fade. [keep] leaves it ready in the background so coming back is instant. */
@Composable
fun Fade(
    show: Boolean,
    modifier: Modifier = Modifier,
    keep: Boolean = false,
    rise: Dp = 0.dp,
    wait: Int = 0,
    content: @Composable () -> Unit,
) {
    val a = remember { Animatable(0f) }
    var alive by remember { mutableStateOf(show) }
    LaunchedEffect(show) {
        if (show) {
            alive = true
            a.animateTo(1f, tween(260, wait, LinearOutSlowInEasing))
        } else {
            a.animateTo(0f, tween(150))
            alive = false
        }
    }
    if (show || alive || keep) {
        Box(modifier.focusProperties { canFocus = show }.graphicsLayer {
            alpha = a.value
            translationY = (1 - a.value) * rise.toPx()
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }) { content() }
    }
}

// ---- Buttons ----

/** The light shared by a group of buttons. */
class Light(private val mover: Mover) {
    internal var home: LayoutCoordinates? = null
    private val sides = List(4) { Glide(0f, 25f) }
    private val on = Glide(0f, 26f)
    private val down = Glide(0f, 38f)

    internal fun place(c: LayoutCoordinates) =
        home?.takeIf { it.isAttached && c.isAttached }?.localBoundingBoxOf(c, false)

    internal fun go(to: Rect) {
        val n = floatArrayOf(to.left, to.top, to.right, to.bottom)
        val fresh = on.value < .02f
        sides.forEachIndexed { i, g -> if (fresh) g.jump(n[i]) else mover.send(g, n[i]) }
    }

    internal fun show(yes: Boolean) = mover.send(on, if (yes) 1f else 0f)
    internal fun press(yes: Boolean) = mover.send(down, if (yes) 1f else 0f)

    /** How much of a button the light covers. Its words turn dark exactly as the light arrives. */
    internal fun over(r: Rect?): Float {
        if (r == null || on.value < .01f || r.width <= 0 || r.height <= 0) return 0f
        val x = (min(sides[2].value, r.right) - max(sides[0].value, r.left)).coerceAtLeast(0f) / r.width
        val y = (min(sides[3].value, r.bottom) - max(sides[1].value, r.top)).coerceAtLeast(0f) / r.height
        return smooth(.15f, .85f, x * y) * on.value
    }

    internal fun DrawScope.paint(corner: Dp) {
        val a = on.value
        if (a < .01f) return
        val d = down.value * 2.dp.toPx()
        val w = sides[2].value - sides[0].value - 2 * d
        val h = sides[3].value - sides[1].value - 2 * d
        translate(sides[0].value + d, sides[1].value + d) {
            drawRoundRect(
                Brush.verticalGradient(listOf(Color.White, Color(0xFFD9E4FA)), 0f, h),
                size = Size(w, h),
                cornerRadius = CornerRadius(min(corner.toPx(), h / 2)),
                alpha = a,
            )
        }
    }
}

private val LocalLight = compositionLocalOf<Light> { error("put buttons inside Lit") }

/** A group of buttons with one light between them. It slides to whichever button you are on. */
@Composable
fun Lit(modifier: Modifier = Modifier, corner: Dp = 100.dp, content: @Composable () -> Unit) {
    val mover = LocalMover.current
    val light = remember { Light(mover) }
    Box(
        modifier
            .onGloballyPositioned { light.home = it }
            .onFocusChanged { light.show(it.hasFocus) }
            .drawBehind { with(light) { paint(corner) } }
    ) {
        CompositionLocalProvider(LocalLight provides light, content = content)
    }
}

private class Spot {
    var rect by mutableStateOf<Rect?>(null)
    var focused = false
}

@Composable
private fun Modifier.lit(light: Light, spot: Spot, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    LaunchedEffect(source) {
        source.interactions.collect {
            if (it is PressInteraction.Press) {
                light.press(true)
            } else if (it is PressInteraction.Release || it is PressInteraction.Cancel) {
                light.press(false)
            }
        }
    }
    return this
        .onFocusChanged {
            spot.focused = it.isFocused
            if (it.isFocused) spot.rect?.let(light::go)
        }
        .onGloballyPositioned { c ->
            val r = light.place(c)
            if (r != spot.rect) {
                spot.rect = r
                if (spot.focused && r != null) light.go(r)
            }
        }
        .clickable(source, null, onClick = onClick)
}

/** A button. [value] is what it is set to now. [bare] leaves out the glass, for buttons that should stay quiet. */
@Composable
fun Press(
    text: String?,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    value: String? = null,
    bare: Boolean = false,
    onClick: () -> Unit,
) {
    val light = LocalLight.current
    val spot = remember { Spot() }
    val ink = { lerp(Moon, Night, light.over(spot.rect)) }
    val soft = { lerp(Haze, Color(0xFF44557A), light.over(spot.rect)) }
    Row(
        modifier
            .lit(light, spot, onClick)
            .height(46.dp)
            .then(if (bare) Modifier else Modifier.drawBehind { glass(1f - light.over(spot.rect)) })
            .padding(start = if (icon == null) 21.dp else 17.dp, end = 21.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Glyph(icon, 18.dp, if (bare) soft else ink)
        if (text != null) T(text, 16f, weight = FontWeight.Medium, lines = 1, ink = if (value != null) soft else ink)
        if (value != null) T(value, 16f, weight = FontWeight.Medium, lines = 1, ink = ink)
    }
}

private fun DrawScope.glass(a: Float) {
    if (a < .01f) return
    val r = CornerRadius(size.height / 2)
    val line = 1.dp.toPx()
    drawRoundRect(Color(0xFFBED2FF), cornerRadius = r, alpha = .11f * a)
    drawRoundRect(
        Brush.verticalGradient(listOf(Color(0x52D6E4FF), Color(0x08D6E4FF)), 0f, size.height * .8f),
        Offset(line / 2, line / 2),
        Size(size.width - line, size.height - line),
        r,
        a,
        Stroke(line),
    )
}

/** One line in a list of choices. */
@Composable
fun Pick(
    text: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    picked: Boolean = false,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    val light = LocalLight.current
    val spot = remember { Spot() }
    val ink = { lerp(Moon, Night, light.over(spot.rect)) }
    val soft = { lerp(Haze, Color(0xFF44557A), light.over(spot.rect)) }
    Row(
        modifier
            .lit(light, spot, onClick)
            .fillMaxWidth()
            .heightIn(min = 42.dp)
            .padding(horizontal = 18.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Glyph(icon, 24.dp, ink)
        Column(Modifier.weight(1f)) {
            T(text, 16.5f, weight = FontWeight.Medium, lines = 1, ink = ink)
            if (detail != null) T(detail, 13f, lines = 2, ink = soft)
        }
        if (picked) Glyph(Icons.check, 19.dp, ink)
    }
}

// ---- Icons ----
object Icons {
    private fun make(line: String, solid: String = "") = ImageVector
        .Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .apply {
            if (line.isNotEmpty()) {
                addPath(
                    PathParser().parsePathString(line).toNodes(),
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.9f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
            if (solid.isNotEmpty()) {
                addPath(PathParser().parsePathString(solid).toNodes(), fill = SolidColor(Color.White))
            }
        }
        .build()

    private fun dot(x: Float, y: Float, r: Float) = "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"

    val play =
        make("", "M6.6 4.7v14.6a1.1 1.1 0 0 0 1.67.94l11.8-7.3a1.1 1.1 0 0 0 0-1.88L8.27 3.76A1.1 1.1 0 0 0 6.6 4.7z")

    val pause = make(
        "",
        "M6.9 4h2.4a1.2 1.2 0 0 1 1.2 1.2v13.6a1.2 1.2 0 0 1-1.2 1.2" +
            "H6.9a1.2 1.2 0 0 1-1.2-1.2V5.2A1.2 1.2 0 0 1 6.9 4z" +
            "M14.7 4h2.4a1.2 1.2 0 0 1 1.2 1.2v13.6a1.2 1.2 0 0 1-1.2 1.2" +
            "h-2.4a1.2 1.2 0 0 1-1.2-1.2V5.2A1.2 1.2 0 0 1 14.7 4z",
    )

    val again = make("M4.4 12.2a7.6 7.6 0 1 0 2.5-5.8M4 3.9v4h4")
    val check = make("M4.6 12.6l5 5L19.4 7")

    val wifi = make(
        "M2.8 9.6a13.2 13.2 0 0 1 18.4 0M6 13.2a8.6 8.6 0 0 1 12 0M9.1 16.6a4.2 4.2 0 0 1 5.8 0",
        dot(12f, 19.6f, 1.15f),
    )

    val laptop = make("M6.2 5h11.6a1.7 1.7 0 0 1 1.7 1.7v8.8h-15V6.7A1.7 1.7 0 0 1 6.2 5zM2.4 19h19.2")
    val sound = make("M4 9.6v4.8h3l4.4 3.7V5.9L7 9.6zM15 9.2a4.2 4.2 0 0 1 0 5.6M17.8 6.6a8 8 0 0 1 0 10.8")

    val words = make(
        "M5.6 5h12.8A2.6 2.6 0 0 1 21 7.6v8.8a2.6 2.6 0 0 1-2.6 2.6" +
            "H5.6A2.6 2.6 0 0 1 3 16.400V7.6A2.6 2.6 0 0 1 5.6 5z" +
            "M7 15.200h4.800M15.200 15.200H17M7 11.400h1.800M12.200 11.400H17"
    )

    val screen = make(
        "M5.200 4.600h13.600A2.200 2.200 0 0 1 21 6.800v7.900a2.200 2.200 0 0 1-2.200 2.200" +
            "H5.200A2.200 2.200 0 0 1 3 14.700V6.800a2.200 2.200 0 0 1 2.200-2.200z" +
            "M8.600 20.200h6.800"
    )

    val more = make("", dot(5f, 12f, 1.7f) + dot(12f, 12f, 1.7f) + dot(19f, 12f, 1.7f))
    val cross = make("M6.6 6.600l10.800 10.800M17.400 6.600L6.600 17.400")
    val back = make("M10.400 6L4.400 12l6 6M4.800 12h15")
}

@Composable
fun Glyph(v: ImageVector, size: Dp, ink: () -> Color) {
    val p = rememberVectorPainter(v)
    Canvas(Modifier.size(size)) { with(p) { draw(this@Canvas.size, colorFilter = ColorFilter.tint(ink())) } }
}

/** The name, with the gap of light between two curtains beside it. */
@Composable
fun Wordmark(size: Float = 18f) = Row(
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy((size * .42f).dp)
) {
    Canvas(Modifier.size((size * .11f).dp, (size * .92f).dp)) {
        drawRoundRect(Moon, cornerRadius = CornerRadius(this.size.width / 2))
    }
    T("Parda", size, font = WideMid)
}

/** Waiting: light passes along a row of folds. */
@Composable
fun Waiting(modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "wait")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(1250, easing = LinearEasing)), label = "light")
    Canvas(modifier.size(50.dp, 28.dp)) {
        val n = 6
        val w = 3.5.dp.toPx()
        val gap = (size.width - n * w) / (n - 1)
        for (i in 0 until n) {
            val d = t.value * (n + 3) - 2 - i
            val k = exp(-d * d * .8f)
            val h = size.height * (.52f + .48f * k)
            drawRoundRect(
                Moon,
                Offset(i * (w + gap), (size.height - h) / 2),
                Size(w, h),
                CornerRadius(w / 2),
                alpha = .2f + .8f * k,
            )
        }
    }
}

/** The start of a film. A gap of light grows, then two dark curtains draw apart. 0 is closed, 1 is open. */
@Composable
fun Curtain(open: () -> Float, modifier: Modifier = Modifier) = Canvas(modifier.fillMaxSize()) {
    val t = open()
    if (t >= 1f) return@Canvas
    val part = smooth(.2f, 1f, t)
    val half = size.width / 2 * (1 - part)
    val folds = 5
    val w = half / folds
    val lift = Color(0xFF101B34)
    for (side in 0..1) {
        for (i in 0 until folds) {
            val x = if (side == 0) i * w else size.width - (i + 1) * w
            drawRect(
                Brush.horizontalGradient(0f to Night, .42f to lift, 1f to Night, startX = x, endX = x + w),
                Offset(x, 0f),
                Size(w + 1f, size.height),
            )
        }
    }
    val gap = smooth(0f, .24f, t)
    val glow = gap * (1 - part) * (1 - part)
    val line = 1.5.dp.toPx()
    val h = size.height * gap
    if (glow > .01f) {
        for (x in listOf(half - line, size.width - half)) {
            drawRect(Moon, Offset(x, (size.height - h) / 2), Size(line, h), alpha = glow)
        }
    }
}

// The code below says https://github.com/pragunbhatt/parda. Each number is one row, and each of its 29 bits is a dot.
private val PAGE = intArrayOf(
    0x1FC6A77F, 0x1048F941, 0x1757A05D, 0x175A685D, 0x175B135D, 0x10572041, 0x1FD5557F, 0x001A7200, 0x17CA297C,
    0x1603DF71, 0x04D5E810, 0x172D840A, 0x1CC5790C, 0x1A2317F1, 0x1A5A3D9C, 0x1E0F67F2, 0x18F22AAC, 0x1AA0DEF5,
    0x16D3E574, 0x1089A5C2, 0x15D77BF7, 0x0013151F, 0x1FCB375C, 0x105F5312, 0x175B09F4, 0x1758C30F, 0x1755A3FE,
    0x104CF5AA, 0x1FD8FA74,
)

/** Parda's page on GitHub, as a code to scan with a phone. */
@Composable
fun PageCode(modifier: Modifier = Modifier) = Canvas(modifier.size(148.dp)) {
    drawRoundRect(Moon, cornerRadius = CornerRadius(9.dp.toPx()))
    val dot = floor(size.width / 37) // whole pixels stay sharp, and a camera needs 4 empty dots on every side
    val edge = (size.width - 29 * dot) / 2
    PAGE.forEachIndexed { y, row ->
        for (x in 0 until 29) {
            if (row shr (28 - x) and 1 == 1) drawRect(Night, Offset(edge + x * dot, edge + y * dot), Size(dot, dot))
        }
    }
}
