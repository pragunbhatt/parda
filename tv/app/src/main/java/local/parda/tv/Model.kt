package local.parda.tv

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class Host(val id: String, val name: String, val base: String, val key: String) {
    fun url(path: String) = "$base$path?key=$key"
}

data class AudioTrack(
    val index: Int,
    val codec: String,
    val language: String?,
    val title: String?,
    val channels: Int,
    val profile: String?,
)

data class SubTrack(
    val index: Int,
    val codec: String,
    val language: String?,
    val title: String?,
    val text: Boolean,
    val forced: Boolean,
)

data class SideSub(val n: Int, val name: String, val format: String, val language: String?)
data class Chapter(val startMs: Long, val title: String?)
data class Thumbs(val every: Int, val width: Int, val height: Int, val columns: Int, val rows: Int)

data class Movie(
    val id: String,
    val title: String,
    val year: Int?,
    val size: Long,
    val durationMs: Long,
    val bitrate: Long,
    val addedAt: Long,
    val codec: String,
    val width: Int,
    val height: Int,
    val quality: String,
    val hdr: String?,
    val fps: Double,
    val audio: List<AudioTrack>,
    val subs: List<SubTrack>,
    val side: List<SideSub>,
    val chapters: List<Chapter>,
    val thumbs: Thumbs?,
    val lower: List<String>,
    val available: Boolean,
    val picture: Int,
    val host: Host,
) {
    /** Same film on two laptops counts as one, and keeps its place whichever laptop it plays from. */
    val key get() = "${title.lowercase()}|$year|${durationMs / 1000}"
    val card get() = host.url("/image/$id/card") + "&v=$picture"
    val backdrop get() = host.url("/image/$id/backdrop") + "&v=$picture"
    val languages get() = audio.mapNotNull { languageName(it.language) }.distinct()
}

/** A row someone made on their laptop. [films] are film keys, so a film that is on two laptops is in it once. */
data class Group(val id: String, val name: String, val films: List<String>)

private fun JSONObject.str(k: String) = if (isNull(k)) null else optString(k).ifBlank { null }

private fun <T> JSONArray?.map(f: (JSONObject) -> T): List<T> =
    if (this == null) emptyList() else (0 until length()).map { f(getJSONObject(it)) }

fun parseMovies(json: JSONObject, host: Host): List<Movie> = json.getJSONArray("movies").map { m ->
    val v = m.getJSONObject("video")
    Movie(
        m.getString("id"),
        m.getString("title"),
        m.optInt("year").takeIf { it > 0 },
        m.optLong("size"),
        (m.optDouble("duration", 0.0) * 1000).toLong(),
        m.optLong("bitrate"),
        m.optLong("addedAt"),
        v.getString("codec"),
        v.optInt("width"),
        v.optInt("height"),
        v.getString("quality"),
        v.str("hdr"),
        v.optDouble("fps", 0.0),
        m.optJSONArray("audio").map {
            AudioTrack(
                it.getInt("index"),
                it.optString("codec"),
                it.str("language"),
                it.str("title"),
                it.optInt("channels"),
                it.str("profile"),
            )
        },
        m.optJSONArray("subtitles").map {
            SubTrack(
                it.getInt("index"),
                it.optString("codec"),
                it.str("language"),
                it.str("title"),
                it.optBoolean("text"),
                it.optBoolean("forced"),
            )
        },
        m.optJSONArray("sideSubs").map {
            SideSub(it.getInt("n"), it.getString("name"), it.getString("format"), it.str("language"))
        },
        m.optJSONArray("chapters").map { Chapter((it.optDouble("start", 0.0) * 1000).toLong(), it.str("title")) },
        m.optJSONObject("thumbs")?.let {
            Thumbs(it.getInt("every"), it.getInt("width"), it.getInt("height"), it.getInt("columns"), it.getInt("rows"))
        },
        m.optJSONArray("qualities").let { a -> if (a == null) emptyList() else (0 until a.length()).map(a::getString) },
        m.optBoolean("available"),
        m.optInt("picture"),
        host,
    )
}

/** A laptop with an older Parda sends no groups. */
fun parseGroups(json: JSONObject, movies: List<Movie>): List<Group> {
    val keys = movies.associate { it.id to it.key }
    return json.optJSONArray("groups").map { g ->
        val ids = g.getJSONArray("movies")
        Group(g.getString("id"), g.getString("name"), (0 until ids.length()).mapNotNull { keys[ids.getString(it)] })
    }
}

private val threeToTwo = mapOf(
    "hin" to "hi",
    "eng" to "en",
    "tam" to "ta",
    "tel" to "te",
    "kan" to "kn",
    "mal" to "ml",
    "mar" to "mr",
    "ben" to "bn",
    "pan" to "pa",
    "guj" to "gu",
    "urd" to "ur",
    "jpn" to "ja",
    "kor" to "ko",
    "spa" to "es",
    "fra" to "fr",
    "fre" to "fr",
    "deu" to "de",
    "ger" to "de",
    "ita" to "it",
    "zho" to "zh",
    "chi" to "zh",
    "rus" to "ru",
    "ara" to "ar",
    "por" to "pt",
)

fun languageCode(c: String?) = c?.lowercase()?.takeIf { it != "und" && it.isNotBlank() }?.let { threeToTwo[it] ?: it }

fun languageName(c: String?) =
    languageCode(c)?.let { Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH).ifBlank { it } }

fun soundName(a: AudioTrack): String {
    val p = a.profile.orEmpty()
    val kind = when {
        "Atmos" in p -> "Dolby Atmos"
        a.codec == "eac3" -> "Dolby Digital Plus"
        a.codec == "ac3" -> "Dolby Digital"
        a.codec == "truehd" -> "Dolby TrueHD"
        a.codec == "dts" -> if ("DTS" in p) p else "DTS"
        else -> a.codec.uppercase()
    }
    val ch = when (a.channels) {
        0 -> ""
        1 -> " mono"
        2 -> " stereo"
        6 -> " 5.1"
        8 -> " 7.1"
        else -> " ${a.channels} channels"
    }
    return kind + ch
}

/** "English", "English 2" when a file has several tracks that would otherwise read the same. */
fun numbered(names: List<String>): List<String> {
    val seen = HashMap<String, Int>()
    return names.map { n ->
        val c = (seen[n] ?: 0) + 1
        seen[n] = c
        if (c == 1) n else "$n $c"
    }
}

fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun length(ms: Long): String {
    val m = ms / 60000
    return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
}

fun join(l: List<String>) = when (l.size) {
    0 -> ""
    1 -> l[0]
    else -> l.dropLast(1).joinToString(", ") + " and " + l.last()
}
