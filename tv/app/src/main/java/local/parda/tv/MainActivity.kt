package local.parda.tv

import android.graphics.RectF
import android.os.Bundle
import android.text.format.DateFormat
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Date
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

sealed interface Screen {
    data object Home : Screen
    data object Laptops : Screen
    data class Film(val key: String) : Screen
    data class Playing(val movie: Movie, val from: Long) : Screen
}

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val store = Store(applicationContext)
        val laptops = Laptops(applicationContext, store)
        // Many TVs have Android's own animations switched off to feel faster. Like other film apps, Parda keeps its own
        // gentle motion.
        val motion = object : MotionDurationScale { override val scaleFactor = 1f }
        setContent(window.decorView.createLifecycleAwareWindowRecomposer(motion, lifecycle)) {
            LaunchedEffect(Unit) { laptops.run() }
            App(laptops, store)
        }
    }
}

// Films stand side by side as slim folds. The one you are on opens to its full 16:9 picture.
private val FoldH = 212.dp
private val SlimW = 82.dp
private val OpenW = FoldH * 16 / 9
private val Gap = 9.dp
private val ShelfY = 260.dp
private val ShelfStep = 266.dp
private val LabelH = 30.dp

@Composable
fun App(laptops: Laptops, store: Store) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val mover = remember { Mover(scope) }
    val pictures = remember {
        with(density) {
            Pictures(context.applicationContext, mover, scope, OpenW.roundToPx(), FoldH.roundToPx(), SlimW / OpenW)
        }
    }
    val stage = remember { Stage(mover, pictures, scope) }
    val home = remember { HomeState() }
    val stack = remember { mutableStateListOf<Screen>(Screen.Home) }
    val top = stack.last()
    val joined = laptops.found.values.any { it.joined }
    val back = {
        if (stack.size > 1) {
            if (stack.last() is Screen.Film) stage.close(if (joined) home.spot(density) else null)
            stack.removeAt(stack.lastIndex)
        }
    }
    val known = remember { store.hosts().isNotEmpty() }
    val atHome = top == Screen.Home
    val lost = !joined && (!known || laptops.searched)
    LaunchedEffect(top) {
        laptops.paused = top is Screen.Playing
        if (top is Screen.Playing) pictures.trim(8) else stage.covered = false
    }
    BackHandler(stack.size > 1 && top !is Screen.Playing) { back() }
    // Two pages of words take turns: one leaves, then the next arrives. After a film, home is there at once, behind the
    // shrinking picture.
    val turn = remember { intArrayOf(0) }
    if (!(atHome && joined)) turn[0] = if (top is Screen.Film) 0 else 140

    CompositionLocalProvider(LocalMover provides mover) {
        Box(Modifier.fillMaxSize().background(Night)) {
            val seen = !stage.covered || top !is Screen.Playing
            if (seen) StageLight(stage)
            Fade(atHome && joined, keep = true, wait = turn[0]) {
                Home(laptops, store, home, atHome && joined, pictures, stage, { m, at ->
                    stage.open(m, at)
                    stack += Screen.Film(m.key)
                }) { stack += Screen.Laptops }
            }
            if (seen) StagePicture(stage)
            Fade(atHome && !joined && !lost) {
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(26.dp),
                    ) {
                        Wordmark(34f)
                        Waiting()
                    }
                }
            }
            Fade(atHome && lost, rise = 10.dp, wait = 140) {
                LaptopsScreen(laptops, first = true, active = atHome && lost)
            }
            Fade(top == Screen.Laptops, rise = 10.dp, wait = 140) {
                LaptopsScreen(laptops, first = false, active = top == Screen.Laptops)
            }

            val m = (top as? Screen.Film)?.let { f -> laptops.movies.find { it.key == f.key } }
            val shown = remember { arrayOfNulls<Movie>(1) }
            if (m != null) shown[0] = m
            if (top is Screen.Film && m == null) {
                LaunchedEffect(Unit) {
                    delay(1500)
                    back()
                }
            }
            Fade(m != null, rise = 14.dp, wait = 130) {
                shown[0]?.let { f -> Film(f, laptops, store, m != null) { from -> stack += Screen.Playing(f, from) } }
            }

            (top as? Screen.Playing)?.let { p ->
                key(p) { Player(p.movie, p.from, store, { stage.covered = true }) { back() } }
            }
        }
    }
}

@Composable
fun Clock(
    extraMs: Long = 0,
    prefix: String = "",
    size: Float = 15.5f,
    color: androidx.compose.ui.graphics.Color = Moon,
) {
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5000)
            now = System.currentTimeMillis()
        }
    }
    T(prefix + DateFormat.getTimeFormat(context).format(Date(now + extraMs)), size, color, lines = 1)
}

@Composable
fun Facts(m: Movie, size: Float, more: @Composable () -> Unit) = Row(
    Modifier.height(24.dp),
    horizontalArrangement = Arrangement.spacedBy(19.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    m.year?.let { T("$it", size) }
    T(length(m.durationMs), size)
    Box(
        Modifier
            .border(1.dp, Moon.copy(alpha = .5f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp)
    ) { T(m.quality + (m.hdr?.let { " $it" } ?: ""), size * .8f, weight = FontWeight.Medium, lines = 1) }
    more()
}

/** Which film you are on in one row. */
class Shelf {
    var at by mutableIntStateOf(0)
    val pos = Glide(0f, 15f)
    var key = ""
}

/** One row. Its [id] stays the same when a group gets another name. */
class Line(val id: String, val name: String, val films: List<Movie>)

/** The row with the films you are part way through. */
private const val KEEP = "keep"

/** Your place on the home screen, kept while films come and go. */
class HomeState {
    val shelves = HashMap<String, Shelf>()
    private var rows = emptyList<Line>()
    var row by mutableIntStateOf(0)
    private var id = ""
    private var name = ""
    val pos = Glide(0f, 14f)
    val lit = Glide(0f, 13f)

    fun settle(rows: List<Line>) {
        this.rows = rows
        val was = shelves[id]?.key.orEmpty()
        fun Shelf.go(r: Line, i: Int) {
            if (i != at) {
                at = i
                pos.jump(i.toFloat())
            }
            key = r.films.getOrNull(i)?.key ?: ""
        }
        for (r in rows) {
            shelves.getOrPut(r.id) { Shelf() }.let { s ->
                val same = r.films.indexOfFirst { it.key == s.key }
                s.go(r, if (r.id == KEEP && id != KEEP) {
                    0
                } else if (same >= 0) {
                    same
                } else {
                    s.at.coerceIn(0, max(0, r.films.lastIndex))
                })
            }
        }
        fun at(r: Line) = r.films.indexOfFirst { it.key == was }
        var i = rows.indexOfFirst { it.id == id }
        if (i < 0) i = rows.indexOfFirst { it.name.equals(name, true) }
        // If your film has left this row (you finished it, say), follow it to the first row that still has it.
        if (i < 0 || at(rows[i]) < 0) rows.indexOfFirst { at(it) >= 0 }.let { if (it >= 0) i = it }
        i = max(0, i)
        if (i != row) {
            row = i
            pos.jump(i.toFloat())
        }
        rows.getOrNull(i)?.let { r -> at(r).let { if (it >= 0) shelves[r.id]!!.go(r, it) } }
        stay(i)
    }

    private fun stay(i: Int) {
        row = i
        id = rows.getOrNull(i)?.id ?: ""
        name = rows.getOrNull(i)?.name ?: ""
    }

    /** Where the open film sits on the screen. Its picture grows from here and slips back to here. */
    fun spot(d: androidx.compose.ui.unit.Density): RectF? = with(d) {
        val r = rows.getOrNull(row) ?: return null
        val at = shelves[r.id]!!.at
        val x = EdgeX.toPx() + at * (SlimW + Gap).toPx() - slideBy(at.toFloat(), r.films.size, 960.dp.toPx())
        RectF(x, ShelfY.toPx(), x + OpenW.toPx(), (ShelfY + FoldH).toPx())
    }

    fun side(by: Int, mover: Mover) {
        val r = rows[row]
        val s = shelves[r.id]!!
        val i = (s.at + by).coerceIn(0, r.films.lastIndex)
        if (i != s.at) {
            s.at = i
            s.key = r.films[i].key
            mover.send(s.pos, i.toFloat())
        }
    }

    fun down(by: Int, mover: Mover) {
        val i = (row + by).coerceIn(0, rows.lastIndex)
        if (i != row) {
            stay(i)
            mover.send(pos, i.toFloat())
        }
    }

    /** Back to the first row. From far down it starts close by, so it's quick however many groups there are. */
    fun top(mover: Mover) {
        stay(0)
        if (pos.value > 2f) pos.jump(1.6f)
        mover.send(pos, 0f)
    }
}

@Composable
fun Home(
    laptops: Laptops,
    store: Store,
    home: HomeState,
    active: Boolean,
    pictures: Pictures,
    stage: Stage,
    open: (Movie, RectF) -> Unit,
    openLaptops: () -> Unit,
) {
    val mover = LocalMover.current
    val density = LocalDensity.current
    // If the laptop goes away, home fades out with its films still in place, instead of emptying first.
    val there = laptops.found.values.filter { it.joined }.map { it.name }
    val found by remember { derivedStateOf { laptops.movies } }
    val made by remember { derivedStateOf { laptops.groups } }
    val last = remember {
        object {
            var names = emptyList<String>()
            var movies = emptyList<Movie>()
            var groups = emptyList<Group>()
        }
    }
    if (there.isNotEmpty()) {
        last.names = there
        last.movies = found
        last.groups = made
    }
    val names = last.names
    val movies = last.movies
    val groups = last.groups
    val rows = remember(movies, groups, store.version) {
        buildList {
            val resume = movies
                .mapNotNull { m -> store.place(m.key)?.takeIf { it.inProgress }?.let { m to it.at } }
                .sortedByDescending { it.second }
                .map { it.first }
            if (resume.isNotEmpty()) add(Line(KEEP, "Keep watching", resume))
            val film = movies.associateBy { it.key }
            val own =
                groups.map { g -> Line(g.id, g.name, g.films.mapNotNull(film::get)) }.filter { it.films.isNotEmpty() }
            addAll(own)
            if (movies.isNotEmpty()) add(Line("all", if (own.isEmpty()) "Movies" else "All movies", movies))
            if (own.isEmpty() && movies.size > 8) {
                // until you make your own groups, and once there is enough to browse
                movies.filter { it.quality == "4K" }.takeIf { it.size in 3 until movies.size }?.let {
                    add(Line("4k", "In 4K", it))
                }
                movies
                    .flatMap { m -> m.languages.map { it to m } }
                    .groupBy({ it.first }, { it.second })
                    .filter { it.value.size in 3 until movies.size }.entries
                    .sortedByDescending { it.value.size }
                    .take(5)
                    .forEach { add(Line("in ${it.key}", "In ${it.key}", it.value)) }
            }
        }.also(home::settle)
    }
    val shelfFocus = remember { FocusRequester() }
    val laptopFocus = remember { FocusRequester() }
    LaunchedEffect(active, rows.isEmpty()) {
        if (active) {
            withFrameNanos {}
            runCatching { (if (rows.isEmpty()) laptopFocus else shelfFocus).requestFocus() }
        }
    }

    val row = rows.getOrNull(home.row)
    val shelf = row?.let { home.shelves[it.id] }
    val film = shelf?.let { row.films.getOrNull(it.at) }
    LaunchedEffect(rows, home.row, shelf?.at) {
        val near = listOf(0, 1, -1, 2, 3, 4, 5, 6, 7, -2, 8)
        val then = rows.getOrNull(home.row + 1)
        if (row != null) {
            val here = near.mapNotNull { row.films.getOrNull(shelf!!.at + it) }
            val below = then?.let { r ->
                val s = home.shelves[r.id]!!.at
                near.mapNotNull { r.films.getOrNull(s + it) }
            }
            // A film can be in both rows, and its picture is only needed once.
            pictures.want((here + below.orEmpty()).distinctBy { it.key })
        }
    }
    val art = film?.let { pictures[it] }
    // However many groups there are, only the rows around you exist. The ones further on are made while you rest, not
    // while you move.
    var ready by remember { mutableIntStateOf(home.row) }
    LaunchedEffect(home.row) {
        delay(260)
        ready = home.row
    }
    val measure = rememberTextMeasurer(1)
    val written = remember { HashMap<String, TextLayoutResult>() }
    BackHandler(active && home.row > 0) { home.top(mover) }
    LaunchedEffect(art, active) {
        if (active && art != null) {
            delay(170)
            stage.glow(art.glow)
            delay(500)
            pictures.full(film)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = EdgeX, end = EdgeX, top = 17.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Wordmark()
            Spacer(Modifier.weight(1f))
            Lit {
                Press(
                    when (names.size) {
                        0 -> "Laptops"
                        1 -> names[0]
                        else -> "${names.size} laptops"
                    },
                    Modifier.focusRequester(laptopFocus).focusProperties {
                        down = shelfFocus
                        left = shelfFocus
                    }.semantics { contentDescription = "Laptops" },
                    Icons.laptop,
                    bare = true,
                    onClick = openLaptops,
                )
            }
            Spacer(Modifier.width(10.dp))
            Clock()
        }
        if (film == null) {
            Column(Modifier.padding(start = EdgeX, top = 170.dp).width(560.dp)) {
                T("No movies yet", 50f, font = Wide)
                T(
                    "On your laptop, open Parda and choose Add Movies. They appear here in a few seconds.",
                    18f,
                    Haze,
                    modifier = Modifier.padding(top = 14.dp),
                )
            }
            return@Box
        }
        key(film.key) {
            val a = remember { Glide(0f, 14f).also { mover.send(it, 1f) } }
            Column(
                Modifier.padding(start = EdgeX).height(200.dp).graphicsLayer {
                    alpha = a.value
                    translationX = (1 - a.value) * 10.dp.toPx()
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                },
                verticalArrangement = Arrangement.Bottom,
            ) {
                Title(film.title, listOf(64f, 54f, 45f, 37f), 848.dp)
                Spacer(Modifier.height(11.dp))
                Facts(film, 16f) {
                    if (film.languages.isNotEmpty()) T(film.languages.joinToString(", "), 16f, Haze, lines = 1)
                }
            }
        }
        val go = {
            home.spot(density)?.let { open(film, it) }
            Unit
        }
        val last = remember { longArrayOf(0) }
        Box(
            Modifier
                .fillMaxSize()
                .focusRequester(shelfFocus)
                .onFocusChanged { mover.send(home.lit, if (it.isFocused) 1f else 0f) }
                .onKeyEvent { e ->
                    val k = e.nativeKeyEvent
                    val r = rows.getOrNull(home.row) ?: return@onKeyEvent false
                    val side = k.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || k.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                    val updown = k.keyCode == KeyEvent.KEYCODE_DPAD_UP || k.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                    val ok = k.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                        k.keyCode == KeyEvent.KEYCODE_ENTER ||
                        k.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                    if (!side && !updown && !ok) return@onKeyEvent false
                    if (k.action != KeyEvent.ACTION_DOWN) return@onKeyEvent true
                    // holding a button moves at a pace you can follow
                    if (k.repeatCount > 0) {
                        if (ok || k.eventTime - last[0] < (if (side) 95 else 220)) return@onKeyEvent true
                    }
                    last[0] = k.eventTime
                    when {
                        ok -> go()
                        side -> home.side(if (k.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1, mover)
                        k.keyCode == KeyEvent.KEYCODE_DPAD_UP && home.row == 0 -> if (k.repeatCount == 0) {
                            laptopFocus.requestFocus()
                        }
                        else -> home.down(if (k.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1, mover)
                    }
                    true
                }
                .semantics {
                    role = Role.Button
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = "${row.name}: ${film.title}, ${length(film.durationMs)}"
                    onClick {
                        go()
                        true
                    }
                }
                .focusable()
        ) {
            rows.forEachIndexed { i, r ->
                if (abs(i - home.row) <= 2 || abs(i - ready) <= 3) {
                    key(r.id) {
                        val s = home.shelves[r.id]!!
                        val here by remember(i) { derivedStateOf { (1 - abs(i - home.pos.value)).coerceIn(0f, 1f) } }
                        Column(Modifier.graphicsLayer {
                            val d = i - home.pos.value
                            translationY =
                                (ShelfY - LabelH).toPx() + if (d >= 0) d * ShelfStep.toPx() else d * 64.dp.toPx()
                            alpha = if (d >= 1.17f) {
                                0f // below the screen
                            } else if (d >= 0) {
                                1 - .55f * d.coerceAtMost(1f)
                            } else {
                                (1 + d * 1.7f).coerceAtLeast(0f)
                            }
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                        }) {
                            T(
                                r.name,
                                15.5f,
                                weight = FontWeight.Medium,
                                modifier = Modifier.padding(start = EdgeX).height(LabelH),
                                lines = 1,
                            )
                            Folds(r.films, s, { here }, { home.lit.value }, pictures, store, measure, written)
                        }
                    }
                }
            }
        }
    }
}

/** How far a row has slid to the left, so the open fold stays in view with one fold before it. */
private fun androidx.compose.ui.unit.Density.slideBy(pos: Float, count: Int, width: Float): Float {
    val step = (SlimW + Gap).toPx()
    val all = EdgeX.toPx() * 2 + count * step - Gap.toPx() + (OpenW - SlimW).toPx()
    return within((pos - 1) * step, 0f, max(0f, all - width))
}

@Composable
private fun Folds(
    films: List<Movie>,
    shelf: Shelf,
    here: () -> Float,
    lit: () -> Float,
    pictures: Pictures,
    store: Store,
    measure: TextMeasurer,
    names: HashMap<String, TextLayoutResult>,
) {
    val box = remember { RectF() }
    val parts = remember(films, store.version) { films.map { m -> store.place(m.key)?.takeIf { it.inProgress }?.part } }
    fun DrawScope.name(m: Movie) = names.getOrPut(m.key) {
        val room = (SlimW - 17.dp).roundToPx()
        val longest = m.title.split(' ').maxBy { it.length }
        val size = listOf(15f, 14f, 13f, 12f).firstOrNull {
            measure.measure(longest, type(it, Slim), softWrap = false).size.width <= room
        } ?: 12f
        measure.measure(
            m.title, type(size, Slim), TextOverflow.Ellipsis, maxLines = 4, constraints = Constraints(maxWidth = room)
        )
    }
    Canvas(Modifier.fillMaxWidth().height(FoldH + 10.dp)) {
        val slim = SlimW.toPx()
        val gap = Gap.toPx()
        val wide = OpenW.toPx()
        val r = 8.dp.toPx()
        val h = FoldH.toPx()
        val pos = shelf.pos.value
        val on = here()
        val light = if (on > 0f) lit() else 0f
        var x = EdgeX.toPx() - slideBy(pos, films.size, size.width)
        for (i in films.indices) {
            val open = on * (1 - abs(pos - i)).coerceAtLeast(0f)
            val w = slim + (wide - slim) * open
            if (x > size.width) break
            if (x + w > 0) {
                val m = films[i]
                val a = pictures[m]
                val seen = a?.shown?.value ?: 0f
                if (seen < 1f) drawRoundRect(Dusk, Offset(x, 0f), Size(w, h), CornerRadius(r))
                if (a != null) {
                    drawIntoCanvas { c ->
                        val n = c.nativeCanvas
                        // Folded, it shows the part worth looking at. Open, it shows everything.
                        val left = within(x + w / 2 - (a.look + (.5f - a.look) * open) * wide, x + w - wide, x)
                        n.save()
                        n.translate(left, 0f)
                        box.set(x - left, 0f, x - left + w, h)
                        val colour = smooth(.08f, .85f, open) * light // it loses its colour when you leave the row
                        if (colour < 1f) {
                            a.moonPaint.alpha = (255 * seen).roundToInt()
                            n.drawRoundRect(box, r, r, a.moonPaint)
                        }
                        if (colour > 0f) {
                            a.lightPaint.alpha = (255 * seen * colour).roundToInt()
                            n.drawRoundRect(box, r, r, a.lightPaint)
                        }
                        n.restore()
                    }
                }
                val words = 1 - smooth(0f, .32f, open)
                if (words > .01f) {
                    val t = name(m)
                    drawText(t, Moon, Offset(x + 9.dp.toPx(), h - 11.dp.toPx() - t.size.height), alpha = words)
                }
                parts[i]?.let { part ->
                    // how far you are: just under the picture, so it never runs through words in the still
                    val line = 2.5.dp.toPx()
                    val y = h + 7.dp.toPx()
                    val c = CornerRadius(line / 2)
                    drawRoundRect(Moon, Offset(x, y), Size(w, line), c, alpha = .2f)
                    drawRoundRect(Moon, Offset(x, y), Size(max(line, w * part.coerceIn(0f, 1f)), line), c)
                }
            }
            x += w + gap
        }
    }
}

@Composable
fun Film(m: Movie, laptops: Laptops, store: Store, active: Boolean, play: (Long) -> Unit) {
    val place = remember(m.key, store.version) { store.place(m.key) }
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    var check by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    LaunchedEffect(active) {
        if (active) {
            withFrameNanos {}
            runCatching { focus.requestFocus() }
        }
    }
    Column(
        Modifier.fillMaxSize().padding(start = EdgeX, end = EdgeX, bottom = 30.dp),
        verticalArrangement = Arrangement.Bottom,
    ) {
        Title(m.title, listOf(82f, 68f, 56f, 46f), 848.dp)
        Spacer(Modifier.height(14.dp))
        Facts(m, 17f) {
            val left = m.durationMs - (place?.takeIf { it.inProgress }?.positionMs ?: 0)
            Clock(left, "Ends at ", 17f, Moon.copy(alpha = .8f))
        }
        Spacer(Modifier.height(22.dp))
        Lit {
            Row(horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                if (place?.inProgress == true) {
                    Press("Resume at ${clock(place.positionMs)}", Modifier.focusRequester(focus), Icons.play) {
                        play(place.positionMs)
                    }
                    Press("Play from start", icon = Icons.again) { play(0) }
                } else {
                    Press("Play", Modifier.focusRequester(focus), Icons.play) { play(0) }
                }
                Press(
                    if (place?.watched == true) "Mark as not watched" else "Mark as watched",
                    icon = if (place?.watched == true) Icons.cross else Icons.check,
                ) { store.setWatched(m, place?.watched != true) }
                Press("Check Wi-Fi", icon = Icons.wifi) {
                    if (!checking) {
                        checking = true
                        check = "Checking for 6 seconds…"
                        scope.launch {
                            check = runCatching { laptops.speed(m) }.fold(
                                { got ->
                                    val need = m.bitrate / 1e6
                                    val least = need.roundToInt().coerceAtLeast(1)
                                    "${got.roundToInt()} Mbps here. This movie needs about $least. " + when {
                                        got > need * 2.5 -> "It should play smoothly in original quality."
                                        got > need * 1.4 ->
                                            "It should play, but busy scenes may pause. " +
                                                "Move the TV or laptop closer to the router if they do."
                                        else ->
                                            "Too slow for original quality. " +
                                                "Choose a lower one under Quality while watching."
                                    }
                                },
                                { "Couldn’t check. Make sure ${m.host.name} is awake." },
                            )
                            checking = false
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(26.dp))
        val subs = (m.subs.map { it.language } + m.side.map { it.language }).mapNotNull(::languageName).distinct()
        Row(Modifier.height(88.dp), horizontalArrangement = Arrangement.spacedBy(38.dp)) {
            Note("Audio", if (m.languages.isEmpty()) {
                m.audio.map(::soundName).distinct().joinToString(", ")
            } else {
                join(m.languages)
            })
            if (m.subs.isNotEmpty() || m.side.isNotEmpty()) {
                Note("Subtitles", if (subs.isEmpty()) "Available" else join(subs))
            }
            Note("Playing from", m.host.name)
            check?.let { Note("Wi-Fi", it, 300) }
        }
    }
}

@Composable
private fun Note(name: String, value: String, width: Int = 280) {
    Column(Modifier.widthIn(max = width.dp)) {
        T(name, 13.5f, Haze, lines = 1)
        T(value, 15.5f, lines = 3)
    }
}

@Composable
fun LaptopsScreen(laptops: Laptops, first: Boolean, active: Boolean) {
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf<Laptop?>(null) }
    var code by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var on by remember { mutableStateOf("") }
    var ask by remember { mutableStateOf<Job?>(null) }
    val focus = remember { FocusRequester() }
    val list = laptops.found.values.sortedBy { it.name }
    // The light stays on the laptop you chose, even when others come and go around it.
    val start = list.firstOrNull { it.id == on } ?: list.firstOrNull { it.joined } ?: list.firstOrNull()
    BackHandler(active && asking != null) {
        ask?.cancel()
        asking = null
    }
    LaunchedEffect(list.size, asking, active, laptops.searched) {
        if (active) {
            delay(60)
            runCatching { focus.requestFocus() }
        }
    }
    if (!first && asking == null) About()
    Column(
        Modifier.fillMaxSize().padding(horizontal = EdgeX, vertical = 40.dp), verticalArrangement = Arrangement.Center
    ) {
        val a = asking
        if (a != null) {
            Title("Say yes on ${a.name}", listOf(50f, 42f, 35f), 848.dp)
            T(
                "Open Parda on the laptop. If it shows this number, choose Allow.",
                18f,
                Haze,
                modifier = Modifier.padding(top = 12.dp, bottom = 34.dp),
            )
            Row(
                Modifier.height(148.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                code?.forEach { d ->
                    Box(
                        Modifier
                            .size(104.dp, 148.dp)
                            .background(Dusk.copy(alpha = .8f), RoundedCornerShape(12.dp))
                            .border(1.dp, Moon.copy(alpha = .14f), RoundedCornerShape(12.dp)),
                        Alignment.Center,
                    ) { T("$d", 78f, font = Wide) }
                } ?: Waiting()
            }
        } else {
            T(if (first) "Find your movies" else "Laptops", 56f, font = Wide)
            T(
                when {
                    list.isNotEmpty() -> "Choose the laptop your movies are on."
                    laptops.searched ->
                        "No laptop found. Open Parda on the laptop, and check it’s on the same Wi-Fi as this TV."
                    else -> "Looking for a laptop with Parda open…"
                },
                18f,
                Haze,
                modifier = Modifier.padding(top = 12.dp, bottom = 26.dp).width(620.dp),
            )
            if (list.isNotEmpty()) {
                Lit(Modifier.padding(start = 0.dp).width(560.dp), 14.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        list.forEach { l ->
                            key(l.id) {
                                val aim = if (l.id == start?.id) Modifier.focusRequester(focus) else Modifier
                                Pick(
                                    l.name,
                                    aim.onFocusChanged { if (it.isFocused) on = l.id },
                                    if (l.joined) "Connected" else "Connect",
                                    l.joined,
                                    Icons.laptop,
                                ) {
                                    if (l.joined) return@Pick
                                    asking = l
                                    code = null
                                    note = null
                                    ask = scope.launch {
                                        val ok = runCatching { laptops.join(l) { code = it } }.getOrDefault(false)
                                        if (!isActive) return@launch // you pressed Back
                                        if (ok) delay(300) // the number stays put while its page leaves
                                        asking = null
                                        if (!ok) {
                                            note = "${l.name} didn’t allow this TV, or nobody answered. " +
                                                "Try again when you’re at the laptop."
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (list.isEmpty() && !laptops.searched) Waiting(Modifier.padding(top = 4.dp))
            if (list.isNotEmpty() || laptops.searched) {
                Lit(Modifier.padding(top = if (list.isEmpty()) 0.dp else 20.dp)) {
                    Press("Look again", if (list.isEmpty()) Modifier.focusRequester(focus) else Modifier, Icons.again) {
                        scope.launch { laptops.lookAgain() }
                    }
                }
            }
            note?.let { T(it, 16f, modifier = Modifier.padding(top = 20.dp).width(620.dp)) }
        }
    }
}

/** Beside the laptops: which Parda this is, and where it comes from. */
@Composable
private fun About() {
    val context = LocalContext.current
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
    Box(Modifier.fillMaxSize().padding(end = EdgeX), Alignment.CenterEnd) {
        Column(Modifier.width(236.dp)) {
            PageCode(Modifier.semantics { contentDescription = "Code for github.com/pragunbhatt/parda" })
            T("Like Parda?", 18f, weight = FontWeight.Medium, modifier = Modifier.padding(top = 16.dp))
            T(
                "Scan this with your phone and give it a star on GitHub. It helps other people find it.",
                15.5f,
                Haze,
                modifier = Modifier.padding(top = 3.dp),
            )
            T("Version $version", 13.5f, Haze, modifier = Modifier.padding(top = 14.dp), lines = 1)
        }
    }
}
