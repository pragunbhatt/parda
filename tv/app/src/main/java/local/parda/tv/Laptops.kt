package local.parda.tv

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class Refused : Exception()

data class Laptop(
    val id: String,
    val name: String,
    val base: String,
    val joined: Boolean,
    val movies: List<Movie> = emptyList(),
    val groups: List<Group> = emptyList(),
)

/** Finds laptops running Parda, keeps their film lists fresh, and asks new ones for permission. */
class Laptops(private val context: Context, private val store: Store) {
    val found = mutableStateMapOf<String, Laptop>()
    var searched by mutableStateOf(false)
        private set
    var paused = false
    private val addresses = ConcurrentHashMap.newKeySet<String>()
    private val misses = HashMap<String, Int>()

    private val http =
        OkHttpClient.Builder().connectTimeout(2500, TimeUnit.MILLISECONDS).readTimeout(8, TimeUnit.SECONDS).build()

    private val quick =
        http.newBuilder().connectTimeout(500, TimeUnit.MILLISECONDS).readTimeout(1, TimeUnit.SECONDS).build()

    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var listener: NsdManager.DiscoveryListener? = null
    private val waiting = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    val movies: List<Movie>
        get() =
            found.values.flatMap { it.movies }.filter { it.available }.sortedByDescending { it.addedAt }.distinctBy {
                it.key
            }

    /** Everyone's groups, each laptop's in its own order. Two laptops with a "Comedy" share one row. */
    val groups: List<Group>
        get() = found.values
            .sortedBy { it.name + it.id }
            .flatMap { it.groups }
            .groupBy { it.name.lowercase() }.values
            .map { same -> same[0].copy(films = same.flatMap { it.films }.distinct()) }

    private fun get(client: OkHttpClient, url: String): JSONObject = client
        .newCall(Request.Builder().url(url).build())
        .execute()
        .use { r ->
            if (r.code == 401) throw Refused()
            if (!r.isSuccessful) error("HTTP ${r.code}")
            JSONObject(r.body.string())
        }

    suspend fun run() = coroutineScope {
        listen()
        try {
            var round = 0
            while (isActive) {
                if (!paused) {
                    refresh()
                    if (found.isEmpty() && round % 5 == 1) {
                        sweep()
                        refresh()
                    }
                    if (round >= 1) searched = true
                    round++
                }
                delay(if (found.isEmpty()) 2500 else 8000)
            }
        } finally {
            listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
            listener = null
        }
    }

    suspend fun lookAgain() {
        searched = false
        sweep()
        refresh()
        searched = true
    }

    private suspend fun refresh() {
        val known = store.hosts()
        val seen = coroutineScope {
            (addresses + known.map { it.base }).distinct().map { base ->
                async(Dispatchers.IO) {
                    runCatching {
                        val h = get(http, "$base/health")
                        val id = h.getString("id")
                        val name = h.getString("name")
                        val mine = store.hosts().find { it.id == id }
                            ?: return@runCatching Laptop(id, name, base, false)
                        val host = mine.copy(base = base, name = name).also { if (it != mine) store.saveHost(it) }
                        try {
                            val all = get(http, host.url("/library"))
                            val movies = parseMovies(all, host)
                            Laptop(id, name, base, true, movies, parseGroups(all, movies))
                        } catch (_: Refused) {
                            // removed at the laptop
                            store.forgetHost(id)
                            Laptop(id, name, base, false)
                        }
                    }.getOrNull()
                }
            }.awaitAll().filterNotNull()
        }
        for (l in seen) {
            misses.remove(l.id)
            if (found[l.id] != l) found[l.id] = l
        }
        // One slow answer shouldn't make films vanish from the screen.
        for (id in found.keys.toList()) {
            if (seen.none { it.id == id }) {
                val n = (misses[id] ?: 0) + 1
                misses[id] = n
                if (n >= 3) found.remove(id)
            }
        }
    }

    /** Some TVs and routers block automatic discovery, so also knock on each address of the home network. */
    private suspend fun sweep() = withContext(Dispatchers.IO) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val me = cm
            .getLinkProperties(cm.activeNetwork)?.linkAddresses
            ?.map { it.address }
            ?.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
            ?: return@withContext
        val net = me.substringBeforeLast('.')
        val gate = Semaphore(40)
        (1..254).map { n ->
            launch {
                gate.withPermit {
                    val base = "http://$net.$n:8787"
                    runCatching { if (get(quick, "$base/health").optString("app") == "parda") addresses += base }
                }
            }
        }.joinAll()
    }

    private fun listen() {
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceLost(s: NsdServiceInfo) {}

            override fun onServiceFound(s: NsdServiceInfo) {
                synchronized(waiting) { waiting += s }
                resolveNext()
            }
        }
        runCatching {
            nsd.discoverServices("_parda._tcp", NsdManager.PROTOCOL_DNS_SD, l)
            listener = l
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        val s = synchronized(waiting) {
            if (resolving) return
            waiting.removeFirstOrNull()?.also { resolving = true }
        } ?: return
        val done = {
            synchronized(waiting) { resolving = false }
            resolveNext()
        }
        runCatching {
            nsd.resolveService(s, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, e: Int) = done()

                override fun onServiceResolved(i: NsdServiceInfo) {
                    (i.host as? Inet4Address)?.hostAddress?.let { addresses += "http://$it:${i.port}" }
                    done()
                }
            })
        }.onFailure { done() }
    }

    private fun tvName() = Settings.Global.getString(context.contentResolver, "device_name")?.ifBlank { null }
        ?: Build.MODEL

    /** Calls [code] with the number to compare, then waits for the answer at the laptop. */
    suspend fun join(l: Laptop, code: (String) -> Unit): Boolean = withContext(Dispatchers.IO) {
        val body = JSONObject().put("name", tvName()).toString().toRequestBody("application/json".toMediaType())
        val ask = http.newCall(Request.Builder().url("${l.base}/join").post(body).build()).execute().use {
            check(it.isSuccessful)
            JSONObject(it.body.string())
        }
        withContext(Dispatchers.Main) { code(ask.getString("code")) }
        repeat(145) {
            delay(2000)
            val a = runCatching { get(http, "${l.base}/join/${ask.getString("id")}") }.getOrNull() ?: return@repeat
            when (a.getString("answer")) {
                "yes" -> {
                    store.saveHost(Host(l.id, l.name, l.base, a.getString("key")))
                    withContext(Dispatchers.Main) { refresh() }
                    return@withContext true
                }
                "no" -> return@withContext false
            }
        }
        false
    }

    /** Downloads part of the film for a few seconds and returns megabits per second. */
    suspend fun speed(m: Movie): Double = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(m.host.url("/stream/${m.id}")).build()).execute().use { r ->
            check(r.isSuccessful)
            val s = r.body.byteStream()
            val buf = ByteArray(1 shl 18)
            var bytes = 0L
            var start = 0L
            val begin = System.nanoTime()
            while (isActive) {
                val n = s.read(buf)
                if (n < 0) break
                val now = System.nanoTime()
                // skip the slow first moment
                if (now - begin > 700_000_000L) { if (start == 0L) start = now else bytes += n }
                if (now - begin > 5_700_000_000L) break
            }
            val secs = (System.nanoTime() - start) / 1e9
            check(start != 0L && secs > 0.3)
            bytes * 8 / secs / 1e6
        }
    }
}
