package com.biplov.skymere

import com.biplov.skymere.data.*
import com.biplov.skymere.map.Bounds
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Asks the real service. Runs only with LIVE=1, so ordinary tests never need the internet. */
class LiveCheck {
    @Test fun realPlaces() {
        assumeTrue(System.getenv("LIVE") == "1")
        val s = Service(); val now = System.currentTimeMillis()
        val typed = listOf("Pune", "Reykjavik", "Longyearbyen", "Ushuaia", "Kathmandu", "Apia", "Chatham", "Leh", "São Paulo", "東京", "Nuuk", "Yakutsk")
        for (p in FAMOUS.map { it.place } + typed.mapNotNull { t -> s.search(t).firstOrNull().also { if (it == null) println("$t: nothing found") } }) {
            val f = Forecast(s.forecast(p), now); val i = f.today(now); val d = i?.let(f::day); val h = f.local(now).hour
            check(d != null && d.hours.size == 25) { "${p.name}: no day" }
            println("${p.name}, ${p.where}: ${f.local(now).toLocalTime().withNano(0)} ${d.hours[h].temp} C ${d.label(h.toDouble(), true)}, sun ${d.light} %.1f to %.1f, picture ${p.city ?: "lake"}, days ${(0..6).count { f.day(it) != null }}".format(d.sunrise, d.sunset))
        }
    }

    @Test fun nearbyCityAndLand() {
        assumeTrue(System.getenv("LIVE") == "1")
        val s = Service(); val here = s.settle(s.here()); check(here.name.isNotEmpty() && s.here().kmTo(here) < 60); println("nearby city found, settled on a searchable place: ${here.id > 0}")
        for (t in listOf("Shillong", "Leh", "Jaisalmer", "Bergen", "Nairobi", "Suva")) { val p = s.search(t).first(); val f = s.facts(p, 2025); val l = p.copy(facts = f).look; println("${p.name}, ${p.where}: $f -> ${l?.let { "${it.ground} ${it.trees} ${it.main} ${it.second} ${it.front}" } ?: "lake"}") }
    }

    /** What the grid services answer for a view of Mumbai, saved under build/ to be copied once into app/src/test/resources/api as the answers GridTest reads. */
    @Test fun gridOfMumbai() {
        assumeTrue(System.getenv("LIVE") == "1")
        val s = Service(); val out = File("build/grid"); out.mkdirs()
        for ((name, text) in listOf("grid-mumbai" to s.grid(MUMBAI_VIEW, 12), "grid-air-mumbai" to s.gridAir(MUMBAI_VIEW, 12))) {
            val g = GridParser.parse(text, 0); File(out, "$name.json").writeText(text)
            println("$name: ${g.points.size} places, ${g.times.size} hours, ${text.length} characters, ${File(out, "$name.json").length()} bytes, ${text.length / g.points.size} a place")
        }
    }

    private companion object { /** About 60 km across, the city in the south, the sea in the west of it. */ val MUMBAI_VIEW = Bounds(19.35, 18.80, 72.57, 73.17) }

    /** What the radar service's index answers, saved under build/ to be copied once into app/src/test/resources/api as the answer RadarTest reads (S7). */
    @Test fun radarMaps() {
        assumeTrue(System.getenv("LIVE") == "1")
        val out = File("build/radar"); out.mkdirs()
        val text = Radar.fetch() ?: error("the radar flag is off, so no index is asked for")
        val index = Radar.parse(text, System.currentTimeMillis()); File(out, "radar-maps.json").writeText(text)
        println("radar-maps: host ${index.host}, ${index.past.size} past and ${index.nowcast.size} nowcast frames, ${index.latest?.let { Radar.ageText(it, System.currentTimeMillis()) } ?: "none"}, ${text.length} characters")
    }
}
