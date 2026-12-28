package com.biplov.skymere

import com.biplov.skymere.BuildConfig
import com.biplov.skymere.data.*
import com.biplov.skymere.map.Bounds
import com.biplov.skymere.map.Geo
import org.json.JSONException
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The radar index, its tile addresses under the zoom-7 cap, the MAP_RADAR tripwire, and the store's copy of the last index (design 2.2, 4.9, watchpoint 3). */
class RadarTest {
    private fun real(name: String) = javaClass.getResource("/api/$name.json")!!.readText()

    /** About 60 km across Mumbai, as the grid tests use it; the wide view spans most of the world's width. */
    private val mumbai = Bounds(19.35, 18.80, 72.57, 73.17)
    private val wide = Bounds(Geo.MAX_LAT, -Geo.MAX_LAT, -20.0, 60.0)

    /** The saved index, captured LIVE=1 once as LiveCheck does: thirteen frames of the past two hours in steps of ten minutes, and no nowcast issued. */
    @Test fun readsTheSavedIndex() {
        val index = Radar.parse(real("radar-maps"), 123L)
        assertEquals("https://tilecache.rainviewer.com", index.host)
        assertEquals(1798442127L, index.generated)
        assertEquals(123L, index.fetchedAt)
        assertEquals("the past two hours, nothing invented", 13, index.past.size)
        assertTrue("no nowcast issued", index.nowcast.isEmpty())
        assertEquals("the frames to play are the past", index.past, index.frames)
        assertEquals("ten minutes apart", 600L, index.frames.zipWithNext().minOf { (a, b) -> b.time - a.time })
        assertEquals("two hours across", 7200L, index.frames.last().time - index.frames.first().time)
        assertEquals("the newest frame is the one that stands still", index.frames.last(), index.latest)
        assertTrue(index.frames.all { it.time > 0 && it.path.startsWith("/v2/radar/") })
    }

    /** The tile addresses in the form the service documents (design 4.9), with no key anywhere: size 512, Universal Blue, and the coverage tile beside them. */
    @Test fun tileAddressesFollowTheDocumentationAndCarryNoKey() {
        val index = Radar.parse(real("radar-maps"))
        val frame = index.frames[3]
        val tile = Radar.tileUrl(index, frame, 7, 40, 50)!!
        assertEquals("https://tilecache.rainviewer.com${frame.path}/512/7/40/50/2/1_1.png", tile)
        val coverage = Radar.coverageUrl(index, 7, 40, 50)!!
        assertEquals("https://tilecache.rainviewer.com/v2/coverage/0/512/7/40/50/0/0_0.png", coverage)
        assertFalse(tile.contains("key", ignoreCase = true)); assertFalse(coverage.contains("key", ignoreCase = true))
        assertEquals("a column wraps around the map, as the base tiles' do", Radar.tileUrl(index, frame, 7, Geo.tilesPerSide(7) + 3, 1), Radar.tileUrl(index, frame, 7, 3, 1))
        assertNull("a row off the map", Radar.tileUrl(index, frame, 7, 3, Geo.tilesPerSide(7)))
        assertNull("a negative zoom", Radar.tileUrl(index, frame, -1, 0, 0))
    }

    /** The zoom-7 cap: past it no radar address is built at all, and the map shows the coverage caption instead. */
    @Test fun noAddressIsBuiltPastTheZoomLimit() {
        val index = Radar.parse(real("radar-maps")); val frame = index.frames.first()
        assertNull("a radar tile past the server's limit", Radar.tileUrl(index, frame, 8, 0, 0))
        assertNull("a coverage tile past the server's limit", Radar.coverageUrl(index, 8, 0, 0))
        assertNull(Radar.tilesFor(mumbai, 8)); assertNull(Radar.coverageFor(mumbai, 8))
        assertEquals("Radar unavailable past this zoom", Radar.caption(8, true))
        assertEquals(Radar.PAST_ZOOM, Radar.caption(9, null))
        assertNull("the limit itself draws", Radar.caption(7, true))
        assertEquals("where the coverage mask says no radar", "Radar coverage", Radar.caption(7, false))
        assertNull("coverage not yet known draws no caption", Radar.caption(7, null))
    }

    /** The tripwire: with the flag off no radar address is built and no request is made, which is what lets a public or paid build shed RainViewer (design 2.2, watchpoint 3, decision 9.4). */
    @Test fun withTheFlagOffNoRadarAddressIsBuiltAndNoRequestIsMade() {
        val index = Radar.parse(real("radar-maps")); val frame = index.frames.first()
        assertNull(Radar.tileUrl(index, frame, 5, 3, 3, on = false))
        assertNull(Radar.coverageUrl(index, 5, 3, 3, on = false))
        assertNull(Radar.tilesFor(mumbai, 5, on = false))
        assertNull(Radar.coverageFor(mumbai, 5, on = false))
        val asked = ArrayList<String>()
        assertNull("no request at all", Radar.fetch({ asked += it; "" }, on = false))
        assertTrue(asked.isEmpty())
        assertTrue("this personal build carries the radar by default", Radar.enabled)
        assertTrue(BuildConfig.MAP_RADAR)
    }

    /** A text that is no index is an error, and frames the answer leaves unusable are left out, never invented. */
    @Test fun badAnswersAreErrorsAndUnusableFramesAreLeftOut() {
        for (bad in listOf("", "not json", "{}", """{"host":"https://tile.rainviewer.com"}""", """{"radar":{"past":[]}}""", """{"host":"http://tile.rainviewer.com","radar":{}}""")) {
            try { Radar.parse(bad); fail("no index: $bad") } catch (e: JSONException) { /* as any answer that is not one */ }
        }
        val partial = Radar.parse("""{"host":"https://tile.rainviewer.com","generated":5,"radar":{"past":[{"time":100,"path":"/v2/radar/a"},{"time":200},{"path":"/v2/radar/b"},{"time":0,"path":"/v2/radar/c"},{"time":300,"path":"no-slash"}],"nowcast":[{"time":400,"path":"/v2/nowcast/d"}]}}""")
        assertEquals("only the whole frame survives", listOf(RadarFrame(100, "/v2/radar/a")), partial.past)
        assertEquals(listOf(RadarFrame(400, "/v2/nowcast/d")), partial.nowcast)
        assertEquals("the nowcast is the newest", RadarFrame(400, "/v2/nowcast/d"), partial.latest)
        val empty = Radar.parse("""{"host":"https://tile.rainviewer.com","radar":{"past":[],"nowcast":[]}}""")
        assertTrue(empty.frames.isEmpty()); assertNull("no frame, nothing stands still", empty.latest)
    }

    /** A view asks for at most four radar tiles and the one coverage tile, keeping the north-west corner as the base tiles do (design 4.9). */
    @Test fun aViewAsksForAtMostFourRadarTilesAndOneCoverageTile() {
        val tiles = Radar.tilesFor(wide, 5)!!
        assertEquals("the cap holds", 4, tiles.size)
        assertEquals(Geo.tilesCovering(wide, 5).take(4), tiles)
        assertTrue("every tile is on the map", tiles.all { it.x in 0 until Geo.tilesPerSide(5) && it.y in 0 until Geo.tilesPerSide(5) })
        assertEquals("the coverage tile is the one at the middle of the view", Geo.tileOf((wide.north + wide.south) / 2.0, wide.west + wide.lonSpan / 2.0, 5), Radar.coverageFor(wide, 5))
        val city = Radar.tilesFor(mumbai, 7)!!
        assertTrue("a city view is a tile or two at the radar's limit", city.isNotEmpty() && city.size <= Radar.MAX_TILES)
    }

    /** The store keeps the last index in its own form — the time of the fetch on the first line — reads it back whole, counts a damaged file as missing, and leaves it alone when places come and go, since no place owns it. */
    @Test fun theStoreKeepsTheLastIndexAndTidyLeavesItAlone() {
        val dir = Files.createTempDirectory("radar").toFile(); val s = Store(dir)
        val text = real("radar-maps")
        assertNull(s.radar())
        s.saveRadar(text, 1_700_000_000_000)
        assertEquals("the time of the fetch, then the service's own words", "1700000000000\n", File(dir, "radar.json").readText().substring(0, 14))
        assertEquals(Radar.parse(text, 1_700_000_000_000), Store(dir).radar())
        File(dir, "radar.json").writeText("1700000000000\n{")
        assertNull("a cut-off file counts as missing", Store(dir).radar())
        s.saveRadar(text, 1)
        s.tidy(setOf(7L)); assertTrue("tidy leaves it alone", File(dir, "radar.json").exists())
        s.forget(7); assertTrue("forget leaves it alone", File(dir, "radar.json").exists())
        dir.deleteRecursively()
    }

    /** With the flag on the index is asked for at its one address, and a service that cannot be reached throws as the rest of the app throws, so the layer draws nothing and says so (design 4.7). */
    @Test fun aFetchFailureIsTheAppSOwnFailure() {
        try { Radar.fetch({ throw ServiceException(Trouble.UNREACHABLE) }); fail("unreachable") } catch (e: ServiceException) { assertEquals(Trouble.UNREACHABLE, e.trouble) }
        val asked = ArrayList<String>()
        assertEquals("answer", Radar.fetch({ asked += it; "answer" }))
        assertEquals(listOf(Radar.INDEX_URL), asked)
        assertFalse("no key, the service needs none", Radar.INDEX_URL.contains("key", ignoreCase = true))
        assertEquals("the index is fresh for ten minutes", 600_000L, Radar.FRESH)
    }

    /** The radar's own time, since it does not follow the map's chosen hour (design 4.9). */
    @Test fun theRadarShowsItsOwnTime() {
        val frame = RadarFrame(1000L, "/v2/radar/a")
        assertEquals("Radar, just now", Radar.ageText(frame, 1000L * 1000))
        assertEquals("Radar, 10 minutes ago", Radar.ageText(frame, 1000L * 1000 + 10 * 60_000))
        assertEquals("Radar, 2 h ago", Radar.ageText(frame, 1000L * 1000 + 2 * 3_600_000))
        assertEquals("Radar, 2 days ago", Radar.ageText(frame, 1000L * 1000 + 2 * 86_400_000))
    }
}