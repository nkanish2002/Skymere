package com.biplov.skymere

import com.biplov.skymere.data.*
import com.biplov.skymere.map.Bounds
import com.biplov.skymere.map.Geo
import com.biplov.skymere.map.LatLon
import org.json.JSONException
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The grid of a view: one call for many places, the answer as values by hour and place, and the grids the store keeps (design 4.2, 4.3). */
class GridTest {
    private fun real(name: String) = javaClass.getResource("/api/$name.json")!!.readText()
    private fun param(url: String, name: String) = url.replace('?', '&').substringAfter("&$name=").substringBefore('&')
    private fun place(url: String, name: String) = param(url, name).split(',')
    /** About 60 km across Mumbai at zoom 12, as LiveCheck asks for it when it saves the answers under build/. */
    private val mumbai = Bounds(19.35, 18.80, 72.57, 73.17)

    /** The real answer of seven days for 25 places: every hour of every place has its weather, keyed by the hour's own time. */
    @Test fun readsTheSavedAnswerOfMumbai() {
        val g = GridParser.parse(real("grid-mumbai"), 123L)
        assertEquals(123L, g.fetchedAt)
        assertEquals("5 by 5 places", 25, g.points.size); assertEquals("seven days of hours", 168, g.times.size)
        assertEquals(3600L * 167, g.times.last() - g.times.first())
        val first = g.points.first()
        assertEquals("the service's own grid, a little off the corner asked for", 19.36731, first.lat, 1e-9); assertEquals(72.606544, first.lon, 1e-9)
        // Each place lies within about fifteen kilometres of where it was asked for, which pins the order, rows north to south and columns west to east: the service moves places onto its own grid, one of the third row onto the city itself, and two onto one place.
        assertTrue(g.points.zip(Geo.gridForView(mumbai, 5, 5)).all { (p, q) -> Math.abs(p.lat - q.lat) < .15 && Math.abs(p.lon - q.lon) < .15 })
        val h = first.at(g.times[0])!!
        assertEquals("the first hour, as saved", 23.8, h.temp!!, 0.0); assertEquals(0.0, h.rain!!, 0.0); assertEquals(27.1, h.wind!!, 0.0); assertEquals(11.0, h.from!!, 0.0); assertNull("no air in the weather answer", h.aqi)
        assertEquals("the hours of the first place are the grid's", g.times, first.hourly.keys.sorted())
        for (p in g.points) { assertEquals(168, p.hourly.size); assertTrue(p.hourly.values.all { it.temp != null && it.rain != null && it.wind != null && it.from != null }) }
    }

    /** Two places of the saved view lie on the sea, which keeps a clock half an hour from the land's: their hours are their own, and a lookup at the land's hour finds the hour within half an hour of it. */
    @Test fun aPlaceOnAnotherClockIsReadAtTheHourAskedFor() {
        val g = GridParser.parse(real("grid-mumbai"), 0)
        val land = g.points.first()
        val sea = g.points.first { p -> p.hourly.containsKey(g.times[0] + 1800) && !p.hourly.containsKey(g.times[0]) }
        assertEquals("two clocks in one view", 23, g.points.count { it.hourly.containsKey(g.times[0]) })
        assertNull("the land's hour is no hour of the sea", sea.hourly[g.times[0]])
        assertNotNull(sea.at(g.times[0])); assertNotNull(land.at(g.times[0]))
        assertNull("two hours before the answer", sea.at(g.times[0] - 7200)); assertNull("an hour after the answer", land.at(g.times.last() + 3600))
        assertEquals("a quarter of an hour off is the same hour", land.hourly[g.times[0]], land.at(g.times[0] + 900))
    }

    /** The air answer reaches fewer days ahead: every place has its index for 115 hours and null after, which stays null and is never read as a number. */
    @Test fun aMissingValueStaysNull() {
        val g = GridParser.parse(real("grid-air-mumbai"), 0)
        assertEquals(25, g.points.size); assertEquals(168, g.times.size)
        for (p in g.points) {
            assertEquals(115, p.hourly.count { it.value.aqi != null })
            assertTrue(p.hourly.values.all { it.temp == null && it.rain == null && it.wind == null && it.from == null })
            assertTrue(p.hourly.values.drop(115).all { it.aqi == null })
        }
        val values = g.points.flatMap { p -> p.hourly.values.mapNotNull { it.aqi } }
        assertEquals(97, values.min()); assertEquals(218, values.max())
        assertEquals(setOf("Moderate", "Unhealthy for sensitive groups", "Unhealthy", "Very unhealthy"), values.map { Air.band(it) }.toSet())
        assertEquals("Moderate", Air.band(values.min())); assertEquals("Very unhealthy", Air.band(values.max())); assertEquals("Good", Air.band(0)); assertEquals("Hazardous", Air.band(301))
        assertEquals(107, g.points.first().at(g.times[0])!!.aqi)
    }

    /** An answer with a value left out, a list shorter than the hours, a single result in place of a list, and texts that are no answer at all. */
    @Test fun whateverTheServiceLeftOutIsNullAndABadAnswerIsAnError() {
        val g = GridParser.parse("""[{"latitude":1.5,"longitude":2.5,"hourly":{"time":[100,200,300],"temperature_2m":[null,5.5],"precipitation":[0.0,0.0,0.0],"wind_speed_10m":[1,2,3],"wind_direction_10m":[0,0,0]}}]""", 0)
        val p = g.points.single(); assertEquals(1.5, p.lat, 0.0); assertEquals(2.5, p.lon, 0.0); assertEquals(listOf(100L, 200L, 300L), g.times)
        assertNull("a value the service left out", p.at(100L)!!.temp); assertEquals(0.0, p.at(100L)!!.rain!!, 0.0); assertEquals(1.0, p.at(100L)!!.wind!!, 0.0); assertEquals(0.0, p.at(100L)!!.from!!, 0.0)
        assertEquals(5.5, p.at(200L)!!.temp!!, 0.0); assertNull("a list shorter than the hours", p.at(300L)!!.temp); assertEquals(0.0, p.at(300L)!!.rain!!, 0.0); assertNull("half an hour past the last hour", p.at(300L + 1801)); assertEquals(p.at(300L), p.at(400L))
        val one = GridParser.parse("""{"latitude":-33.9,"longitude":18.4,"hourly":{"time":[100],"us_aqi":[50]}}""", 9)
        assertEquals(1, one.points.size); assertEquals(50, one.points[0].at(100L)!!.aqi); assertEquals("Good", Air.band(one.points[0].at(100L)!!.aqi!!)); assertNull(one.points[0].at(100L)!!.temp)
        for (bad in listOf("", "[]", "not json", """{"latitude":0,"longitude":0}""", """[{"latitude":0,"longitude":0,"hourly":{}}]""", """{"hourly":{"time":[]}}""", "17")) try { GridParser.parse(bad, 0); fail("no answer: $bad") } catch (e: JSONException) { /* as a forecast that is not one */ }
        // A us_aqi entry that is neither null nor a number discards the whole answer, never reads as 0, "Good" on the United States scale (S5 review note 1).
        try { GridParser.parse("""{"latitude":0,"longitude":0,"hourly":{"time":[100],"us_aqi":["abc"]}}""", 0); fail("a bad index") } catch (e: JSONException) { /* the answer is discarded, as Air.kt discards it */ }
    }

    /** One call carries the whole view: two comma-joined lists, a number for each place of the grid, in the documentation's form and with no key; the places saved on screen follow the grid's in the same lists. */
    @Test fun oneCallCarriesTheWholeViewAndTheSavedPlacesInCommaJoinedLists() {
        val urls = ArrayList<String>(); val s = Service { urls += it; "" }
        s.grid(mumbai, 12); val url = urls.single()
        assertTrue(url, url.startsWith("https://api.open-meteo.com/v1/forecast?latitude="))
        val lats = place(url, "latitude"); val lons = place(url, "longitude")
        assertEquals(25, lats.size); assertEquals(lats.size, lons.size)
        val asked = Geo.gridForView(mumbai, 5, 5)
        assertEquals(asked.map { String.format(java.util.Locale.ROOT, "%.4f", it.lat) }, lats); assertEquals(asked.map { String.format(java.util.Locale.ROOT, "%.4f", it.lon) }, lons)
        assertEquals("temperature_2m,precipitation,wind_speed_10m,wind_direction_10m", param(url, "hourly")); assertEquals("unixtime", param(url, "timeformat")); assertEquals("7", param(url, "forecast_days")); assertEquals("auto", param(url, "timezone"))
        assertFalse("no key, the service needs none", url.contains("key", ignoreCase = true)); assertFalse(url.contains(' '))
        // The address of the one call.
        fun ask(ask: () -> String): String { urls.clear(); ask(); return urls.single() }
        for ((zoom, side) in listOf(12 to 5, 13 to 5, 11 to 10, 10 to 15, 0 to 15)) { assertEquals("zoom $zoom", side * side, place(ask { s.grid(mumbai, zoom) }, "latitude").size) }
        val world = Bounds(Geo.MAX_LAT, -Geo.MAX_LAT, -180.0, 180.0)
        assertEquals("a whole world is no larger than a download holds", MAX_PLACES, place(ask { s.grid(world, 0, List(1000) { k -> LatLon(0.0, k * 0.1) }) }, "latitude").size)
        val saved = ask { s.grid(mumbai, 12, listOf(LatLon(19.076, 72.8777), LatLon(19.076, 72.8777))) }
        assertEquals(26, place(saved, "latitude").size); assertEquals(lats, place(saved, "latitude").dropLast(1)); assertEquals("19.0760", place(saved, "latitude").last()); assertEquals("72.8777", place(saved, "longitude").last())
        val air = ask { s.gridAir(mumbai, 12) }
        assertTrue(air, air.startsWith("https://air-quality-api.open-meteo.com/v1/air-quality?latitude=")); assertEquals("us_aqi", param(air, "hourly")); assertEquals(lats, place(air, "latitude")); assertEquals(lons, place(air, "longitude")); assertEquals("unixtime", param(air, "timeformat"))
        try { Service { throw ServiceException(Trouble.BUSY) }.grid(mumbai, 12); fail("busy") } catch (e: ServiceException) { assertEquals(Trouble.BUSY, e.trouble) }
    }

    /** The store keeps a grid of the weather and one of the air for each place in the store's form, reads them back whole, counts a damaged file as missing, and clears them away with the place. */
    @Test fun theStoreKeepsTheGridsOfAPlaceAndForgetsThemWithIt() {
        val dir = Files.createTempDirectory("grid").toFile(); val s = Store(dir)
        val text = real("grid-mumbai"); val air = real("grid-air-mumbai")
        assertNull(s.grid(7)); assertNull(s.gridAir(7))
        s.saveGrid(7, text, 1_700_000_000_000); s.saveGridAir(7, air, 1_700_000_000_001)
        assertEquals("the time of the fetch, then the service's own words", "1700000000000\n", File(dir, "grid-7.json").readText().substring(0, 14)); assertTrue(File(dir, "grid-air-7.json").readText().startsWith("1700000000001\n["))
        val again = Store(dir)
        assertEquals(GridParser.parse(text, 1_700_000_000_000), again.grid(7)); assertEquals(GridParser.parse(air, 1_700_000_000_001), again.gridAir(7)); assertNull(again.grid(8))
        File(dir, "grid-7.json").writeText("1700000000000\n[{"); assertNull("a cut-off file", Store(dir).grid(7)); File(dir, "grid-7.json").writeText("not a time\n$text"); assertNull("no time on the first line", Store(dir).grid(7))
        s.saveGrid(9, text, 1); s.saveGridAir(9, air, 1); s.saveGrid(7, text, 1_700_000_000_000)
        s.tidy(setOf(7L)); assertTrue(File(dir, "grid-7.json").exists()); assertTrue(File(dir, "grid-air-7.json").exists()); assertFalse("gone with the place", File(dir, "grid-9.json").exists()); assertFalse(File(dir, "grid-air-9.json").exists())
        s.forget(7); assertFalse(File(dir, "grid-7.json").exists()); assertFalse(File(dir, "grid-air-7.json").exists()); assertNull(Store(dir).grid(7))
        dir.deleteRecursively()
    }
}
