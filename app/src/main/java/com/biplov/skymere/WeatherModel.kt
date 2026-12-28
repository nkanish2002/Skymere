package com.biplov.skymere

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.biplov.skymere.data.*
import com.biplov.skymere.data.Place.Companion.NOWHERE
import com.biplov.skymere.map.Bounds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneOffset

/** Saved places and their weather. Used from the interface thread; files and network run on [io]. */
class WeatherModel(private val store: Store, private val service: Service, private val clock: () -> Long = System::currentTimeMillis,
                   private val io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(4), private val device: suspend () -> Place? = { null },
                   /** False for a list that is only looked at, as when a widget asks for its city. */ private val keep: Boolean = true,
                   /** Called when the list or the open place has been saved. */ private val saved: () -> Unit = {},
                   /** What the versions of the app had to tell. */ private val versions: List<News> = News.ALL) : ViewModel() {
    val places = mutableStateListOf<Place>()
    var current by mutableStateOf<Place?>(null); private set
    /** The time, refreshed by [tick]. */
    var now by mutableLongStateOf(clock()); private set
    /** Goes up when the scene should move to the present hour: a place was opened, or the app was away for long. */
    var visit by mutableIntStateOf(0); private set
    /** The place just removed and where it stood, while that can be undone. */
    var removed by mutableStateOf<Pair<Int, Place>?>(null); private set
    var settings by mutableStateOf(store.settings()); private set
    /** What the phone itself uses, for everything the user has not chosen. */
    var phone by mutableStateOf(Units())
    val units get() = settings.units(phone)
    fun choose(s: Settings) { settings = s; viewModelScope.launch(io) { synchronized(store) { store.save(settings) } } }
    private val forecasts = mutableStateMapOf<Long, Forecast>()
    private val airs = mutableStateMapOf<Long, Air>()
    private val troubles = mutableStateMapOf<Long, Trouble>()
    private val asking = mutableStateMapOf<Long, Boolean>()
    private val pacing = HashMap<Long, Pacing>(); private val airPacing = HashMap<Long, Pacing>(); private val askingAir = HashSet<Long>()
    private val grids = mutableStateMapOf<Long, Grid>(); private val airGrids = mutableStateMapOf<Long, Grid>(); private val gridTroubles = mutableStateMapOf<Long, Trouble>()
    private val gridPacing = HashMap<Long, Pacing>(); private val airGridPacing = HashMap<Long, Pacing>(); private val askingGrid = HashSet<Long>(); private val askingAirGrid = HashSet<Long>()
    private var left = 0L

    init {
        val saved = store.places(); places += saved.places.distinctBy { it.id }; current = places.firstOrNull { it.id == saved.current } ?: places.firstOrNull(); store.tidy(places.map { it.id }.toSet())
        current?.let { p -> store.forecast(p.id)?.let { forecasts[p.id] = it } } // the scene opens with weather, not without
        val others = places.filter { it != current }
        viewModelScope.launch { for (p in places.toList()) { val a = withContext(io) { store.air(p.id) }; if (a != null && p.id !in airs) airs[p.id] = a } }
        viewModelScope.launch { for (p in others) { val f = withContext(io) { store.forecast(p.id) }; if (f != null && p.id !in forecasts) forecasts[p.id] = f } }
        viewModelScope.launch { val p = current ?: return@launch; val (g, a) = withContext(io) { store.grid(p.id) to store.gridAir(p.id) }; g?.let { grids[p.id] = it }; a?.let { airGrids[p.id] = it } } // the map opens with the last grid, not without
    }

    fun forecast(p: Place) = forecasts[p.id]
    /** The weather of the map's last view of [p] (design 4.3), or null until one arrives. */
    fun grid(p: Place) = grids[p.id]
    /** The air quality of the same view, or null: it comes from a service of its own and may fail on its own. */
    fun airGrid(p: Place) = airGrids[p.id]
    /** Why the map of [p] has no weather: the grid call failed and no saved grid is there to show (design 4.7). Null with a grid on hand, however old. */
    fun gridTrouble(p: Place) = gridTroubles[p.id]
    fun loadingGrid(p: Place) = p.id in askingGrid
    /** Null until it arrives, or when that service is out of reach. Everything else works without it. */
    fun air(p: Place) = airs[p.id]
    fun trouble(p: Place) = troubles[p.id]
    fun loading(p: Place) = asking[p.id] == true
    fun saved(p: Place) = places.any { it.id == p.id }

    /** Opens the city the user is in: by the phone's location when allowed, otherwise by the internet connection. */
    fun find() {
        if (loading(NOWHERE)) return
        asking[NOWHERE.id] = true; troubles -= NOWHERE.id; looked = true; val before = visit
        viewModelScope.launch {
            try { val p = withContext(io) { val p = device() ?: service.here(); try { service.settle(p) } catch (e: ServiceException) { p } }
                if (visit == before || current == null) open(p) else if (!saved(p)) { val known = store.known(p); places += known; remember(); refresh(known) } } // someone who has opened a city meanwhile stays there
            catch (e: ServiceException) { troubles[NOWHERE.id] = e.trouble } finally { asking -= NOWHERE.id }
        }
    }
    /** Someone new is still on the welcome page. Until they choose, nothing is looked up. */
    val greeting get() = !settings.welcomed && places.isEmpty()
    /** The welcome page is done. What comes next was chosen there. */
    fun welcomed() { looked = true; if (!settings.welcomed) choose(settings.copy(welcomed = true, seen = newest)) }
    private val newest get() = versions.last().number
    /** An older version was here before this one, so there is something to tell. */
    val news get() = !greeting && settings.seen < newest
    /** What came after the version that had shown number [seen], or the newest again. */
    fun since(seen: Int) = News.since(seen, versions)
    fun toldNews() { if (settings.seen < newest) choose(settings.copy(seen = newest)) }
    /** Looks by itself only for someone new, never after the last city was removed. */
    private var looked = places.isNotEmpty()

    /** Shows a place, saving it if it is new. */
    fun open(p: Place) { val known = places.firstOrNull { it.id == p.id } ?: store.known(p).also { places += it }; current = known; now = clock(); visit++; remember(); refresh(known) }

    /** Shows the open city in another of its scenes, everywhere. */
    fun showScene(n: Int) {
        val at = places.indexOfFirst { it.id == current?.id }; if (at < 0 || places[at].scene == n) return
        val p = places[at].copy(scene = n); places[at] = p; current = p
        remember { places.toList().firstOrNull { it.id == p.id }?.let(store::follow) } // the scene chosen last, whichever is saved first
    }

    fun remove(p: Place) {
        val at = places.indexOfFirst { it.id == p.id }; if (at < 0) return
        forgetRemoved(); places.removeAt(at); removed = at to p
        if (current?.id == p.id) { current = places.getOrNull(at) ?: places.lastOrNull(); visit++ }
        remember()
    }
    fun undoRemove() { val (at, p) = removed ?: return; removed = null; if (!saved(p)) places.add(at.coerceAtMost(places.size), p); if (current == null) { current = p; visit++ }; remember(); refresh(p) }
    fun forgetRemoved() { removed?.let { (_, p) -> if (!saved(p)) { forecasts -= p.id; airs -= p.id; troubles -= p.id; grids -= p.id; airGrids -= p.id; gridTroubles -= p.id; viewModelScope.launch(io) { store.forget(p.id) } } }; removed = null }
    /** Moves a place to another position in the list. */
    fun moveTo(p: Place, to: Int) { val from = places.indexOfFirst { it.id == p.id }; if (from >= 0) move(p, to - from) }
    /** Moves a place [by] steps in the list. */
    fun move(p: Place, by: Int) { val from = places.indexOfFirst { it.id == p.id }; val to = from + by; if (from < 0 || to !in places.indices) return; places.add(to, places.removeAt(from)); remember() }
    private fun remember(more: () -> Unit = {}) { if (keep) viewModelScope.launch(io) { synchronized(store) { store.save(places.toList(), current?.id); more() }; saved.invoke() } }

    /** The app came to the front. */
    fun resume() {
        now = clock(); if (left > 0 && now - left > Pacing.FRESH) visit++
        for ((id, t) in troubles) if (t == Trouble.UNREACHABLE) { pacing[id]?.worked(); airPacing[id]?.worked() } // the phone may be back online
        current?.let(::refresh); if (current == null && !looked && !greeting) find()
    }
    fun pause() { left = clock() }
    /** Called now and then while the app is in front. */
    fun tick() { now = clock(); current?.let(::refresh) }
    fun refreshAll() = places.forEach { refresh(it) }

    /** Asks for new weather when it is time, or at once when the user asks. */
    fun refresh(p: Place, asked: Boolean = false) {
        if (p.id == NOWHERE.id) return find()
        if (p.id == current?.id) refreshAir(p)
        val pace = pacing.getOrPut(p.id) { Pacing() }
        if (loading(p) || !asked && !pace.due(forecasts[p.id]?.fetchedAt, clock())) return
        asking[p.id] = true
        val land = if (p.city == null && p.facts == null) viewModelScope.launch { learn(p) } else null
        viewModelScope.launch {
            try {
                val f = withContext(io) { val text = service.forecast(p); val at = clock(); val f = try { Forecast(text, at) } catch (e: Exception) { throw ServiceException(Trouble.FAULT, e) }; store.save(p.id, text, at); f }
                if (land != null) withTimeoutOrNull(2500) { land.join() } // so the landscape does not change under the first look
                forecasts[p.id] = f; troubles -= p.id; pace.worked(); now = clock()
            } catch (e: ServiceException) { troubles[p.id] = e.trouble; pace.failed(clock()) } finally { asking -= p.id }
        }
    }

    /** Only for the city on screen, and quietly: a failure is tried again later and never shown as trouble with the weather. */
    private fun refreshAir(p: Place) {
        val pace = airPacing.getOrPut(p.id) { Pacing() }
        if (p.id in askingAir || !pace.due(airs[p.id]?.fetchedAt, clock(), Pacing.AIR)) return
        askingAir += p.id
        viewModelScope.launch {
            try { airs[p.id] = withContext(io) { val text = service.air(p); val at = clock(); val a = try { Air(text, at) } catch (e: Exception) { throw ServiceException(Trouble.FAULT, e) }; store.saveAir(p.id, text, at); a }; pace.worked() }
            catch (e: ServiceException) { pace.failed(clock()) } finally { askingAir -= p.id }
        }
    }

    /**
     * Asks for the weather of a view of the map around [p], the view and zoom the page shows, when it is time by the
     * [Pacing] rule: half an hour after the last answer, as the forecast is asked for (design 4.3). So the page may ask
     * at its opening, when the camera comes to rest and every minute it stays open, and nothing goes out before it is
     * time. The last grid of the place is kept (data/Store.kt, grid-<id>.json) and shown with its age until a new one
     * arrives, so the map opens with weather and a failure costs nothing that was there: without any grid a failure
     * is told through [gridTrouble], never a value of its own (design 4.7). The air quality of the view is asked for on
     * its own rule, [Pacing.AIR], and quietly as [refreshAir]: a failure there draws nothing.
     */
    fun refreshGrid(p: Place, view: Bounds, zoom: Int) {
        if (p.id in askingGrid) return
        askingGrid += p.id; val pace = gridPacing.getOrPut(p.id) { Pacing() }
        viewModelScope.launch {
            try {
                val kept = grids[p.id] ?: withContext(io) { store.grid(p.id) }?.also { grids[p.id] = it } // the last grid opens the map while a new one is on its way
                if (pace.due(kept?.fetchedAt, clock())) {
                    val g = withContext(io) { val text = service.grid(view, zoom); val at = clock(); try { GridParser.parse(text, at) } catch (e: Exception) { throw ServiceException(Trouble.FAULT, e) }.also { store.saveGrid(p.id, text, at) } }
                    grids[p.id] = g; gridTroubles -= p.id; pace.worked(); now = clock()
                }
            } catch (e: ServiceException) { if (grids[p.id] == null) gridTroubles[p.id] = e.trouble; pace.failed(clock()) } finally { askingGrid -= p.id } // a grid on hand is shown with its age, whatever came of the call
        }
        if (p.id in askingAirGrid) return
        askingAirGrid += p.id; val air = airGridPacing.getOrPut(p.id) { Pacing() }
        viewModelScope.launch {
            try {
                val kept = airGrids[p.id] ?: withContext(io) { store.gridAir(p.id) }?.also { airGrids[p.id] = it }
                if (!air.due(kept?.fetchedAt, clock(), Pacing.AIR)) return@launch
                airGrids[p.id] = withContext(io) { val text = service.gridAir(view, zoom); val at = clock(); try { GridParser.parse(text, at) } catch (e: Exception) { throw ServiceException(Trouble.FAULT, e) }.also { store.saveGridAir(p.id, text, at) } }; air.worked()
            } catch (e: ServiceException) { air.failed(clock()) } finally { askingAirGrid -= p.id }
        }
    }

    /** The last radar index, kept like the grids so the radar layer opens at once (design 4.9), or null without a usable one. None is read in a build without the radar. Reads a file, so never on the interface thread. */
    fun radar(): RadarIndex? = if (Radar.enabled) store.radar() else null
    /** Keeps a fresh radar index for the next opening. Does nothing in a build without the radar. */
    fun keepRadar(text: String, fetchedAt: Long) { if (Radar.enabled) viewModelScope.launch(io) { store.saveRadar(text, fetchedAt) } }

    /** Finds out about the land around a place, once. Until that works, a guess from the latitude has to do. */
    private suspend fun learn(p: Place) {
        val facts = try { withContext(io) { service.facts(p, Instant.ofEpochMilli(clock()).atZone(ZoneOffset.UTC).year - 1) } } catch (e: ServiceException) { return }
        val at = places.indexOfFirst { it.id == p.id }; if (at < 0) return
        places[at] = places[at].copy(facts = facts); if (current?.id == p.id) current = places[at]; remember()
    }

    suspend fun search(typed: String): List<Place> = withContext(io) { service.search(typed) }
}
