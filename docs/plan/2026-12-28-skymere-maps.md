# Design — maps and public-data layers for Skymere, Android-native

Dated 2026-12-27. Design only, no code. It replaces the earlier framing of this item, which was written for a web app before the repository had been read. That framing assumed a browser (CORS, a JavaScript bundle, React) and web map libraries. Skymere is a native Android app, so everything below is stated for Kotlin, Jetpack Compose, Gradle and Android's network and drawing stack.

Claims checked against the repository carry a file path and line, for example `data/Service.kt:27`. Claims checked on the web carry `[V]` and the address that was read on 2026-12-27. Claims that are estimates or judgement carry `[I]`.

## Amendment v1.1, 2026-12-27: the fork is for personal use

The owner confirmed on 2026-12-27 that the Skymere fork is mostly for personal use. That is now the baseline of this plan, and the sections named below are amended in place. The text before the amendment is kept as `/tmp/skymere-design.v1.0.md`.

1. **Radar is in the main build wave.** RainViewer's free API is for personal and educational use, and personal use satisfies it. Verdict line 3, the RainViewer row of section 2.2, the new section 4.9, the radar line of section 5, segment S7 and decisions 9.4 and 9.5 change. The layer carries RainViewer's required credit. If the app ever becomes public or paid, the layer comes out or the source is agreed anew with RainViewer (section 7, point 3).
2. **Open-Meteo's non-commercial terms are met by personal use.** Donations remain allowed. The condition matters only if the app becomes commercial (section 7, point 5).
3. **The update channel still changes.** `BuildConfig.REPO` is pointed at `nkanish2002/Skymere`, or the self-update is switched off. A fork build that updates itself from the upstream repository loses the map at its first update, personal use or not (section 7, point 4, decision 9.2).
4. **The highest zoom stays 16.** Personal volume makes 17 to 19 tolerable under the tile policy; 16 remains the cleaner default (decision 9.3).
5. **Attribution and privacy stay as written.** The credit for OpenStreetMap and the link for Open-Meteo's CC BY 4.0 data are obligations whatever the use. Nothing in this plan needs a key or a registration.

## Amendment v1.2, 2026-12-28: the grid is asked for on the pacing rule alone

The map was built in S8 and its fix 1 with the grid on the app's existing `Pacing` rule and nothing else. Section 4.3 is amended in place to say so; its earlier text is in the history of this file.

1. **No fetch for a view the last grid does not cover.** The page reports its view at its opening, every minute and when the camera comes to rest (`map/MapScreen.kt:272, 399, 405`), and `Pacing.due` alone decides whether a grid is asked for (`WeatherModel.kt:169-179`, `data/Store.kt:98-104`): with no grid on hand or one half an hour old, so while the map is open at most once every half hour, and after a failed ask the retry comes out after 1, 2, 4, 8, 16 or 30 minutes (`ModelTest.kt:134-153`). Panning or zooming out beyond the area the last grid covers fetches nothing sooner, and nothing in the app lets the user ask for a grid by hand. `PRIVACY.md` says the same.
2. **A grid that follows the camera is a possible later feature, not shipped.** Asking sooner when the view leaves the area the last grid covers would mean more calls to Open-Meteo while the user pans, so it would need a limit of its own `[I]` (section 7, point 5). It is named here as an option and is not in this version.

## 0. Verdict

1. **Map base: draw the map ourselves in a Compose `Canvas`, with raster tiles from OpenStreetMap's public tile server.** No library, no key, no cost, and the APK stays near its present 2.9 MB. osmdroid is the fallback if the gesture work overruns. MapLibre Android is not used in the first version: it would add 17 to 22 MB per CPU type to an app whose whole APK is 2.9 MB today.
2. **Layers: weather from Open-Meteo and radar from RainViewer, through the request pattern the app already uses.** Temperature, precipitation, wind, cloud and air quality arrive as one request for a grid of points around the part of the map on screen; radar tiles come from RainViewer's public API. No key anywhere.
3. **Radar is in the first version, on the terms of personal use.** RainViewer's free API is for personal and educational use, and the fork is for personal use (amendment v1.1). The layer shows the past two hours of rain and snow, needs no key, and carries the required credit "Weather data by RainViewer". If the app ever becomes public or paid, the layer comes out or the source is agreed anew with RainViewer.
4. **The map is a new screen beside the scene, not a layer in it.** The OpenGL scene stays as it is. A real map cannot be drawn inside it legibly, and the scene is what the widgets and the live wallpaper show.

## 1. The app as it is (verified in the repository)

| Fact | Where |
|---|---|
| Language and interface: Kotlin and Jetpack Compose, Compose BOM 2024.09.00, activity-compose 1.10.1 | `app/build.gradle.kts:3-5, 31-33` |
| Build: Gradle 9.3.1 wrapper, Android Gradle Plugin 9.1.1, `minSdk` 33, `targetSdk` and `compileSdk` 36 | `gradle/wrapper/gradle-wrapper.properties`, `build.gradle.kts:1-4`, `app/build.gradle.kts:7-13` |
| Third-party libraries: none besides Compose, AndroidX core and kotlinx.coroutines. JSON is read with `org.json`. There is no Retrofit, OkHttp, Kotlin serialization or dependency injection | `app/build.gradle.kts:30-41` |
| Entry point: one activity, `MainActivity`, which builds the one view model | `app/src/main/AndroidManifest.xml:17`, `MainActivity.kt:33-34` |
| Model: `WeatherModel` holds the list of places, the open place, forecasts, air quality and failures; network and files run on `Dispatchers.IO` with four threads | `WeatherModel.kt:23-45` |
| Network: `Service` wraps `HttpURLConnection` with 10 s connect and 15 s read timeouts, treats 429 as "busy", caps an answer at 2 MB, and takes its fetch function as a parameter, which is how tests inject saved answers | `data/Service.kt:27, 69-82` |
| Requests in use: forecast, air quality (`us_aqi`), geocoding, elevation and last year's archive, all key-free Open-Meteo, plus GeoJS for the city of the connection | `data/Service.kt:29-54` |
| Hourly values already read: temperature, feels like, humidity, precipitation chance and amount, weather code, cloud cover, visibility, wind speed, direction and gusts, UV, day or night | `data/Service.kt:64`, `data/Forecast.kt:46-53` |
| Air quality: United States AQI by hour, with names for the bands | `data/Air.kt:6-16` |
| Saving: small files written atomically, with the time of the fetch on the first line | `data/Store.kt:49-51, 69-75` |
| Refresh times: 30 minutes for weather, 3 hours for air quality, 1 to 30 minutes back after a failure | `data/Store.kt:86-93` |
| Units: Celsius, km/h, mm and metres from the services, converted for showing | `data/Units.kt:10-29` |
| The scene: `SceneView` is a `SurfaceView` with its own thread and EGL context; `SceneGl` draws at the size of a grid of cells and enlarges the result with hard edges | `gl/SceneView.kt:25, 130`, `gl/SceneGl.kt:23-26, 95-97` |
| A cell is a whole number of screen pixels, so the art is never blurred | `scene/SceneLayout.kt:10-15` |
| The scene sits in Compose through `AndroidView`, and is not created in interface preview mode | `ui/SceneScreen.kt:138-139, 180` |
| Gestures: the scene already measures finger velocity for its drag | `ui/SceneScreen.kt:299` |
| The scene stops drawing while a page covers it | `ui/SceneScreen.kt:157` |
| Pages over the scene: settings and "what's new" slide in as full pages with their own back handling | `ui/App.kt:98-107, 154-159` |
| Credits: a page of rows, each with a title, a line of text and an optional link that opens the browser; one card lists what leaves the phone | `ui/SettingsPage.kt:83-84` (opening a link), `SettingsPage.kt:259-277` (the rows, one of which lists what leaves the phone) |
| Black and white: the whole app, tiles included, can be shown in greys with a colour matrix | `ui/SettingsPage.kt:72` |
| Tests: JUnit 4 and Robolectric 4.16.1, saved answers under `app/src/test/resources/api/`, network only with `LIVE=1` | `app/build.gradle.kts:19, 35-40`, `app/src/test/java/com/biplov/skymere/DataTest.kt:14`, `LiveCheck.kt:7-8` |
| Build check: the `build-apk` workflow runs the unit tests on every push to `main` and `dev` | `.github/workflows/build-apk.yml:128` |
| Release: APKs on GitHub releases, self-update from the repository named in `BuildConfig.REPO`, which is set to `biplov13b/Skymere` | `app/build.gradle.kts:16`, `MainActivity.kt:36-37`, `update/Updates.kt` |
| Size of the released APK: `Skymere-1.1.0.apk` is 2,902,140 bytes | `[V]` `gh release view biplov13b/Skymere`, asset list |
| Licences: Apache 2.0 for the app's own code; parts adapted from chatcn stay under the chatcn Licence and are listed by file | `NOTICE`, `THIRD_PARTY_NOTICES.md` |
| Rules for changes: whole pixels for the picture, smooth dragging, never invent weather, no trackers or keys, update `PRIVACY.md` whenever something new is sent, and describe everything that can be tapped | `CONTRIBUTING.md`, "Rules for changes" |

What this changes from the earlier framing:

- There is no browser, so CORS does not apply and nothing needs a proxy.
- "Bundle weight" is APK weight, and the app is distributed as one APK per release.
- Android's `HttpURLConnection` sets no application name of its own: without a `User-Agent` header it sends `Dalvik/2.1.0 (Linux; U; Android ...)`, which is the library default that the tile policy forbids relying on `[V]` https://github.com/mozilla-mobile/focus-android/issues/1973. The existing `download` sets none (`data/Service.kt:69-82`).
- The tile policy asks websites to send a `Referer` and native apps not to.

## 2. Free data sources, with their terms checked

### 2.1 Weather on the map

| Source | Key | Terms | Verdict |
|---|---|---|---|
| Open-Meteo forecast API | None | Free for non-commercial use, under 10,000 calls a day, 5,000 an hour and 600 a minute; data under CC BY 4.0 with a link next to the data. "Voluntary donations, including contributions through a tip jar, are permitted", so the app's Ko-Fi link does not end the free use `[V]` https://open-meteo.com/en/terms, https://open-meteo.com/en/licence | Used. Already in the app (`data/Service.kt:29`) |
| Open-Meteo, many places in one request | None | `latitude` and `longitude` take comma-separated lists; the answer becomes a list of results. Up to 1,000 places in one call `[V]` https://open-meteo.com/en/docs (parameter table), https://openmeteo.substack.com/p/weather-data-for-multiple-locations | Used for the grid |
| Open-Meteo Air Quality API | None | Same terms. Hourly `us_aqi`; 11 km resolution over Europe, 45 km elsewhere `[V]` https://open-meteo.com/en/docs/air-quality-api | Used. Already in the app (`data/Service.kt:31`) |
| MET Norway locationforecast | None, a named `User-Agent` is required | Free with attribution | Not needed. Open-Meteo already covers it and the app proves the pattern |
| US National Weather Service api.weather.gov | None | United States only | Not used. The app's cities are world-wide (`data/Place.kt:77-108`) |
| OpenWeatherMap free tier | Key | Key and attribution required; paid tiers beyond | Not used. It is not the most free option |

Resolution to show the user: the forecast is from models 1 to 11 km apart, air quality 11 to 45 km `[V]` https://open-meteo.com/en/pricing. A map zoomed in to streets shows a smooth field, not a measurement for that street. The map says so in one line.

### 2.2 Map tiles

| Source | Key | Terms | Verdict |
|---|---|---|---|
| OpenStreetMap public tiles, `https://tile.openstreetmap.org/{z}/{x}/{y}.png` | None | The tile usage policy: visible credit "© OpenStreetMap contributors", a `User-Agent` that names the app, tiles cached as the server's headers say or for at least 7 days, no bulk download and no prefetch, no `no-cache` headers, availability without guarantee. It recommends not hard-coding the address, a "report a map issue" link and a published contact `[V]` https://operations.osmfoundation.org/policies/tiles/ | Used as the default. Data under the Open Database License `[V]` https://www.openstreetmap.org/copyright |
| OpenFreeMap | None | No limits, no registration. Vector tiles and styles for MapLibre; a raster client cannot use them. Offline copies of up to 3,000 tiles are allowed `[V]` https://openfreemap.org/, https://openfreemap.org/quick_start/ | Not used in the first version. It would need MapLibre |
| CARTO basemaps (Voyager, Positron, Dark Matter) | Key, by e-mail | "Free up to 5 million requests a month for non-commercial use", but the raster address now takes `?key=` `[V]` https://carto.com/basemaps | Not used. Free with a key is not the most free |
| MapTiler free plan | Key | Free for "personal, or non-commercial use", with the MapTiler logo on the map `[V]` https://www.maptiler.com/cloud/plans/ | Not used. Key and logo |
| Stadia (formerly Stamen) | Key | Key required | Not used |
| RainViewer radar tiles | None, no registration | "This API is available for personal and educational use only." Credit is mandatory: "Weather data by RainViewer" with a link to rainviewer.com. Since 1 January 2026: the past two hours in steps of 10 minutes, one colour scheme (Universal Blue), highest zoom 7, 100 requests a minute per address, and no guarantee of availability `[V]` https://www.rainviewer.com/api.html, https://www.rainviewer.com/api/transition-faq.html, https://www.rainviewer.com/api/weather-maps-api.html, https://www.rainviewer.com/api/color-schemes.html | Used, because the fork is for personal use (amendment v1.1). It comes out if the app becomes public or paid. Decision 9.4 |

### 2.3 Attribution each source needs

- **OpenStreetMap:** the notice "© OpenStreetMap contributors" on the map, where it can be seen and not under a menu, and a statement that the data is under the Open Database License, usually by linking the copyright page `[V]` https://www.openstreetmap.org/copyright.
- **Open-Meteo:** "Weather data by Open-Meteo.com" with a link, next to the data `[V]` https://open-meteo.com/en/licence. The app shows this link today only on the credits page; the map adds it beside the data.
- **CAMS:** air quality comes from the Copernicus Atmosphere Monitoring Service, already credited on the credits page.
- **RainViewer:** the credit "Weather data by RainViewer" with a link to rainviewer.com, somewhere visible in the app `[V]` https://www.rainviewer.com/api.html, frequently asked questions.

The exact text is in section 4.8.

## 3. Map base for Android

### 3.1 The three choices

| | Compose canvas, drawn in the app | osmdroid 6.1.20 | MapLibre Android 13.8.1 |
|---|---|---|---|
| Licence | The app's own Apache 2.0 | Apache 2.0 `[V]` https://mvnrepository.com/artifact/org.osmdroid/osmdroid-android/6.1.20 | BSD 2-clause `[V]` https://mvnrepository.com/artifact/org.maplibre.gl/android-sdk |
| Added size | 0 KB | The AAR is 841 KB `[V]` same page | 17.5 MB at v11.13 by one report, about 22 MB per CPU type by another in April 2026; the native library cannot be stripped `[V]` https://github.com/maplibre/maplibre-native/issues/3866 |
| Coordinate on Maven | none | `org.osmdroid:osmdroid-android:6.1.20` | `org.maplibre.gl:android-sdk:<version>`, also `-opengl` and `-vulkan` variants `[V]` https://maplibre.org/maplibre-native/android/examples/artifacts/ |
| In Compose | A `Canvas` composable, as the scene's labels are drawn | `AndroidView` around a `MapView`, with `onResume`, `onPause` and `onDetach` handled by hand; the project warns that a map view built by hand leaks easily `[V]` https://github.com/osmdroid/osmdroid/wiki/Important-notes-on-using-osmdroid-in-your-app | `AndroidView` around a `MapView` with seven lifecycle calls `[V]` https://github.com/maplibre/maplibre-native/blob/main/platform/android/docs/getting-started.md |
| Tiles | Raster, drawn by the app | Raster, loaded and cached by the library | Vector styles by default; raster works as a style source |
| Overlays in the app's own colours | Drawn in the same canvas | Custom overlays on an Android `Canvas` | Style layers and GeoJSON |
| Graphics context | None | None | Its own OpenGL ES or Vulkan context, beside the scene's |
| State | New code to maintain | Last release August 2024 `[V]` https://central.sonatype.com/artifact/org.osmdroid/osmdroid-android | Active; size is an open complaint |

### 3.2 Choice and reasons

**Draw it in the app.** The reasons are tied to this app:

1. Size. The released APK is 2.9 MB and users update it over the app itself from GitHub. MapLibre would make the map 85 percent or more of the app, which is what two developers report for their own small apps `[V]` issue 3866.
2. House style. The app already draws its scene with shaders it wrote, reads JSON with `org.json`, and has no library beyond Compose. A map of about 500 to 800 lines of Kotlin fits that.
3. The map needs little: tiles at integer scales, pan, pinch, double tap and a fling. Rotation, 3D, vector styling and offline packs are not wanted.
4. The layers are drawings in the app's own colours. In one canvas they sit under the app's text and above the tiles without a second drawing system.
5. No key, no account, no logo.

**osmdroid is the fallback.** If the map base segment takes more than two further segments, or gestures stay wrong on phones, the tile drawing moves behind one small interface (`TileSource` and `TileCache`, section 4.1) and osmdroid takes the gesture and tile drawing work. Its `Configuration.getInstance().userAgentValue` must then be set to the app's name `[V]` osmdroid wiki.

**MapLibre is not chosen.** Size decides. Vector tiles would also mean a style and fonts hosted somewhere, and OpenFreeMap's public instance would be the only key-free source.

### 3.3 The OpenGL scene and a map layer

| Option | Finding |
|---|---|
| Replace the scene with a map | No. The scene is the app, the widgets and the live wallpaper draw it (`widget/WidgetPicture.kt`, `wallpaper/SkyWallpaper.kt`), and parts of it must stay under the chatcn Licence (`THIRD_PARTY_NOTICES.md`) |
| Draw the map inside the scene, above or below the land | No. The scene draws into pictures the size of a cell grid and enlarges them with hard edges (`gl/SceneGl.kt:23-26, 95-97`). A cell is a whole number of screen pixels (`scene/SceneLayout.kt:12-13`). A street map enlarged that way is blocks. The land in the scene is drawn from what is known about a place, not from geography (`art/Look.kt`), so a true map behind it would contradict it |
| A map screen beside the scene | Yes. It opens like the settings page, over the scene, and the scene stops drawing while it is covered (`SceneScreen` already takes `covered` and switches the drawer off, `ui/SceneScreen.kt:130, 157`). It shows the same place and the same chosen day and hour, in the app's colours |

A later, optional step is a map drawn in the scene's pixel style for a small picture in a widget. It is not part of this plan.

## 4. Architecture

### 4.1 Files

A new package `map/` beside `data/`, `scene/` and `gl/`, with the same split: the mathematics and the rules have no Android types and are tested on the Java virtual machine; the drawing and the network are thin.

| File | What it holds |
|---|---|
| `map/Geo.kt` | Projection between latitude and longitude and tile numbers; which tiles a view covers; the grid of points for a view; the limits of latitude a map allows |
| `map/TileSource.kt` | The tile address pattern, the app's `User-Agent`, the lowest and highest zoom, in one place, so the source can be switched without a redesign |
| `map/TileCache.kt` | Tiles kept in memory and as files, with the server's expiry time, a 7-day minimum, and a size limit |
| `map/TileLoader.kt` | Fetches the tiles a view needs, a few at a time, decodes them off the interface thread, never twice |
| `map/MapCanvas.kt` | The composable that draws tiles, a grid while they load, and the layers above them |
| `map/Camera.kt` | Centre, zoom and size of the view; moves under pan, pinch, double tap and fling |
| `data/Grid.kt` | A request for a grid of points, and the answer as values by hour and point |
| `map/Layers.kt` | The drawing of each layer from a grid and a camera |
| `map/MapScreen.kt` | The page: title, layer choices, time, attribution, failure states |

### 4.2 The data layer, reused

The grid request follows `Service` exactly (`data/Service.kt:27`): one function that builds the address and calls the injected fetch function, so tests pass a saved answer.

- **Weather grid.** One call to `https://api.open-meteo.com/v1/forecast` with comma-separated lists of latitudes and longitudes for the points of the view, the hourly variables the app already reads, `forecast_days=7` and `timeformat=unixtime`, as at `data/Service.kt:29, 64`. A grid of 5 by 5 points is 25 places in one call. The answer is a list of results, each shaped like the forecast the app already parses.
- **Air grid.** One call to the air quality service with `hourly=us_aqi`, as at `data/Service.kt:31`.
- **Saved places.** The grid call also carries the saved places on screen, so their markers get a temperature from the same answer.

Parsing lives beside `Forecast`: a missing value stays null and is drawn as missing, by the rule "Never invent weather".

### 4.3 Caching and refresh

- **Grids:** kept for the open place in memory and in one file per place in the store's form, the time of the fetch on the first line (`data/Store.kt:17, 56-59`), so the map opens with the last grid. While the map is open, a new grid is asked for at most once every half hour, by the existing `Pacing` rule (`data/Store.kt:98-104`, `WeatherModel.kt:169-179`): the page reports its view at its opening, every minute and when the camera comes to rest, and `Pacing.due` alone gates the ask — no grid on hand, or one half an hour old. After a failed ask the retry comes out after 1, 2, 4, 8, 16 or 30 minutes (`ModelTest.kt:134-153`). Moving to an area the last grid does not cover fetches nothing sooner, and the user cannot ask for a grid by hand (amendment v1.2).
- **Tiles:** files under the app's cache directory, named by zoom, column and row. The first load of a screen is about 12 tiles of 20 to 40 KB `[I]`. A tile is used again while the server's `Cache-Control` or `Expires` says it is fresh; after that it is asked again with `If-None-Match` and `If-Modified-Since`, and an answer 304 keeps the file. When the server sends no expiry, 7 days is the minimum, as the policy requires. The cache is trimmed to 60 MB, oldest first, on a background thread. Android may clear the cache directory when space is short, which only costs a reload.
- **Offline:** cached tiles and the saved grid are shown with "Updated 3 h ago" from `ageText` (`data/Forecast.kt:98-101`). With neither, one line says there is no map without a connection, in the wording of `Trouble.UNREACHABLE` (`data/Service.kt:18`).

### 4.4 Rules from the tile policy, in code

| Policy | Where |
|---|---|
| The exact address `https://tile.openstreetmap.org/{z}/{x}/{y}.png` | `map/TileSource.kt` |
| A `User-Agent` that names the app and gives a contact: `Skymere/<version> (+https://github.com/<repository>; contact: <mail>)`, built from `BuildConfig.VERSION_NAME`, `BuildConfig.REPO` and the mail address already in `ui/SettingsPage.kt:71` | `map/TileSource.kt`, set on every tile connection |
| No `Referer`, which `HttpURLConnection` does not send | nothing to do |
| Credit on the map, never hidden | section 4.8 |
| Caching by headers, 7 days at least, conditional requests | `map/TileCache.kt` |
| Only the tiles on screen are fetched, never more, and no "download the map" command | `map/TileLoader.kt` |
| No `Cache-Control` or `Pragma` headers | `map/TileCache.kt` |
| Highest zoom 16, one below the server's maximum, to keep sparse tiles from loading blank `[I]` | `map/TileSource.kt` |
| Few downloads at once: two, where osmdroid allows up to 12 `[V]` osmdroid wiki | `map/TileLoader.kt` |

### 4.5 Drawing and movement

- Tiles are drawn in a `Canvas` with `FilterQuality.None`, so they keep hard edges when scaled, in line with "Whole pixels only" `[V]` https://developer.android.com/reference/kotlin/androidx/compose/ui/graphics/FilterQuality. The zoom is free; a tile is drawn at its scale, and the nearest pixel is used.
- The camera changes are plain state. The drawing step reads a list of tiles prepared before it and allocates nothing, by the rule "Dragging must stay smooth".
- Pinch keeps the point under the fingers still; double tap zooms in by one; a fast drag goes on and slows down with the velocity the scene already measures (`ui/SceneScreen.kt:299`). With animations switched off in Android, there is no fling.
- Latitude is limited to about 85 degrees north and south, where the projection ends. Longitude wraps, so the map has no edge left or right.
- Black and white: tiles and layers are drawn through the same colour matrix that greys the app (`ui/SettingsPage.kt:72`).

### 4.6 What the screen shows of the app's state

- The place, day and hour are the scene's: the open place from `model.current`, the chosen day and the hours of `Forecast` (`WeatherModel.kt:29, 56`). The map opens on the open place at a zoom that shows about 60 km across `[I]`.
- Units come from `model.units` (`WeatherModel.kt:39`).
- Colours for temperature come from the scene's palette for the day, so the map and the scene agree.

### 4.7 What can fail

| Failure | Handling |
|---|---|
| Tile server unreachable or slow (10 s and 15 s timeouts as at `data/Service.kt:73`) | The grid stays, the layer is drawn over a blank background, one line says so |
| Tile server refuses (403 or similar) | No further tile requests for this run; the layer still draws; the credit line stays |
| Grid call fails | The saved grid is shown with its age, or nothing; never a value |
| A value missing for a point or hour | Nothing drawn there |
| Radar server unreachable or slow | The radar layer draws nothing and one line says so; the map and the other layers go on |

### 4.8 Attribution inside the app

1. **On the map, at the bottom, always visible:** two short pieces of text that can be tapped and open the browser, drawn in the app's text style, above the Android navigation bar:
   - `© OpenStreetMap contributors`, which opens `https://www.openstreetmap.org/copyright`. This is the notice the policy and the licence ask for, and the page it opens states the Open Database License.
   - `Weather data by Open-Meteo.com`, which opens `https://open-meteo.com/`. The licence asks for a link next to the data.
   - `Weather data by RainViewer`, which opens `https://www.rainviewer.com/`, shown while the radar layer is on. This is the wording RainViewer asks for.
2. **Credits page** (`ui/SettingsPage.kt:259-277`, `Credits`): a row "OpenStreetMap" with "Map tiles and map data, © OpenStreetMap contributors, under the Open Database License" and the link to the copyright page, and a row "RainViewer" with "Radar images from weather services around the world, by way of RainViewer" and the link to rainviewer.com. No library row is needed when the map is drawn in the app. With osmdroid, a row "osmdroid, Apache License 2.0" joins "Font and libraries".
3. **What leaves your phone** (credits page and `PRIVACY.md`): a row "The map": "OpenStreetMap's tile server receives which parts of the map you look at, as tile numbers. Open-Meteo receives points around the part of the map on screen. With the radar layer on, RainViewer's tile server receives the same tile numbers. Tiles stay in the app's cache."
4. **`NOTICE` and `THIRD_PARTY_NOTICES.md`:** one more line under the data already listed: "Map data © OpenStreetMap contributors, available under the Open Database License." and "Radar data by RainViewer".
5. **A map issue link:** the policy recommends it. The map's long press menu gets "Report a problem with the map", which opens `https://www.openstreetmap.org/fixthemap` `[I]`.
6. **`README.md`:** one feature line with the credit.

### 4.9 The radar layer

- **Index.** One file, `https://api.rainviewer.com/public/weather-maps.json`, read with the same injected fetch function as the rest of `data/`. It names the tile host and lists the frames of the past two hours, each with its time and path `[V]` https://www.rainviewer.com/api/weather-maps-api.html. It is fetched again when its `generated` time is 10 minutes old, and kept like the grid, so the layer opens at once.
- **Tiles.** `{host}{path}/512/{z}/{x}/{y}/2/1_1.png`: size 512, colour scheme 2, which is Universal Blue and the only scheme left `[V]` https://www.rainviewer.com/api/color-schemes.html, smoothed, with snow in its own colour. `{z}` is at most 7, the server's limit, so a view at a higher zoom enlarges the zoom-7 tiles that cover it: at most four for a view, one at city zoom `[I]`. Radar is drawn smoothly, unlike the base tiles, because it is a soft field and not a picture.
- **Coverage.** Where no radar exists the tile is transparent, the same as where it is not raining. One coverage tile per view, `/v2/coverage/0/512/{z}/{x}/{y}/0/0_0.png`, tells the two apart; black there means one line, "No radar coverage here".
- **Movement.** The frames can be played in order, about two a second, or stepped with the time control. With animations switched off in Android the newest frame stands still. The radar has no future and does not follow the map's chosen hour; its own time is shown, "Radar, 10 minutes ago".
- **Requests.** A view needs at most four radar tiles and one coverage tile; the whole two-hour loop is at most 49 requests once, then each frame is cached under its time-stamped path. The limit is 100 requests a minute per address `[V]` transition summary, so two downloads run at a time, as for the base tiles.
- **Terms in one place.** The layer is built on personal use. What serves that case is not a setting but a build flag that removes the layer, `MAP_RADAR`, true in this fork, so that a public or paid build can be made without it (decision 9.4).

## 5. What the user sees

- **Opening the map.** The city menu, which already has "Change scene" (`ui/CityMenu.kt:172-174`), gets a row "Map of the weather" in the same shape. The map comes up as a full page with a back button, as the settings page does (`ui/App.kt:98-99, 154`).
- **Top:** the place name, the day and hour chosen in the scene, and a row of choices: Temperature, Rain, Wind, Air quality, Cloud, Radar, Places, and None. One is on at a time, besides Places.
- **Time:** a drag along the bottom moves the hour, as it does on the scene, and returns to the present hour after a while.
- **Temperature:** the grid's points become soft-edged squares in the colours the scene uses for that temperature, with the number in the middle in the chosen unit. The user sees warm and cold areas move through the day.
- **Rain:** squares in blues by the amount per hour, lighter with the chance of rain when the amount is zero; "no rain" leaves the map clear.
- **Wind:** one arrow per point, pointing where the wind goes. The service gives where it comes from, which the app already reads that way (`ui/Details.kt:32, 51`: 180 degrees is "From the south"), so the arrow is turned half a turn from it. It is as long as the speed, with the speed in the chosen unit at the centre point.
- **Air quality:** squares in the six colours of the United States index, with the band name the app already uses (`data/Air.kt:15`).
- **Cloud:** grey squares by cover, which hides the map less as it clears.
- **Radar:** the past two hours of rain and snow as soft blue shapes over the map, playing in order or standing on the newest frame; "Radar, 10 minutes ago" and "Weather data by RainViewer" under it; "No radar coverage here" where there is no radar.
- **Places:** a dot with the name for each saved place on screen. A tap opens that place, as a tap does in the list.
- **Bottom:** the attribution of section 4.8, and "Updated 3 h ago" when the grid is old.
- **No connection:** the saved layers over the cached tiles, or the one line.

## 6. Segments

Rules: each segment changes at most two files that hold code, in one layer, and carries its tests. Documents ride with the segment that makes them true. The gate for every segment is `./gradlew :app:testDebugUnitTest --continue`, which the `build-apk` workflow runs on every push (`build-apk.yml:128`); no test opens the network.

The first segment includes the toolchain, because this machine has JDK 25 and no Android SDK at present. The build needs JDK 17 and SDK platform 36 with build-tools 36.0.0, as `CONTRIBUTING.md` says. Installing them is part of segment S1, and the plan treats the workflow's test job as the gate that counts if a local run is not possible.

| Segment | Files | What is built | Gate | Cost |
|---|---|---|---|---|
| S1 `map-geo` | `map/Geo.kt`, `app/src/test/java/com/biplov/skymere/MapGeoTest.kt` | Projection both ways, tiles a view covers, the grid of points, the latitude limit, wrapping at 180 degrees | Unit tests on the Java virtual machine, with known pairs of coordinates and tiles | None |
| S2 `map-tiles` | `map/TileSource.kt`, `map/TileCache.kt`; tests `TileCacheTest.kt` | Address, `User-Agent`, zoom limits; memory and file cache with expiry, 7-day floor, 304 and trimming | Tests with a fake fetch: a tile is asked once while fresh, again with the conditional headers after expiry, kept on 304, dropped at the size limit; the `User-Agent` string is on every request | None |
| S3 `map-draw` | `map/TileLoader.kt`, `map/MapCanvas.kt`; tests with Robolectric | Tiles for a view, two at a time, decoded off the interface thread, drawn unscaled; the loading grid; the attribution line | A compose test draws six tiles from the fake cache and shows the credit text; repeated drawing asks for no tile | None |
| S4 `map-move` | `map/Camera.kt` and the gesture part of `MapCanvas.kt`; tests `CameraTest.kt` | Pan, pinch, double tap, fling, limits | Tests: the point under the fingers stays still in a pinch; a fling ends inside the limits; a zoom past 16 is refused | None |
| S5 `grid-data` | `data/Grid.kt`, `data/Service.kt` (two new functions); tests `GridTest.kt`, answer saved under `app/src/test/resources/api/grid.json` | The grid request for weather and for air, the answer as values by hour and point, saved places in the same answer | A saved answer is read; a missing value is null; one call per view; the address matches the documentation's form | None |
| S6 `map-layers` | `map/Layers.kt`, `map/MapScreen.kt`; tests `LayersTest.kt` | The drawing of each layer from a grid; the page with its choices and time | One test per layer draws the colour of a known value; a missing value draws nothing | None |
| S7 `map-radar` | `data/Radar.kt`, `map/RadarLayer.kt`; tests `RadarTest.kt`, index saved under `app/src/test/resources/api/radar-maps.json` | The radar index, tile addresses, the zoom limit of 7, coverage, playing the frames, the credit line, and the `MAP_RADAR` build flag | A saved index is read; a view asks for at most four radar tiles and one coverage tile; no address goes past zoom 7; with the flag off no radar address is built | None |
| S8 `map-screen` | `map/MapScreen.kt` (wiring), `ui/App.kt` | The map as a page over the scene, which stops drawing when covered; the same place, day and hour | A compose test opens the map from the state and closes it with back | None |
| S9 `map-entry` | `ui/CityMenu.kt`, `ui/SettingsPage.kt` (credits rows) | The "Map of the weather" row; the credit rows and the "what leaves your phone" row | A compose test finds the row and the two credit lines | None |
| S10 `map-docs` | `PRIVACY.md`, `NOTICE`, `THIRD_PARTY_NOTICES.md`, `README.md` | The statements of section 4.8 | Read against the list in section 4.8 | None |
| S11 `map-release` | `app/build.gradle.kts`, `data/News.kt`, `ui/WhatsNew.kt`, `CHANGELOG.md` | Version 1.3.0 with its "what's new" page (`data/News.kt:8` takes a third entry) | The existing tests of "what's new" with the new entry | None |

Order: S1 to S4 build the base, S5 the data, S6 and S7 the layers, S8 the page, S9 to S11 the entry, the documents and the release. The cost outside the app is zero in every segment: no key, no paid plan, no new server.

If osmdroid is taken instead (section 3.2): S1 stays, S2 becomes the dependency and its settings, S3 and S4 are one segment with the map view in `AndroidView` and an overlay for layers, S5 to S11 stay.

## 7. Honesty watchpoints

1. **The tile server has no guarantee.** The policy says availability is best effort and that access can be blocked without notice after heavy use. The app asks for the tiles on screen and no more, which is the use the policy welcomes, but a block would reach every user of one version at once. The map must then show the layers over a plain background and say that the map is unavailable. The address lives in one file so that a switch to another source is one change.
2. **No offline map.** "Bulk download or prefetch" is forbidden by the policy, so the plan has no command to save an area for later. The cache serves only what was on screen.
3. **RainViewer's free API rests on personal use.** Its terms say the API is for personal and educational use only, and the owner has stated that this fork is for personal use (amendment v1.1). The radar layer is built on that statement. If the app is ever given to the public in general, published in a store, or paid for, the layer must come out of that build (the `MAP_RADAR` flag of section 4.9) or the use must be agreed anew with RainViewer. The service also promises no availability, and a data owner can ask for its radar to be removed. Decision 9.4.
4. **The fork's updates.** `BuildConfig.REPO` is `biplov13b/Skymere` (`app/build.gradle.kts:16`). As it stands, a build of the fork looks for new versions in the upstream repository and installs one over itself, which removes the map at the first update. Personal use does not protect against that. `BuildConfig.REPO` is pointed at `nkanish2002/Skymere`, where the fork's own releases would be, or the self-update is switched off. It also cannot install over the upstream app, because Android accepts an update only from the same signing key (`docs/RELEASING.md`). The fork needs its own repository name and its own key before a release, and its first users uninstall and install once. Decision 9.2.
5. **Open-Meteo's free use depends on how the app is paid for.** Personal use is non-commercial use, so the terms are met for this fork (amendment v1.1), and donations are allowed. Advertisements or subscriptions would make the use commercial. The guard matters only if the app goes that way. The limits are per address and per application; the grid adds one or two calls each half hour while the map is open, far below 10,000 a day.
6. **"Free" map services that are not key-free.** CARTO and MapTiler call their plans free, and both take a key. MapTiler's free plan also requires its logo.
7. **MapLibre's size.** Any later move to vector tiles should measure the APK with the library before it is chosen, as issue 3866 asks.
8. **Resolution.** The values are model output 11 km or coarser, so a map can look more exact than it is. One line under the title says "Model values, about 11 km apart" when the view is closer in than that `[I]`.
9. **Memory.** One 256 pixel tile is a quarter of a megabyte decoded. The memory cache is capped at 40 tiles.
10. **Privacy.** The tile numbers show which area is being looked at, which is already known to Open-Meteo from the place's position. The app still never stores the phone's location (`data/Here.kt:17`, `PRIVACY.md`), so the map shows no "you are here" dot unless the user asks for "City I'm in" while it is open.
11. **Accessibility.** The canvas has no content for screen readers by itself. The layer choice, the time, the attribution and every marker get descriptions, as the rule "Keep it usable" requires.

## 8. Sources read on 2026-12-27

- Skymere repository at commit `5d33bc0` of `main`, and `gh release view biplov13b/Skymere`.
- https://operations.osmfoundation.org/policies/tiles/ (tile usage policy)
- https://www.openstreetmap.org/copyright (licence and credit)
- https://open-meteo.com/en/terms, https://open-meteo.com/en/licence, https://open-meteo.com/en/pricing, https://open-meteo.com/en/docs, https://open-meteo.com/en/docs/air-quality-api
- https://openmeteo.substack.com/p/weather-data-for-multiple-locations (many places in one request)
- https://www.rainviewer.com/api.html, https://www.rainviewer.com/api/transition-faq.html, https://www.rainviewer.com/api/weather-maps-api.html, https://www.rainviewer.com/api/color-schemes.html
- https://openfreemap.org/, https://openfreemap.org/quick_start/
- https://carto.com/basemaps
- https://www.maptiler.com/cloud/plans/
- https://mvnrepository.com/artifact/org.osmdroid/osmdroid-android/6.1.20, https://central.sonatype.com/artifact/org.osmdroid/osmdroid-android, https://github.com/osmdroid/osmdroid/wiki/Important-notes-on-using-osmdroid-in-your-app
- https://mvnrepository.com/artifact/org.maplibre.gl/android-sdk, https://github.com/maplibre/maplibre-native/issues/3866, https://maplibre.org/maplibre-native/android/examples/artifacts/, https://github.com/maplibre/maplibre-native/blob/main/platform/android/docs/getting-started.md
- https://developer.android.com/reference/kotlin/androidx/compose/ui/graphics/FilterQuality
- https://github.com/mozilla-mobile/focus-android/issues/1973 (the default `User-Agent` of `HttpURLConnection` on Android)

## 9. Decisions for the owner

9.1 **Map base.** Drawn in the app (recommended), osmdroid, or MapLibre with its size.
9.2 **Updates for the fork.** Point `BuildConfig.REPO` at `nkanish2002/Skymere`, or switch the self-update off (recommended before any release, either way); keeping `biplov13b/Skymere` means the first update removes the map.
9.3 **Highest zoom.** 16 (recommended). The server's 19 is tolerable at personal volume, but 16 is the cleaner default.
9.4 **Radar.** In the first version, on the terms of personal use (recommended, amendment v1.1). Out of the build if the app becomes public or paid, or kept with RainViewer's agreement.
9.5 **Layers in the first version.** Temperature, rain, wind, air quality, cloud, radar and places (recommended); any can wait.
9.6 **Opening the map.** A row in the city menu (recommended), or also a tile in the week's details (`ui/Details.kt:40`) in a later version.
