package com.biplov.skymere.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.Settings
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.biplov.skymere.data.Radar
import com.biplov.skymere.data.RadarFrame
import com.biplov.skymere.data.RadarIndex
import com.biplov.skymere.ui.LocalGrey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** How long one radar frame stays on screen while the loop plays: about two frames a second, as the design asks (design 4.9). */
const val RADAR_TICK_MS = 500L

/**
 * Which radar frame is showing and whether it plays (design 4.9): plain state, like [Camera], so the ticking and
 * the scrubber are thin. [selected] counts frames oldest first; [tick] steps to the next when playing and loops at
 * the end. With Android's animations off, [RadarPlayback.still] stands on the newest frame and never plays.
 */
class RadarPlayback(frames: List<RadarFrame>) {
    /** The frames to play, oldest first; empty when the index has none, and nothing is drawn then. */
    val frames: List<RadarFrame> = frames
    /** Which frame shows, cut back to the first and the last; the newest to start with, so the map opens on the present. */
    var selected: Int = if (frames.isEmpty()) 0 else frames.lastIndex
    /** Whether the frames play in order; the play control turns it. */
    var playing: Boolean = false
    /** The frame showing, or null when there are no frames. */
    val frame: RadarFrame? get() = frames.getOrNull(selected)
    /** Show the frame [i] names, cut back to the first and the last. */
    fun select(i: Int) { if (frames.isNotEmpty()) selected = i.coerceIn(0, frames.lastIndex) }
    /** Step to the next frame when playing, looping at the end; the frame showing when stopped, or with one frame alone. */
    fun tick(): RadarFrame? { if (playing && frames.size > 1) selected = (selected + 1) % frames.size; return frame }

    companion object {
        /** Playback with Android's animations off: the newest frame, still (design 4.9, the accessibility setting respected). */
        fun still(frames: List<RadarFrame>) = RadarPlayback(frames).apply { playing = false; selected = frames.lastIndex.coerceAtLeast(0) }
    }
}

/**
 * Radar tiles as bytes, cached the way the base tiles are (S2, S3): each frame's path carries its own time, so a
 * tile under a path never changes and is kept as long as the cache holds it — no expiry and no conditional
 * requests. The memory window and the file limit are the base cache's own numbers, and the files go under the
 * radar's own directory in the app's cache directory, trimmed oldest first past the limit. A tile that cannot be
 * had is null, and nothing is drawn in its place (design 4.7). [dir] must be the radar's own directory, because
 * the trimming deletes the oldest files it finds there.
 */
class RadarTiles(private val dir: File, private val fetch: (String) -> ByteArray? = ::downloadTile, private val memory: Int = TileCache.MEMORY, private val limit: Long = TileCache.LIMIT) {
    private val recent = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>) = size > memory
    }
    private val lock = Any()

    /** The bytes of the tile at [url]: from memory or a file when held, else fetched once and kept. Null when it cannot be had. Calls block; the layer calls it off the interface thread. */
    fun tile(url: String): ByteArray? {
        val file = File(dir, name(url))
        synchronized(lock) { recent[url]?.let { return it } }
        if (file.isFile) read(file)?.let { bytes -> synchronized(lock) { recent[url] = bytes }; return bytes }
        val bytes = try { fetch(url) } catch (e: Exception) { null } ?: return null
        if (bytes.isEmpty()) return null
        synchronized(lock) { recent[url] = bytes }
        write(file, bytes); trim()
        return bytes
    }

    /** The file name a tile's address keeps under [dir]: the address with every mark it cannot be a file name of, which stays one name per tile because a frame's path carries its own time. */
    private fun name(url: String) = url.substringAfter("://").replace(Regex("[^A-Za-z0-9]"), "-")

    /** Files past the limit, oldest first, as [TileCache] does, so a two-hour loop of tiles cannot fill the disk. */
    private fun trim() {
        val files = dir.listFiles { f -> f.isFile } ?: return
        var total = files.sumOf { it.length() }
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= limit) break
            if (f.delete() || !f.exists()) total -= f.length()
        }
    }

    /** Reads a tile file, counting an unreadable or empty one as missing, and removing it. */
    private fun read(file: File): ByteArray? = try {
        val bytes = file.readBytes()
        if (bytes.isEmpty()) { file.delete(); null } else bytes
    } catch (e: IOException) { file.delete(); null }

    /** Writes a tile through a temporary file and moves it in one step, so a tile half-written when the app was killed is never read as one. */
    private fun write(file: File, bytes: ByteArray) = try {
        dir.mkdirs(); val part = File(dir, "${file.name}.part")
        part.writeBytes(bytes)
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: IOException) { Unit }
}

/** Downloads one radar tile as bytes, as the base tiles are downloaded: ten seconds to connect, fifteen to read, and a megabyte is as large as a tile gets. */
private fun downloadTile(url: String): ByteArray {
    val c = URL(url).openConnection() as HttpURLConnection
    try {
        c.connectTimeout = 10_000; c.readTimeout = 15_000
        if (c.responseCode != 200) throw IOException("status ${c.responseCode}")
        val out = ByteArrayOutputStream(); val part = ByteArray(8192)
        c.inputStream.use { s -> while (true) { val n = s.read(part); if (n < 0) break; out.write(part, 0, n); if (out.size() > 1_000_000) throw IOException("more than a tile") } }
        return out.toByteArray()
    } finally { c.disconnect() }
}

/**
 * Whether the coverage tile says there is no radar over the place (design 4.9): its middle pixel black means the
 * service has no radar here, which is what tells "not raining" from "no radar here". Null when the tile cannot be
 * had or holds no pixel, which draws no caption either — coverage unknown is not coverage absent.
 */
fun coverageSaysNoRadar(image: Bitmap?): Boolean? = image?.takeIf { it.width > 0 && it.height > 0 }?.let {
    val p = it.getPixel(it.width / 2, it.height / 2)
    ((p shr 16) and 255) <= 32 && ((p shr 8) and 255) <= 32 && (p and 255) <= 32
}

/**
 * Whether Android's animations are on, the accessibility setting design 4.9 respects: off when both the animator
 * and the transition scales are zero, and then the radar stands on its newest frame instead of looping. A setting
 * that cannot be read counts as on, since refusing to show the radar would be the harsher answer.
 */
fun radarAnimationsOn(context: Context): Boolean = try {
    val r = context.contentResolver
    val animator = Settings.Global.getFloat(r, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    val transition = Settings.Global.getFloat(r, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f)
    animator > 0f || transition > 0f
} catch (e: Exception) { true }

/**
 * The radar layer over the map (design 4.9 and section 5): the frames of the past two hours and the nowcast as
 * raster tiles drawn at their tile positions over the base, the way [MapCanvas] places its tiles, played in order
 * at about two a second when the play control says so and stood on the newest frame when Android's animations are
 * off. The scrubber sits beside the play control where S8 places the layer choices, the coverage caption shows
 * past zoom 7 or where there is no radar, the radar's own time is named, and the RainViewer credit the terms ask
 * for (design 4.8) rides along. Radar is drawn smoothly, unlike the base tiles, because it is a soft field and
 * not a picture.
 *
 * Nothing is invented: without an index or a frame nothing is drawn, and a tile that cannot be had draws nothing
 * in its place (design 4.7). Nothing here asks for a tile past zoom 7 — the server has none there — nor when
 * [Radar.enabled] is false, so a public or paid build shows no radar at all.
 */
@Composable
fun RadarLayer(
    view: Bounds,
    zoom: Int,
    index: RadarIndex?,
    tiles: RadarTiles,
    onCredit: () -> Unit,
    modifier: Modifier = Modifier,
    animated: Boolean? = null,
    now: Long = System.currentTimeMillis(),
) {
    // The flag gate of design 2.2, seconded: with MAP_RADAR off nothing radar-shaped is ever composed — not the
    // caption, not the controls, not the credit — whatever index or tiles are handed in.
    if (!Radar.enabled) return
    val grey = LocalGrey.current
    val paper = if (grey) Color(0xFFF0F0F0) else Color(0xFFF3F0E8)
    val ink = if (grey) Color(0xFF2B2B2B) else Color(0xFF23303A)
    val animations = animated ?: radarAnimationsOn(LocalContext.current)
    // The radar is drawn from its own zoom: the camera's within the server's limit, zoom 7 past it, enlarged to fit (design 4.9).
    val radarZoom = Radar.zoomFor(zoom)
    val frames = index?.frames ?: emptyList()
    val play = remember(index, animations) { if (animations) RadarPlayback(frames) else RadarPlayback.still(frames) }
    var selected by remember(index, animations) { mutableStateOf(play.selected) }
    var playing by remember(index, animations) { mutableStateOf(play.playing) }

    // The frames play in order when the play control says so (design 4.9): the toggle drives the ticker, which
    // steps the playback and loops back to the oldest frame at the end, and toggle-off stops it. With the
    // animations off nothing ticks, and the newest frame stands still.
    LaunchedEffect(playing, animations, index) {
        play.playing = playing
        try {
            while (playing && animations && frames.size > 1) { delay(RADAR_TICK_MS); play.tick(); selected = play.selected }
        } finally { play.playing = false }
    }

    val frame = frames.getOrNull(selected)
    // The tiles of the frame showing, fetched and decoded off the interface thread; past zoom 7 or with the flag off there are none to fetch (design 4.9).
    var loaded by remember(view, zoom, frame?.path, index) { mutableStateOf(emptyList<Pair<TileXY, Bitmap?>>()) }
    LaunchedEffect(view, zoom, frame, index, tiles) {
        // The ask is capped (S7 review note 2, design 4.9's budget): a city view asks for one tile and a straddling
        // one up to four, and a wide view drops the rest past the cap and counts them, instead of a thousand
        // requests in one go against the server's hundred-a-minute limit.
        val load = Radar.tilesForLoad(view, zoom)
        val wanted = load?.tiles
        val current = frame; val host = index
        if (wanted == null || current == null || host == null) { loaded = emptyList(); return@LaunchedEffect }
        if (load.dropped > 0) Log.w("Skymere", "Radar dropped ${load.dropped} tiles past the cap for a view this wide")
        loaded = withContext(Dispatchers.IO) {
            wanted.map { t ->
                val bytes = Radar.tileUrl(host, current, radarZoom, t.x, t.y)?.let { tiles.tile(it) }
                val image = try { bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } } catch (e: Exception) { null }
                t to image
            }
        }
    }

    // The one coverage tile tells "not raining" from "no radar here" (design 4.9); unknown draws no caption.
    var covered by remember(view, zoom, index, tiles) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(view, zoom, index, tiles) {
        val spot = Radar.coverageFor(view, zoom)
        if (spot == null || index == null) { covered = null; return@LaunchedEffect }
        covered = withContext(Dispatchers.IO) {
            val bytes = Radar.coverageUrl(index, radarZoom, spot.x, spot.y)?.let { tiles.tile(it) }
            val says = coverageSaysNoRadar(try { bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } } catch (e: Exception) { null })
            says?.let { !it }
        }
    }

    Box(modifier) {
        Canvas(Modifier.fillMaxSize()) {
            // Placed on the base map's own grid, which [MapCanvas] pins to the camera-zoom tile holding the view's
            // north-west corner, but at the radar's own zoom: each zoom-7 tile sits where a camera-zoom tile at its
            // place would, so the two line up pixel for pixel; past the server's limit the zoom-7 tiles are drawn
            // enlarged to the map's scale, smoothly (design 4.9).
            val z = zoom.coerceIn(0, TileSource.MAX_ZOOM)
            val step = 1 shl (z - radarZoom).coerceAtLeast(0)
            val per = TileLoader.TILE_PX * step
            val anchor = Geo.tileOf(view.north, view.west, radarZoom)
            val base = Geo.tileOf(view.north, view.west, z)
            for ((t, image) in loaded) {
                val left = (Math.floorMod(t.x - anchor.x, Geo.tilesPerSide(radarZoom)) * step + anchor.x * step - base.x).toFloat() * TileLoader.TILE_PX
                val top = ((t.y - anchor.y) * step + anchor.y * step - base.y).toFloat() * TileLoader.TILE_PX
                image?.let {
                    translate(left, top) { drawImage(it.asImageBitmap(), IntOffset.Zero, IntSize(it.width, it.height), IntOffset.Zero, IntSize(per, per), filterQuality = FilterQuality.Medium) }
                }
            }
        }

        // The caption only while the radar is on: with the flag off no address is ever built, and without an index
        // or a frame nothing is drawn, so neither says "model-scale" or "no radar here" over a map that carries no
        // radar (design 4.7, 4.9). A zero-frame index is the S7 review note 3: it shows no caption either.
        val caption = if (Radar.enabled && index != null && frames.isNotEmpty()) Radar.caption(zoom, covered) else null
        caption?.let {
            BasicText(it, Modifier.align(Alignment.TopCenter).padding(horizontal = 6.dp, vertical = 2.dp).background(paper), TextStyle(ink, 12.sp))
        }
        frame?.let {
            BasicText(Radar.ageText(it, now), Modifier.align(Alignment.BottomStart).padding(start = 6.dp, end = 6.dp, bottom = 26.dp).background(paper), TextStyle(ink, 11.sp))
        }
        if (frames.isNotEmpty()) {
            // The frame scrubber beside the play control; with the animations off the newest frame stands still and
            // there is nothing to play (design 4.9). S8 keeps the band above the attribution strip at the bottom of
            // the page — the OSM credit bottom right, the RainViewer credit above it — so neither rides under it.
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 46.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (animations) {
                    BasicText(
                        if (playing) "Pause" else "Play",
                        Modifier.clickable { playing = !playing }.semantics { contentDescription = if (playing) "Pause the radar loop, tap to pause" else "Play the radar loop, tap to play" },
                        TextStyle(ink, 13.sp),
                    )
                }
                RadarScrubber(frames.size, selected, ink, { play.select(it); selected = play.selected }, Modifier.weight(1f))
            }
        }
        // The credit of the terms (design 4.8, watchpoint 3), above the OSM credit line at the bottom right (S8).
        if (frames.isNotEmpty()) RadarCredit(onCredit, Modifier.align(Alignment.BottomEnd).padding(end = 6.dp, bottom = 26.dp).background(paper))
    }
}

/**
 * The frame scrubber: a drag or a tap picks the frame, as the hour bar of S6 does, and it is described for the
 * screen reader with the frame it stands on (watchpoint 11). S8 places it in the band above the attribution strip
 * at the bottom of the map, clear of the credits on either side; this is the control it shares that position with.
 */
@Composable
fun RadarScrubber(count: Int, selected: Int, ink: Color, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    fun pick(x: Float, width: Float) { if (width > 0f && count > 0) onSelect((x / width * count).toInt().coerceIn(0, count - 1)) }
    Box(Modifier.fillMaxWidth().height(36.dp).then(modifier)
        .pointerInput(count) { detectHorizontalDragGestures { change, _ -> pick(change.position.x, size.width.toFloat()) } }
        .pointerInput(count) { detectTapGestures { pick(it.x, size.width.toFloat()) } }
        .semantics { contentDescription = "Radar frame, frame ${selected + 1} of $count. Drag or tap to choose the frame." }) {
        Canvas(Modifier.fillMaxSize()) {
            val y = size.height / 2f
            drawLine(ink.copy(alpha = 0.4f), androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), 2.dp.toPx())
            val x = size.width * (selected + 0.5f) / count
            drawCircle(ink, radius = 6.dp.toPx(), center = androidx.compose.ui.geometry.Offset(x, y))
        }
    }
}

/**
 * The credit RainViewer asks for whenever the radar is on (design 4.8 and the amendment's line on 7.4):
 * "Weather data by RainViewer", whose tap opens rainviewer.com, described as watchpoint 11 and the house rule
 * ask. S8 places it beside the OpenStreetMap credit at the bottom of the screen.
 */
@Composable
fun RadarCredit(onCredit: () -> Unit, modifier: Modifier = Modifier) {
    BasicText(
        Radar.CREDIT,
        modifier.clickable { onCredit() }.semantics { contentDescription = Radar.CREDIT_HINT },
        TextStyle(Color(0xFF23303A), 11.sp),
    )
}