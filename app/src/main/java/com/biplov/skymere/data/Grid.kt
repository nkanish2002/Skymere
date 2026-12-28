package com.biplov.skymere.data

import com.biplov.skymere.map.Bounds
import com.biplov.skymere.map.Geo
import com.biplov.skymere.map.LatLon
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.math.abs

/**
 * What the service knows of one place of a grid for one hour: the temperature in Celsius, the rain in mm, the wind in
 * km/h and the direction it comes from in degrees from north. The air grid has the index on the United States scale
 * instead, which [Air.band] names. Whatever the service left out is null, and nothing is invented in its place.
 */
data class GridHour(val temp: Double?, val rain: Double?, val wind: Double?, val from: Double?, val aqi: Int?)

/**
 * One place of a grid, where the service put it, and what is known of it there by the unix time of the hour in
 * seconds. The service moves a place onto its own grid, up to some ten kilometres away and two places onto one, so
 * this is not exactly the place asked for; the places still come in the order they were asked for.
 */
data class GridPoint(val lat: Double, val lon: Double, val hourly: Map<Long, GridHour>) {
    /**
     * What is known at the unix time [time] in seconds: the hour itself, or, for a place that keeps a clock half an
     * hour from the hour asked for, as the sea around India does while the land keeps Asia/Kolkata, the hour within
     * half an hour of it. Null when the answer has nothing so near.
     */
    fun at(time: Long): GridHour? = hourly[time] ?: hourly.entries.minByOrNull { abs(it.key - time) }?.takeIf { abs(it.key - time) <= 1800 }?.value
}

/**
 * One answer for a grid: its places in the order they were asked for, and when it was fetched, in milliseconds. Each
 * place keeps its hours by their own time, since one view can hold places on two clocks; [times] are the hours of
 * the first place.
 */
data class Grid(val points: List<GridPoint>, val times: List<Long>, val fetchedAt: Long)

/** The most places one grid call of the app carries. A real answer of seven days holds about 5 KB a place, and a download holds 2 MB. */
const val MAX_PLACES = 250

/**
 * The places one grid call asks for, for a view at [zoom] (design 4.2): the grid of the view, then the places saved on
 * screen. The grid is 5 by 5 from zoom 12, where a phone shows about 60 km across and the points lie about 12 km apart,
 * as far apart as the weather models tell places; each level zoomed out shows four times the ground, so the grid grows
 * to 10 by 10 at zoom 11 and 15 by 15 below that, where a call is as large as a download holds. [Geo.gridForView] lays
 * the points out, rows north to south and columns west to east, both edges included.
 */
fun gridPoints(view: Bounds, zoom: Int, places: List<LatLon> = emptyList()): List<LatLon> {
    val side = 5 * ((CITY_ZOOM - zoom).coerceIn(0, 2) + 1)
    val grid = Geo.gridForView(view, side, side)
    return grid + places.distinct().take(MAX_PLACES - grid.size)
}

/**
 * The grid in the service's answer to one call for many places: a list of results, each with its place and its
 * hours, or one result alone when one place was asked for. Throws [JSONException] when the text is no such answer or
 * has no place, so the caller shows the last grid or nothing, never a value of its own.
 */
object GridParser {
    fun parse(json: String, fetchedAt: Long): Grid {
        val root = JSONTokener(json).nextValue()
        val results = when (root) { is JSONArray -> List(root.length()) { root.getJSONObject(it) }; is JSONObject -> listOf(root); else -> throw JSONException("The weather service sent no grid") }
        if (results.isEmpty()) throw JSONException("The weather service sent no place")
        val places = results.map { r -> val h = r.getJSONObject("hourly"); val t = h.getJSONArray("time"); GridPoint(r.getDouble("latitude"), r.getDouble("longitude"), (0 until t.length()).associate { k -> t.getLong(k) to hour(h, k) }) }
        val first = results.first().getJSONObject("hourly").getJSONArray("time")
        return Grid(places, List(first.length()) { first.getLong(it) }, fetchedAt)
    }

    private fun hour(h: JSONObject, k: Int): GridHour {
        // getInt, not optInt: a us_aqi entry that is neither null nor a number throws, and the whole answer is discarded rather than read as 0, "Good" on the United States scale (S5 review note 1, as Air.kt does).
        val aqi = h.optJSONArray("us_aqi")?.let { if (k >= it.length() || it.isNull(k)) null else it.getInt(k) }
        return GridHour(h.value("temperature_2m", k), h.value("precipitation", k), h.value("wind_speed_10m", k), h.value("wind_direction_10m", k), aqi)
    }
    /** A number of a list, or null where the service left it out or the list is shorter than the hours. */
    private fun JSONObject.value(name: String, k: Int): Double? = optJSONArray(name)?.let { if (k >= it.length() || it.isNull(k)) null else it.optDouble(k) }?.takeIf { it.isFinite() }
}

/** The zoom from which a view shows a city, and its grid is 5 by 5; two levels out it is 15 by 15, and no larger. */
private const val CITY_ZOOM = 12
