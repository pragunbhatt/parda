package local.parda.tv

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

data class Place(
    val positionMs: Long,
    val durationMs: Long,
    val at: Long,
    val watched: Boolean,
    val audio: Int?,
    val sub: String?,
) {
    val part get() = if (durationMs > 0) positionMs.toFloat() / durationMs else 0f
    val inProgress get() = !watched && positionMs > 30_000
}

/** Everything this TV remembers: laptops it may use, your place in each film, and playback choices. */
class Store(context: Context) {
    private val p = context.getSharedPreferences("parda", Context.MODE_PRIVATE)

    /** Reading this makes a screen refresh when something is saved. */
    var version by mutableIntStateOf(0)
        private set

    fun hosts(): List<Host> = p.all.filterKeys { it.startsWith("host:") }.values.map { JSONObject(it as String) }.map {
        Host(it.getString("id"), it.getString("name"), it.getString("base"), it.getString("key"))
    }

    fun saveHost(h: Host) = p
        .edit()
        .putString(
            "host:${h.id}",
            JSONObject().put("id", h.id).put("name", h.name).put("base", h.base).put("key", h.key).toString(),
        )
        .apply()

    fun forgetHost(id: String) = p.edit().remove("host:$id").apply()

    fun place(key: String): Place? = p.getString("place:$key", null)?.let(::JSONObject)?.let {
        Place(
            it.optLong("pos"),
            it.optLong("dur"),
            it.optLong("at"),
            it.optBoolean("watched"),
            if (it.has("audio")) it.getInt("audio") else null,
            if (it.has("sub")) it.getString("sub") else null,
        )
    }

    private fun put(key: String, x: Place) {
        val j = JSONObject().put("pos", x.positionMs).put("dur", x.durationMs).put("at", x.at).put("watched", x.watched)
        x.audio?.let { j.put("audio", it) }
        x.sub?.let { j.put("sub", it) }
        p.edit().putString("place:$key", j.toString()).apply()
        version++
    }

    private fun of(m: Movie) = place(m.key) ?: Place(0, m.durationMs, 0, false, null, null)

    fun savePosition(m: Movie, pos: Long, dur: Long) {
        val finished = dur > 0 && pos > dur * 0.95
        put(m.key, of(m).copy(
            positionMs = if (finished) 0 else pos,
            durationMs = dur,
            at = System.currentTimeMillis(),
            watched = finished,
        ))
    }

    fun setWatched(m: Movie, watched: Boolean) =
        put(m.key, of(m).copy(positionMs = 0, watched = watched, at = System.currentTimeMillis()))

    fun saveTracks(m: Movie, audio: Int, sub: String) = put(m.key, of(m).copy(audio = audio, sub = sub))

    private fun text(k: String, d: String) = p.getString(k, d)!!

    var audioLanguage: String
        get() = text("audioLanguage", "")
        set(v) = p.edit().putString("audioLanguage", v).apply()

    /** Empty means off. */
    var subLanguage: String
        get() = text("subLanguage", "")
        set(v) = p.edit().putString("subLanguage", v).apply()

    var subSize: String
        get() = text("subSize", "Medium")
        set(v) = p.edit().putString("subSize", v).apply()

    var subLook: String
        get() = text("subLook", "Outline")
        set(v) = p.edit().putString("subLook", v).apply()

    var matchFrames: Boolean
        get() = p.getBoolean("matchFrames", false)
        set(v) = p.edit().putBoolean("matchFrames", v).apply()
}
