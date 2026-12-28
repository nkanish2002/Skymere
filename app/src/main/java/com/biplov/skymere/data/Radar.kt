package com.biplov.skymere.data

import com.biplov.skymere.BuildConfig
import com.biplov.skymere.map.Bounds
import com.biplov.skymere.map.Geo
import com.biplov.skymere.map.TileXY
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** One frame of the radar: the time it shows, in unix seconds, and the path of its tiles on the host the index names. Frames are never invented: one the answer leaves without a time or a path is left out. */
data class RadarFrame(val time: Long, val path: String)

/**
 * RainViewer's weather-maps index: the host its tiles live on, when the index was generated in unix seconds, and
 * the frames it lists — the past two hours and the nowcast. [fetchedAt] is when the app fetched it, in milliseconds,
 * as [Grid]'s is. Throws when the text is no such answer, so the caller keeps the last index or shows nothing,
 * never a frame of its own.
 */
data class RadarIndex(val host: String, val generated: Long, val past: List<RadarFrame>, val nowcast: List<RadarFrame>, val fetchedAt: Long) {
    /** Every frame to play, oldest first with the nowcast last; the nowcast may be empty, as it is when there is none to issue. */
    val frames: List<RadarFrame> get() = (past + nowcast).sortedBy { it.time }
    /** The newest frame, the one that stands still when Android's animations are off; null without any frame. */
    val latest: RadarFrame? get() = frames.maxByOrNull { it.time }
}

/**
 * The rain and snow radar from RainViewer's public weather-maps API, on personal-use terms (design 2.2 and
 * watchpoint 3): no key anywhere, the past two hours in steps of 10 minutes and the nowcast, one colour scheme,
 * and a highest zoom of 7 since 2026-01. The service promises no availability; a failure here draws nothing and
 * says so in one line (design 4.7), and the layer never blocks the map or the other layers.
 *
 * The tripwire is [enabled], [BuildConfig.MAP_RADAR]: the API is for personal and educational use only, and this
 * fork is personal (amendment v1.1). A public or paid build flips the flag in app/build.gradle.kts, and then every
 * address below stays unbuilt — no request is made and the layer is never shown — until the use is agreed anew
 * with RainViewer (design 4.9, decision 9.4).
 */
object Radar {
    /** The index of the weather maps: the tile host, the frames of the past two hours and the nowcast. */
    const val INDEX_URL = "https://api.rainviewer.com/public/weather-maps.json"
    /** The credit RainViewer asks for, shown whenever the radar is on (design 4.8 and the amendment's line on 7.4). */
    const val CREDIT = "Weather data by RainViewer"
    /** Where the credit's tap opens. */
    const val LINK = "https://www.rainviewer.com/"
    /** What the screen reader says of the credit and of its tap, as watchpoint 11 and the house rule ask. */
    const val CREDIT_HINT = "$CREDIT, tap to open rainviewer.com"
    /** The highest zoom a radar tile exists at, the server's limit since 2026-01 (design 2.2). A view past it shows [PAST_ZOOM] and asks for no tile. */
    const val MAX_ZOOM = 7
    /** The caption over a view past [MAX_ZOOM]: the server has no tile there, and none is asked for. */
    const val PAST_ZOOM = "Radar unavailable past this zoom"
    /** The caption where the coverage mask says there is no radar over the view, telling "not raining" from "no radar here" (design 4.9). */
    const val NO_DATA = "Radar coverage"
    /** The most radar tiles one view asks for, beside the one coverage tile: a view needs at most four (design 4.9), and the server allows 100 requests a minute per address. */
    const val MAX_TILES = 4
    /** The side of a radar tile in pixels, and the colour scheme: Universal Blue, the only one left since 2026-01 (design 4.9). */
    const val TILE_PX = 512
    const val SCHEME = 2
    /** The index is asked for again when it is this old, by the [Pacing] rule on its generated time (design 4.9). */
    const val FRESH = 10 * 60_000L

    /** Whether this build carries the radar layer at all: [BuildConfig.MAP_RADAR], true on this personal fork. */
    val enabled: Boolean get() = BuildConfig.MAP_RADAR

    /**
     * The index as text, or null when the flag is off — then no request is made at all, which is the point of the
     * flag. When it is on, the answer comes back as it is, and a service that cannot be reached throws as the rest
     * of the app throws. Calls block, so never call it on the interface thread.
     */
    fun fetch(get: (String) -> String = ::download, on: Boolean = enabled): String? = if (!on) null else get(INDEX_URL)

    /**
     * The index in the answer of [INDEX_URL]: the host its tiles live on, its generated time, and the frames of
     * the past and the nowcast. Throws [JSONException] when the text is no such answer — no host the app can use,
     * or no radar in it — while a frame the answer leaves without a time or a path is simply left out. The host
     * must be an address over https, so a damaged answer cannot point the tiles elsewhere.
     */
    fun parse(json: String, fetchedAt: Long = 0): RadarIndex {
        val root = JSONObject(json)
        val host = root.optString("host").trim().trimEnd('/')
        if (!host.startsWith("https://") || host.length <= "https://".length) throw JSONException("The radar service named no host")
        val radar = root.optJSONObject("radar") ?: throw JSONException("The radar service sent no radar")
        fun frames(name: String) = radar.optJSONArray(name)?.let { a ->
            List(a.length()) { a.optJSONObject(it) }.mapNotNull { f ->
                f ?: return@mapNotNull null
                val time = f.optLong("time", 0); val path = f.optString("path").trim()
                if (time > 0 && path.startsWith('/')) RadarFrame(time, path) else null
            }
        } ?: emptyList()
        return RadarIndex(host, root.optLong("generated"), frames("past"), frames("nowcast"), fetchedAt)
    }

    /**
     * The address of one radar tile of [frame] at column [x], row [y], in the form the service documents (design
     * 4.9): `{host}{path}/512/{z}/{x}/{y}/2/1_1.png`, size 512, Universal Blue, smoothed with snow in its own
     * colour. Null when the flag is off — a public build builds no radar address at all — when [zoom] is past
     * [MAX_ZOOM], where the server has no tile and the map shows [PAST_ZOOM] instead, or when the row is off the
     * map; a column wraps around the map, as the base tiles' do.
     */
    fun tileUrl(index: RadarIndex, frame: RadarFrame, zoom: Int, x: Int, y: Int, on: Boolean = enabled): String? {
        if (!on || !inMap(zoom, y)) return null
        val side = Geo.tilesPerSide(zoom)
        return "${index.host}${frame.path}/$TILE_PX/$zoom/${Math.floorMod(x, side)}/$y/$SCHEME/1_1.png"
    }

    /**
     * The address of the one coverage tile of a view: `/v2/coverage/0/512/{z}/{x}/{y}/0/0_0.png`, black where
     * there is no radar, which tells "not raining" from "no radar here" (design 4.9). Null as [tileUrl] is null.
     */
    fun coverageUrl(index: RadarIndex, zoom: Int, x: Int, y: Int, on: Boolean = enabled): String? {
        if (!on || !inMap(zoom, y)) return null
        val side = Geo.tilesPerSide(zoom)
        return "${index.host}/v2/coverage/0/$TILE_PX/$zoom/${Math.floorMod(x, side)}/$y/0/0_0.png"
    }

    /**
     * The radar tiles [view] covers at [zoom], the north row first and the west column first as [Geo.tilesCovering]
     * orders them, cut to [MAX_TILES] keeping the north-west corner. Null when the flag is off or [zoom] is past
     * [MAX_ZOOM] — then the map shows [PAST_ZOOM] and asks for nothing, and no address is built.
     */
    fun tilesFor(view: Bounds, zoom: Int, on: Boolean = enabled): List<TileXY>? {
        if (!on || zoom !in 0..MAX_ZOOM) return null
        return Geo.tilesCovering(view, zoom).take(MAX_TILES)
    }

    /** The one coverage tile of [view]: the tile at its middle, or null as [tilesFor] is null. */
    fun coverageFor(view: Bounds, zoom: Int, on: Boolean = enabled): TileXY? = if (!on || zoom !in 0..MAX_ZOOM) null else Geo.tileOf((view.north + view.south) / 2.0, view.west + view.lonSpan / 2.0, zoom)

    /**
     * The caption the radar layer shows instead of tiles (design 4.9 and the S7 task): [PAST_ZOOM] over a view
     * past [MAX_ZOOM], [NO_DATA] where the coverage mask says there is no radar, and nothing otherwise —
     * [covered] null being "not yet known", which draws no caption either.
     */
    fun caption(zoom: Int, covered: Boolean?): String? = when {
        zoom > MAX_ZOOM -> PAST_ZOOM
        covered == false -> NO_DATA
        else -> null
    }

    /** "Radar, 10 minutes ago" — the radar's own time, since the radar does not follow the map's chosen hour (design 4.9). [frame]'s time is in seconds and [now] in milliseconds. */
    fun ageText(frame: RadarFrame, now: Long): String {
        val minutes = (now - frame.time * 1000) / 60_000
        return when {
            minutes < 1 -> "Radar, just now"
            minutes < 60 -> "Radar, $minutes minutes ago"
            minutes < 48 * 60 -> "Radar, ${minutes / 60} h ago"
            else -> "Radar, ${minutes / 1440} days ago"
        }
    }

    private fun inMap(zoom: Int, y: Int) = zoom in 0..MAX_ZOOM && y in 0 until Geo.tilesPerSide(zoom)

    private fun download(url: String): String {
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 10_000; c.readTimeout = 15_000
                val code = c.responseCode
                if (code == 429) throw ServiceException(Trouble.BUSY)
                if (code != 200) throw ServiceException(Trouble.FAULT)
                val out = ByteArrayOutputStream(); val part = ByteArray(8192)
                c.inputStream.use { s -> while (true) { val n = s.read(part); if (n < 0) break; out.write(part, 0, n); if (out.size() > 2_000_000) throw ServiceException(Trouble.FAULT) } }
                return out.toString("UTF-8")
            } finally { c.disconnect() }
        } catch (e: ServiceException) { throw e } catch (e: IOException) { throw ServiceException(Trouble.UNREACHABLE, e) }
    }
}