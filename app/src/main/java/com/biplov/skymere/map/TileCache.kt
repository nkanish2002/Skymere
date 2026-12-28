package com.biplov.skymere.map

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.DateTimeException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Tiles kept in memory and as files under the app's cache directory, so that a tile on screen is asked for once
 * while the server says it is fresh. Past that time it is asked for again with the validators of the earlier
 * answer, and an answer of 304 keeps the tile. When the server says nothing about how long a tile stays fresh, it
 * is kept for 7 days, the least the tile policy allows. Only tiles that were on screen are kept, since the policy
 * forbids fetching ahead. The calls block, as the fetch does, so the map's loader calls from its own thread, and
 * the trimming of the files runs on the thread that stored the tile which crossed the limit.
 *
 * [dir] must be a directory of the tiles' own under the app's cache directory, such as `File(cacheDir, "tiles")`,
 * because the trimming deletes the oldest files it finds there, whatever they are.
 */
class TileCache(private val dir: File, private val fetch: (String) -> String = TileSource::fetch, private val now: () -> Long = System::currentTimeMillis, private val memory: Int = MEMORY, private val limit: Long = LIMIT) {
    /** A tile with what is known about how long it stays fresh and how to ask whether it changed. */
    private class Kept(val bytes: ByteArray, val etag: String?, val modified: String?, val fetched: Long, val until: Long) {
        val life: Long get() = until - fetched
        fun fresh(t: Long) = t < until
    }

    /** The tiles lately on screen, the least recently used first to go. The drawing decodes them elsewhere. */
    private val recent = object : LinkedHashMap<String, Kept>(16, 0.75f, true) { override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Kept>) = size > memory }
    private val lock = Any()

    /**
     * Told of the status code of every answer the server gives — never for a tile served from memory or file, and
     * never when the server could not be reached at all. The loader sets this to stop asking after a refusal
     * (design 4.7) and to lift the stop once a fetch succeeds; one loader per cache.
     */
    var onAnswer: ((Int) -> Unit)? = null

    /**
     * The bytes of column [x], row [y] at [zoom]: from memory or a file while fresh, else from the tile server.
     * Null when there is no tile to show. When the server cannot be reached or answers wrongly, the tile on hand
     * is shown even past its time, since an old map is better than none.
     */
    fun tile(zoom: Int, x: Int, y: Int): ByteArray? {
        val name = name(zoom, x, y)
        val file = File(dir, name)
        val t = now()
        val held = synchronized(lock) {
            recent[name]?.takeIf { it.fresh(t) }?.let { return it.bytes }
            recent[name] ?: if (file.isFile) read(file)?.also { recent[name] = it } else null
        }
        if (held != null && held.fresh(t)) return held.bytes
        val answer = try { Answer(fetch(TileSource.request(zoom, x, y, held?.etag, held?.modified))) } catch (e: IOException) { null }
        answer?.let { onAnswer?.invoke(it.code) }
        val done = now()
        val kept = when {
            answer == null -> held
            answer.code == 304 && held != null -> Kept(held.bytes, answer.etag ?: held.etag, answer.modified ?: held.modified, done, done + (answer.life(done) ?: held.life.takeIf { it > 0 } ?: WEEK))
            answer.code == 200 && answer.body.isNotEmpty() -> Kept(answer.body, answer.etag, answer.modified, done, done + (answer.life(done) ?: WEEK))
            else -> held
        } ?: return null
        if (answer != null && answer.keeps && kept !== held) synchronized(lock) { recent[name] = kept; write(file, kept); trim() }
        return kept.bytes
    }

    /**
     * The bytes on hand for a tile, fresh or stale, from memory or file alone — never asks the server. The loader
     * serves these while the server has refused, so a tile on hand still draws with no request behind it.
     */
    fun held(zoom: Int, x: Int, y: Int): ByteArray? {
        val name = name(zoom, x, y)
        val file = File(dir, name)
        return synchronized(lock) { recent[name]?.bytes } ?: if (file.isFile) read(file)?.bytes else null
    }

    /** A tile's file name from its address, so tiles of a source that was switched away are never served. */
    private fun name(zoom: Int, x: Int, y: Int) = TileSource.url(zoom, x, y).replace(TileSource.PATTERN.substringBefore("{z}"), "").replace('/', '-')

    /** The time of the fetch, the time the tile stops being fresh, the validators, then the tile as it came. Never leaves half a file behind. */
    private fun write(to: File, k: Kept) {
        val part = File(dir, to.name + ".part")
        try {
            dir.mkdirs()
            part.writeBytes("${k.fetched}\n${k.until}\n${k.etag ?: ""}\n${k.modified ?: ""}\n".toByteArray(Charsets.ISO_8859_1) + k.bytes)
            Files.move(part.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) { part.delete() } // A full disk only means the tile is kept in memory alone
    }

    /** A damaged file counts as missing. */
    private fun read(from: File): Kept? = try {
        val l = String(from.readBytes(), Charsets.ISO_8859_1).split("\n", limit = 5)
        Kept(l[4].toByteArray(Charsets.ISO_8859_1), l[2].ifEmpty { null }, l[3].ifEmpty { null }, l[0].toLong(), l[1].toLong())
    } catch (e: IOException) { null } catch (e: RuntimeException) { null }

    /** Drops the oldest tiles first once the files grow past [limit]. The system may clear the directory when space is short, which only costs a reload. */
    private fun trim() {
        val all = dir.listFiles() ?: return
        var size = all.sumOf { it.length() }
        if (size <= limit) return
        for (f in all.sortedBy { it.lastModified() }) { val length = f.length(); if (f.delete()) size -= length; if (size <= limit) break }
    }

    companion object {
        /** How many tiles stay in memory, of 20 to 40 KB each, before the drawing decodes them. */
        const val MEMORY = 40
        /** The most the tile files take together. */
        const val LIMIT = 60L shl 20
        /** How long a tile stays fresh when the server does not say: 7 days, the least the tile policy allows. */
        const val WEEK = 7 * 24 * 3_600_000L
    }
}

/** One answer of the tile server, read from the text the fetcher returned, in the form [TileSource.fetch] describes. A text that is not such an answer is an [IOException]. */
private class Answer(text: String) {
    val code: Int
    val body: ByteArray
    private val headers: Map<String, String>

    init {
        val cut = text.indexOf("\n\n")
        val l = (if (cut < 0) text else text.substring(0, cut)).split('\n')
        code = l[0].toIntOrNull() ?: throw IOException("Not an answer of the tile server")
        headers = l.drop(1).filter { it.contains(": ") }.associate { it.substringBefore(": ").lowercase(Locale.ROOT) to it.substringAfter(": ") }
        body = (if (cut < 0) "" else text.substring(cut + 2)).toByteArray(Charsets.ISO_8859_1)
    }

    /** The tag and the time of change that the server gave, for the next request. */
    val etag: String? get() = headers["etag"]
    val modified: String? get() = headers["last-modified"]
    /** False when the server forbids keeping the tile. */
    val keeps: Boolean get() = headers["cache-control"]?.let { has(it, "no-store") } != true

    /**
     * How long the server says the tile stays fresh, from `max-age` or else `Expires`; 0 when the server says the
     * tile must be checked each time it is used; null when it says nothing. A `max-age` that is not a number the
     * clock can hold counts as nothing said, and one too long for the clock is cut down to [MOST], which no fetch
     * outlives.
     */
    fun life(now: Long): Long? {
        headers["cache-control"]?.let { control ->
            if (has(control, "no-cache")) return 0
            AGE.find(control)?.let { m -> val seconds = m.groupValues[1].toLongOrNull() ?: return null; return if (seconds > MOST / 1000) MOST else seconds * 1000 }
        }
        headers["expires"]?.let { try { return ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now } catch (e: DateTimeException) { } }
        return null
    }

    /** Whether [control] lists the directive [name]. The names are not case-sensitive. */
    private fun has(control: String, name: String) = control.split(',').any { it.trim().startsWith(name, ignoreCase = true) }

    private companion object {
        val AGE = Regex("(?<![a-z])max-age=\"?(\\d+)", RegexOption.IGNORE_CASE)
        /** The longest freshness kept: half the clock's range, so that added to the time of the fetch it stays inside it. */
        const val MOST = Long.MAX_VALUE / 2
    }
}
