package com.biplov.skymere.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.log2

/** The credit the tile policy and the licence ask for, on the map and never hidden (design 2.3 and 4.8). */
const val CREDIT = "© OpenStreetMap contributors"

/**
 * What the screen reader says of the credit and of its tap. The rule "keep it usable" and watchpoint 11 ask that
 * everything tappable be described, so the description carries the credit itself and what the tap opens.
 */
const val CREDIT_HINT = "© OpenStreetMap contributors, tap to open the OpenStreetMap copyright page"

/** The pale square a tile that is not loaded or cannot be had stands in as: the loading grid (design section 6, row S3). */
private val PLACEHOLDER = Color(0xFFDDDDDD)

/**
 * The map's tiles, drawn as they are fetched: each tile at its own 256 pixels and hard edges (design 4.5), at the
 * screen place [Geo] gives it for the [zoom], with the north-west corner of the [view] at the top-left of the
 * canvas until S4's camera brings panning. A tile not loaded or not to be had stands in as a pale square, so the
 * loading grid is visible from the first frame. The credit of design 2.3 sits at the bottom right, tappable: the
 * tap goes to [onCredit], which the page that hosts the map (S8, S9) wires to the copyright page.
 *
 * The tiles come from [cache] through a [TileLoader] of its own, so the loader's limits — two downloads at a
 * time, one fetch per tile in flight, and the [TileLoader.MAX_TILES] cap on what a view can ask for — hold here.
 *
 * S4 adds the camera and its gestures (design 4.5). A [Camera] is plain state of the canvas, opened on the
 * middle of [view] at [zoom] the first time it is drawn, and every move is handed to [onCamera], so the host that
 * draws from the camera can follow it. A drag pans it, a pinch zooms it about the place under the middle of the
 * fingers, and a double tap zooms in by one level about the place tapped; every move is cut back to the zoom
 * limits with the anchor kept still and then kept on the map by [Camera.clamped]. The tiles themselves are
 * still placed by [view] and [zoom] as S3 places them, until a later segment draws them from the camera. The
 * camera is keyed on the view and the zoom (S8 keying note), so a new view or a new zoom opens a fresh camera on
 * it and the map never carries a stale centre into a different view.
 *
 * TODO(S4-follow): the view-edge clamp belongs to the draw-from-camera segment — today a zoom-out anchored at the
 * map edge pins the centre, and the centre stays pinned there until that segment draws the tiles from the camera.
 */
@Composable
fun MapCanvas(
    view: Bounds,
    zoom: Int,
    cache: TileCache,
    onCredit: () -> Unit,
    modifier: Modifier = Modifier,
    onCamera: (Camera) -> Unit = {},
) {
    val z = zoom.coerceIn(0, TileSource.MAX_ZOOM)
    val loader = remember(cache) { TileLoader(cache) }
    var tiles by remember(view, z) { mutableStateOf<List<TileLoader.Tile>>(emptyList()) }
    // Whether not one tile of the view could be fetched (design 4.7): the loading grid gives way to one line on a
    // plain background, while the layers over the map and the credit go on.
    var tilesFailed by remember(view, z) { mutableStateOf(false) }
    LaunchedEffect(view, z, loader) {
        // The placeholders first, so the loading grid shows while the tiles are fetched.
        val wanted = loader.tilesFor(view, z)
        tiles = wanted.map { TileLoader.Tile(it.x, it.y, null) }; tilesFailed = false
        tiles = loader.load(wanted, z)
        tilesFailed = tiles.isNotEmpty() && tiles.all { it.image == null }
    }
    // The camera is plain state (design 4.5), read and written in the gesture itself so no move is lost between frames.
    // Keyed on the view and the zoom (S8 keying note), so a new view or zoom opens a fresh camera on it.
    val camera = remember(view, z) { mutableStateOf(openingCamera(view, z)) }
    val report by rememberUpdatedState(onCamera)
    fun move(next: Camera) { val kept = next.clamped(); if (kept != camera.value) { camera.value = kept; report(kept) } }
    val gestures = Modifier
        .pointerInput(Unit) {
            // A drag pans and a pinch zooms about the place under the middle of the fingers, so the ground there stays under them (design 4.5).
            detectTransformGestures { middle, pan, stretch, _ ->
                val c = camera.value
                val anchor = c.placeUnder(middle.x, middle.y, size)
                val zoomed = c.zoomedAbout(log2(stretch.toDouble()), anchor)
                // TODO(S4): a fast drag goes on and slows down with the velocity the scene measures (ui/SceneScreen.kt dragScene), unless Android's animations are off; nothing keeps the speed yet.
                move(zoomed.offsetBy(-pan.x.toDouble(), -pan.y.toDouble(), zoomed.zoom))
            }
        }
        .pointerInput(Unit) {
            // A double tap zooms in by one level about the place tapped, in two steps: zoomBy(1.0) cut back to the zoom limits, then clamped (design 4.5).
            detectTapGestures(onDoubleTap = { tap ->
                val c = camera.value
                move(c.zoomedAbout(1.0, c.placeUnder(tap.x, tap.y, size)))
            })
        }
    Box(modifier) {
        Canvas(Modifier.fillMaxSize().clipToBounds().then(gestures)) {
            val first = Geo.tileOf(view.north, view.west, z)
            val side = TileLoader.TILE_PX.toFloat()
            for (t in tiles) {
                // Columns wrap at the antimeridian: a view across 180 degrees draws the far column beside the near one, not off the canvas (S3 fix 1).
                val left = Math.floorMod(t.x - first.x, Geo.tilesPerSide(z)).toFloat() * TileLoader.TILE_PX
                val top = (t.y - first.y).toFloat() * TileLoader.TILE_PX
                val image = t.image
                if (image == null) {
                    // A tile that is not loaded stands in as a pale square, unless none of them could be had at all
                    // (design 4.7): then the plain background shows through, with one line over it below.
                    if (!tilesFailed) drawRect(PLACEHOLDER, topLeft = Offset(left, top), size = Size(side, side))
                } else {
                    // Unscaled and hard-edged, as the app's rule for pictures asks (design 4.5).
                    translate(left, top) {
                        drawImage(image.asImageBitmap(), IntOffset.Zero, IntSize(image.width, image.height), IntOffset.Zero, IntSize(TileLoader.TILE_PX, TileLoader.TILE_PX), filterQuality = FilterQuality.None)
                    }
                }
            }
        }
        // The one line of design 4.7 when the tile server cannot be had: the layers over the map go on, and the
        // credit stays, so this says only what it must.
        if (tilesFailed) {
            BasicText("Map tiles did not load", Modifier.align(Alignment.Center).padding(8.dp), TextStyle(Color.Black, 12.sp))
        }
        BasicText(
            CREDIT,
            Modifier.align(Alignment.BottomEnd).padding(horizontal = 8.dp, vertical = 4.dp).clickable { onCredit() }.semantics { contentDescription = CREDIT_HINT },
            TextStyle(Color.Black, 11.sp),
        )
    }
}

/** The camera that opens on the middle of [view] at [zoom], counted in tile units so the latitude is the middle of the Mercator map too. */
private fun openingCamera(view: Bounds, zoom: Int): Camera {
    val side = Geo.tilesPerSide(zoom).toDouble()
    val corner = Geo.project(view.north, view.west, zoom)
    val down = Geo.project(view.south, view.west, zoom).y - corner.y
    val middle = Geo.unproject(corner.x + view.lonSpan / 360.0 * side / 2, corner.y + down / 2, zoom)
    return Camera(middle.lat, middle.lon, zoom.toDouble())
}

/** The place on the ground under the point of the canvas [x] pixels east and [y] south of its corner, the middle of the canvas being the camera's centre. */
private fun Camera.placeUnder(x: Float, y: Float, size: IntSize): LatLon {
    val moved = offsetBy(x.toDouble() - size.width / 2.0, y.toDouble() - size.height / 2.0, zoom)
    return LatLon(moved.centerLat, moved.centerLon)
}

/**
 * The camera zoomed by [levels] about [anchor], cut back to the zoom limits of [Camera] before the middle moves,
 * so the anchor stays still at the lowest and highest zoom too, and then kept on the map.
 */
private fun Camera.zoomedAbout(levels: Double, anchor: LatLon): Camera {
    val to = (zoom + levels).coerceIn(Camera.MIN_ZOOM, Camera.MAX_ZOOM)
    return zoomBy(to - zoom, anchor.lat, anchor.lon).clamped()
}
