package com.biplov.skymere

import com.biplov.skymere.map.TileCache
import com.biplov.skymere.map.TileSource
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

class MapTileTest {
    /** A tile server for the tests: it keeps every request it was asked and answers as a tile server does. */
    private class Tiles(private val control: String? = "Cache-Control: public, max-age=3600", private val expires: String? = null) {
        val asked = ArrayList<String>()
        var bodies = 0
        var down = false
        var etag = "\"v1\""
        fun get(request: String): String {
            asked += request
            if (down) throw IOException("No route to host")
            val headers = "ETag: $etag\nLast-Modified: Tue, 22 Dec 2026 00:00:00 GMT" + listOfNotNull(control, expires).joinToString("") { "\n$it" }
            if (request.lineSequence().any { it == "If-None-Match: $etag" }) return "304\n$headers\n\n"
            bodies++
            return "200\n$headers\n\n" + tile(request)
        }
        /** The tile is its own address and tag, with two bytes past 127, so tiles tell apart and the bytes survive storage. */
        fun tile(request: String) = String((request.substringBefore('\n') + etag).toByteArray(Charsets.ISO_8859_1) + byteArrayOf(-1, -128), Charsets.ISO_8859_1)
    }

    /** JUnit makes a new instance for every test, so each test has its own directory and its own clock. */
    private val dir = Files.createTempDirectory("tiles").toFile()
    private var clock = START
    /** A cache of its own over a directory of its own, unless the test passes the directory that an earlier cache filled. */
    private fun cache(t: Tiles, dir: File = Files.createTempDirectory("tiles").toFile(), memory: Int = TileCache.MEMORY, limit: Long = TileCache.LIMIT) = TileCache(dir, t::get, { clock }, memory, limit)
    private fun hours(n: Long) { clock += n * 3_600_000L }
    private fun tile(c: TileCache, zoom: Int, x: Int, y: Int): ByteArray { val b = c.tile(zoom, x, y); assertNotNull("no tile for $zoom, $x, $y", b); return b!! }

    private companion object { val START = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli() }

    /** A tile is asked for once while the server says it is fresh: by `max-age`, by `Expires`, and for 7 days when it says nothing. */
    @Test fun aTileIsAskedForOnceWhileFresh() {
        val age = Tiles(); val a = cache(age); a.tile(2, 1, 1); hours(1); clock--; a.tile(2, 1, 1); assertEquals("fresh for an hour", 1, age.asked.size); clock++; a.tile(2, 1, 1); assertEquals("asked again after an hour", 2, age.asked.size)
        clock = START; val date = Tiles(control = null, expires = "Expires: Thu, 01 Jan 2026 01:00:00 GMT"); val d = cache(date); d.tile(2, 1, 1); hours(1); clock--; d.tile(2, 1, 1); assertEquals("fresh until the date it gave", 1, date.asked.size); clock++; d.tile(2, 1, 1); assertEquals(2, date.asked.size)
        clock = START; val silent = Tiles(control = null); val s = cache(silent); s.tile(2, 1, 1); hours(7 * 24); clock--; s.tile(2, 1, 1); assertEquals("fresh for 7 days when the server says nothing", 1, silent.asked.size); clock++; s.tile(2, 1, 1); assertEquals(2, silent.asked.size)
    }

    /** A `max-age` too long for a number of the clock counts as nothing said, so the tile stays fresh for 7 days and nothing crashes. */
    @Test fun aMaxAgeTooLongToBeANumberCountsAsNothingSaid() {
        val t = Tiles(control = "Cache-Control: max-age=99999999999999999999999"); val c = cache(t); tile(c, 2, 1, 1); hours(7 * 24); clock--; tile(c, 2, 1, 1); assertEquals("fresh for 7 days", 1, t.asked.size); clock++; tile(c, 2, 1, 1); assertEquals(2, t.asked.size)
    }

    /** A `max-age` that is a number but too long for the clock is cut down to a time far ahead, and the tile is still kept and shown. */
    @Test fun aMaxAgeTooLongForTheClockIsCutToAFarTime() {
        val t = Tiles(control = "Cache-Control: max-age=999999999999999999"); val c = cache(t); val first = tile(c, 2, 1, 1); hours(100 * 366 * 24)
        assertArrayEquals(first, tile(c, 2, 1, 1)); assertEquals("still fresh a century later", 1, t.asked.size)
    }

    /** The names of the directives are not case-sensitive: `Max-Age` is read as `max-age`. */
    @Test fun aMaxAgeInUpperCaseIsRead() {
        val t = Tiles(control = "Cache-Control: Max-Age=3600"); val c = cache(t); tile(c, 2, 1, 1); hours(1); clock--; tile(c, 2, 1, 1); assertEquals("fresh for an hour", 1, t.asked.size); clock++; tile(c, 2, 1, 1); assertEquals(2, t.asked.size)
    }

    /** `no-cache` has the tile asked about with its tag each time it is shown; the tile is kept on 304. */
    @Test fun noCacheHasTheTileCheckedEachTimeItIsShown() {
        val t = Tiles(control = "Cache-Control: no-cache"); val c = cache(t)
        val first = tile(c, 2, 1, 1); clock++
        assertArrayEquals(first, tile(c, 2, 1, 1)); assertEquals(2, t.asked.size); assertTrue(t.asked[1].lines().contains("If-None-Match: \"v1\"")); assertEquals("the body came once", 1, t.bodies)
    }

    /** After the fresh time the tile is asked about with the tag and the time of the earlier answer; 304 keeps it and makes it fresh again. */
    @Test fun anExpiredTileIsAskedAboutWithItsTagAndKeptOnNotModified() {
        val t = Tiles(); val c = cache(t)
        val first = tile(c, 2, 1, 1); hours(2)
        val second = tile(c, 2, 1, 1)
        assertEquals(2, t.asked.size); assertEquals("the body came once", 1, t.bodies); assertArrayEquals(first, second)
        val again = t.asked[1].lines()
        assertTrue(again.contains("If-None-Match: \"v1\"")); assertTrue(again.contains("If-Modified-Since: Tue, 22 Dec 2026 00:00:00 GMT"))
        hours(1); clock--; tile(c, 2, 1, 1); assertEquals("fresh again for the time the 304 gave", 2, t.asked.size); clock++; tile(c, 2, 1, 1); assertEquals(3, t.asked.size)
    }

    /** When the server says the tile changed, the new tile replaces the old one. */
    @Test fun aChangedTileReplacesTheOldOne() {
        val t = Tiles(); val c = cache(t)
        val old = tile(c, 2, 1, 1); hours(2); t.etag = "\"v2\""
        val new = tile(c, 2, 1, 1)
        assertEquals(2, t.bodies); assertFalse(old.contentEquals(new)); assertArrayEquals(t.tile("https://tile.openstreetmap.org/2/1/1.png").toByteArray(Charsets.ISO_8859_1), new)
        hours(1); clock--; tile(c, 2, 1, 1); assertEquals(2, t.asked.size)
    }

    /** Once the tile files pass the size limit, the oldest file goes first and the others stay. */
    @Test fun theOldestTileIsDroppedAtTheSizeLimit() {
        val t = Tiles(); val a = File(dir, "2-0-0.png"); val b = File(dir, "2-0-1.png"); val c = File(dir, "2-1-0.png")
        cache(t, dir).let { it.tile(2, 0, 0); it.tile(2, 0, 1) }
        assertTrue(a.setLastModified(clock)); assertTrue(b.setLastModified(clock + 1000))
        val small = TileCache(dir, t::get, { clock }, TileCache.MEMORY, a.length() + b.length())
        val bytes = tile(small, 2, 1, 0)
        assertFalse("the oldest tile is dropped", a.exists()); assertTrue(b.exists()); assertTrue(c.exists()); assertArrayEquals(bytes, small.tile(2, 1, 0))
    }

    /** The app's name is on every request, in the form the tile policy asks for, and no forbidden header is. */
    @Test fun theAppNameIsOnEveryRequest() {
        assertEquals("Skymere/${BuildConfig.VERSION_NAME} (+https://github.com/nkanish2002/Skymere)", TileSource.AGENT)
        val t = Tiles(); val c = cache(t); c.tile(2, 1, 1); hours(2); c.tile(2, 1, 1); c.tile(2, 1, 2)
        assertEquals(3, t.asked.size)
        for (r in t.asked) { assertTrue(r.lines().contains("User-Agent: ${TileSource.AGENT}")); assertFalse(r.contains("Cache-Control")); assertFalse(r.contains("Pragma")) }
    }

    /** Zoom 16 is the last zoom the map asks for; 17 and a row off the map are refused. */
    @Test fun zoomStopsAt16() {
        assertEquals("https://tile.openstreetmap.org/16/0/0.png", TileSource.url(16, 0, 0))
        assertThrows(IllegalArgumentException::class.java) { TileSource.url(17, 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { TileSource.url(-1, 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { cache(Tiles()).tile(17, 0, 0) }
        assertEquals(0, dir.listFiles()?.size ?: 0)
    }

    /** The address of a tile from its zoom, column and row, with the columns wrapping around the map. */
    @Test fun tileAddressesAreRight() {
        assertEquals("https://tile.openstreetmap.org/0/0/0.png", TileSource.url(0, 0, 0))
        assertEquals("https://tile.openstreetmap.org/1/0/1.png", TileSource.url(1, 0, 1))
        assertEquals("https://tile.openstreetmap.org/1/1/0.png", TileSource.url(1, 1, 0))
        assertEquals("the column after the last is the first", "https://tile.openstreetmap.org/1/0/0.png", TileSource.url(1, 2, 0))
        assertEquals("https://tile.openstreetmap.org/1/1/0.png", TileSource.url(1, -1, 0))
        assertEquals("the last column stays", "https://tile.openstreetmap.org/2/3/1.png", TileSource.url(2, 3, 1))
        assertEquals("https://tile.openstreetmap.org/2/0/1.png", TileSource.url(2, 4, 1))
        assertEquals("https://tile.openstreetmap.org/16/65535/65535.png", TileSource.url(16, 65535, 65535))
        assertThrows(IllegalArgumentException::class.java) { TileSource.url(1, 0, 2) }
    }

    /** A tile kept in a file is shown by a new cache without asking the server, and asked about with its tag once it is old. */
    @Test fun aTileFileOutlivesTheCacheThatWroteIt() {
        val t = Tiles(); cache(t, dir).tile(2, 1, 1); val bytes = t.tile("https://tile.openstreetmap.org/2/1/1.png").toByteArray(Charsets.ISO_8859_1)
        val again = cache(t, dir)
        assertArrayEquals(bytes, tile(again, 2, 1, 1)); assertEquals("fresh from the file", 1, t.asked.size)
        hours(2); assertArrayEquals(bytes, tile(again, 2, 1, 1)); assertEquals("asked about with the tag kept in the file", 2, t.asked.size); assertTrue(t.asked[1].lines().contains("If-None-Match: \"v1\""))
    }

    /** Memory keeps the 40 tiles seen last; with the files gone, a tile beyond them is asked for again. */
    @Test fun memoryKeepsTheLastFortyTiles() {
        val t = Tiles(); val c = cache(t, dir); for (k in 0..40) c.tile(6, k, 0)
        assertEquals(41, t.asked.size); dir.deleteRecursively()
        c.tile(6, 40, 0); assertEquals("the last one is still in memory", 41, t.asked.size)
        c.tile(6, 0, 0); assertEquals("the first one has left memory", 42, t.asked.size)
    }

    /** When the server cannot be reached, the tile on hand is shown even past its time; a tile never had is missing. */
    @Test fun anOldTileIsShownWhenTheServerIsDown() {
        val t = Tiles(); val c = cache(t); val first = tile(c, 2, 1, 1); hours(2); t.down = true
        assertArrayEquals(first, c.tile(2, 1, 1)); assertEquals(2, t.asked.size)
        assertNull("nothing to show", c.tile(2, 1, 2)); assertEquals(3, t.asked.size)
    }

    /** The real fetch against a tile server on this machine, which every other tile test forgoes by handing the
     *  cache a fetcher of its own: [TileSource.fetch] writes the status code on the first line of its text, the
     *  headers it keeps after, an empty line, then the tile's bytes as they came, and the cache reads such an answer
     *  as a tile. The owner's run of the 1.3.0 build on an emulator found the first line never written: the text
     *  was opened with `StringBuilder(responseCode)`, which sets a capacity instead of writing the number, so every
     *  real answer began with an empty line, was refused as not an answer of the tile server, and no map tile
     *  loaded, while the app said only "Map tiles did not load". */
    @Test fun theRealFetchWritesAnAnswerTheCacheReads() {
        val png = ByteArray(300) { (it + 32).toByte() }; val agents = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/", HttpHandler { e ->
            agents += e.requestHeaders.getFirst("User-Agent")
            val h = e.responseHeaders; h.set("ETag", "\"abc\""); h.set("Last-Modified", "Mon, 28 Dec 2026 00:00:00 GMT"); h.set("Cache-Control", "public, max-age=3600")
            e.sendResponseHeaders(200, png.size.toLong()); e.responseBody.use { it.write(png) }
        })
        server.start()
        try {
            val online = TileSource.PATTERN.substringBefore("{z}"); val local = "http://127.0.0.1:${server.address.port}/" // the same request, asked of this machine
            val answer = TileSource.fetch(TileSource.request(2, 1, 1).replace(online, local))
            assertEquals("200", answer.substringBefore('\n'))
            val head = answer.substringBefore("\n\n").lines(); assertTrue(head.contains("ETag: \"abc\"")); assertTrue(head.contains("Cache-Control: public, max-age=3600"))
            assertArrayEquals(png, answer.substringAfter("\n\n").toByteArray(Charsets.ISO_8859_1))
            assertEquals(listOf(TileSource.AGENT), agents)
            val c = TileCache(Files.createTempDirectory("tiles").toFile(), { r -> TileSource.fetch(r.replace(online, local)) })
            assertArrayEquals(png, tile(c, 2, 1, 1)); assertEquals("one more ask, for the cache", 2, agents.size)
            assertArrayEquals(png, tile(c, 2, 1, 1)); assertEquals("fresh for an hour, so asked once", 2, agents.size)
        } finally { server.stop(0) }
    }
}
