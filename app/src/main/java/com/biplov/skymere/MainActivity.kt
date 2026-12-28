package com.biplov.skymere

import android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.biplov.skymere.data.Here
import com.biplov.skymere.data.Service
import com.biplov.skymere.data.Store
import com.biplov.skymere.map.TileCache
import com.biplov.skymere.data.phoneUnits
import com.biplov.skymere.notice.WeatherNotice
import com.biplov.skymere.ui.App
import com.biplov.skymere.ui.Launch
import com.biplov.skymere.update.Install
import com.biplov.skymere.update.Notice
import com.biplov.skymere.update.Updates
import com.biplov.skymere.wallpaper.Wallpapers
import com.biplov.skymere.widget.Widgets
import java.io.File
import java.time.Duration
import java.time.Instant

class MainActivity : ComponentActivity() {
    private val model: WeatherModel by viewModels { viewModelFactory { initializer { WeatherModel(Store(File(applicationContext.filesDir, "weather")), Service(), device = Here(applicationContext)::place, saved = { Wallpapers.changed(); WeatherNotice.tell(applicationContext) }) } } }

    private val updates: Updates by viewModels { viewModelFactory { initializer { val c = applicationContext
        Updates(File(c.filesDir, "update.json"), File(c.cacheDir, "update"), BuildConfig.VERSION_NAME, BuildConfig.REPO, { Install.fits(c, it) }) } } }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        window.isNavigationBarContrastEnforced = false
        if (savedInstanceState == null) openFrom(intent)
        val launch = if (savedInstanceState == null) Launch().also(::takeOver) else null
        setContent {
            MainScreen(model, updates, launch)
            LaunchedEffect(model.settings.grey) { val grey = model.settings.grey // Android's launch screen comes before the app, so it has to know already
                splashScreen.setSplashScreenTheme(if (grey) R.style.GreyLaunch else 0); window.setBackgroundDrawable(ColorDrawable(getColor(if (grey) R.color.night_grey else R.color.night))) }
        }
    }
    /** Leaves Android's launch screen up until the app has drawn the same picture under it. */
    private fun takeOver(launch: Launch) = splashScreen.setOnExitAnimationListener { screen ->
        screen.iconView?.let { val at = IntArray(2); it.getLocationInWindow(at); launch.center = Offset(at[0] + it.width / 2f, at[1] + it.height / 2f); launch.size = it.width.toFloat() }
        val ran = screen.iconAnimationStart?.let { Duration.between(it, Instant.now()).toMillis().coerceIn(0, 2000) } ?: 2000
        launch.from = System.nanoTime() - ran * 1_000_000
        screen.postOnAnimation { screen.postOnAnimation { screen.remove() } }
    }
    override fun onStart() { super.onStart(); model.phone = phoneUnits(this); model.resume(); Notice.front = true; Notice.clear(this); updates.reload() }
    /** Android hands over a tapped notification before or after the start, but always before this. */
    override fun onResume() { super.onResume(); if (fetching) { fetching = false; updates.fetch() } }
    override fun onStop() { Notice.front = false; model.pause(); Widgets.drawAll(this); super.onStop() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); openFrom(intent) }
    private var fetching = false
    /** A widget was tapped: shows its city. Or "Download" in the notification about a new version. */
    private fun openFrom(from: Intent) { fetching = from.getBooleanExtra(Notice.FETCH, false); val id = from.getIntExtra(EXTRA_APPWIDGET_ID, 0); if (id != 0 && !model.greeting) Widgets.city(this, id)?.let(model::open) }
}

/** What the activity shows (the S9/S8 follow): [App] with the map page's state kept here, where the city menu's
 *  "Map of the weather" line (S9) sets it through App's onMapOpen and the page (S8) comes up, and back sets it
 *  down. Kept when Android makes the activity again, as the scene's other pages are inside App. [mapCache] and
 *  [mapFetchIndex] are App's own; only tests pass them, to keep the network shut. */
@Composable
internal fun MainScreen(model: WeatherModel, updates: Updates? = null, launch: Launch? = null, mapCache: TileCache? = null, mapFetchIndex: (() -> String?)? = null) {
    var mapOpen by rememberSaveable { mutableStateOf(false) }
    App(model, updates, launch, mapOpen = mapOpen, onMapOpen = { mapOpen = it }, mapCache = mapCache, mapFetchIndex = mapFetchIndex)
}
