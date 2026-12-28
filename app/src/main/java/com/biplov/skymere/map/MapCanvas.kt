package com.biplov.skymere.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
 */
@Composable
fun MapCanvas(
    view: Bounds,
    zoom: Int,
    cache: TileCache,
    onCredit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val z = zoom.coerceIn(0, TileSource.MAX_ZOOM)
    val loader = remember(cache) { TileLoader(cache) }
    var tiles by remember(view, z) { mutableStateOf<List<TileLoader.Tile>>(emptyList()) }
    LaunchedEffect(view, z, loader) {
        // The placeholders first, so the loading grid shows while the tiles are fetched.
        val wanted = loader.tilesFor(view, z)
        tiles = wanted.map { TileLoader.Tile(it.x, it.y, null) }
        tiles = loader.load(wanted, z)
    }
    Box(modifier) {
        Canvas(Modifier.fillMaxSize().clipToBounds()) {
            val first = Geo.tileOf(view.north, view.west, z)
            val side = TileLoader.TILE_PX.toFloat()
            for (t in tiles) {
                // Columns wrap at the antimeridian: a view across 180 degrees draws the far column beside the near one, not off the canvas (S3 fix 1).
                val left = Math.floorMod(t.x - first.x, Geo.tilesPerSide(z)).toFloat() * TileLoader.TILE_PX
                val top = (t.y - first.y).toFloat() * TileLoader.TILE_PX
                val image = t.image
                if (image == null) {
                    drawRect(PLACEHOLDER, topLeft = Offset(left, top), size = Size(side, side))
                } else {
                    // Unscaled and hard-edged, as the app's rule for pictures asks (design 4.5).
                    translate(left, top) {
                        drawImage(image.asImageBitmap(), IntOffset.Zero, IntSize(image.width, image.height), IntOffset.Zero, IntSize(TileLoader.TILE_PX, TileLoader.TILE_PX), filterQuality = FilterQuality.None)
                    }
                }
            }
        }
        BasicText(
            CREDIT,
            Modifier.align(Alignment.BottomEnd).padding(horizontal = 8.dp, vertical = 4.dp).clickable { onCredit() }.semantics { contentDescription = CREDIT_HINT },
            TextStyle(Color.Black, 11.sp),
        )
    }
}