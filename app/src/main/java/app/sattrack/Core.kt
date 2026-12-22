package app.sattrack

import org.json.JSONArray
import org.json.JSONObject

/** The Rust core (android/rust), which compiles the desktop app's orbit and catalog code. */
object Core {
    init {
        System.loadLibrary("sattrack_core")
    }

    external fun init(cacheDir: String): String
    external fun sync(force: Boolean): String
    external fun passes(lat: Double, lon: Double, altM: Double, minEl: Double, hours: Int, gainVhf: Double, gainL: Double): String
    external fun live(norad: Long, lat: Double, lon: Double, altM: Double, gainVhf: Double, gainL: Double): String

    external fun positions(lat: Double, lon: Double, altM: Double): String
    external fun track(norad: Long, lat: Double, lon: Double, altM: Double): String

    /** Where every satellite is right now. */
    fun positions(s: Station): Fix {
        val o = JSONObject(positions(s.lat, s.lon, s.altM))
        return Fix(o.getLong("now"), o.getDouble("sunLat"), o.getDouble("sunLon"), o.getJSONArray("sats").objects().map {
            SatPos(
                it.getLong("norad"), it.getString("name"), it.getDouble("lat"), it.getDouble("lon"),
                it.getDouble("altKm"), it.getDouble("speedKmS"), it.getDouble("az"), it.getDouble("el"),
            )
        })
    }

    /** Ground track from 45 minutes ago to 100 minutes ahead. */
    fun track(norad: Long, s: Station): List<TrackPoint> = JSONArray(track(norad, s.lat, s.lon, s.altM)).let { a ->
        (0 until a.length()).map { i -> a.getJSONArray(i).let { TrackPoint(it.getLong(0), it.getDouble(1), it.getDouble(2)) } }
    }

    fun passes(s: Station): List<Sat> {
        val arr = JSONObject(passes(s.lat, s.lon, s.altM, s.minEl, s.hours, s.gainVhf, s.gainL)).getJSONArray("sats")
        return arr.objects().map(::parseSat)
    }

    fun live(norad: Long, s: Station): Live? {
        val raw = live(norad, s.lat, s.lon, s.altM, s.gainVhf, s.gainL)
        if (raw == "null") return null
        val o = JSONObject(raw)
        return Live(
            az = o.getDouble("az"), el = o.getDouble("el"), rangeKm = o.getDouble("rangeKm"),
            rangeRateKmS = o.getDouble("rangeRateKmS"), altKm = o.getDouble("altKm"),
            speedKmS = o.getDouble("speedKmS"), sunlit = o.getBoolean("sunlit"),
            downlinks = o.getJSONArray("downlinks").objects().map {
                LiveDownlink(it.getDouble("rxMhz"), it.getDouble("shiftKhz"), parseSignal(it.getJSONObject("signal")))
            },
        )
    }
}

data class SatPos(
    val norad: Long, val name: String, val lat: Double, val lon: Double,
    val altKm: Double, val speedKmS: Double, val az: Double, val el: Double,
)

class Fix(val now: Long, val sunLat: Double, val sunLon: Double, val sats: List<SatPos>)

data class TrackPoint(val t: Long, val lat: Double, val lon: Double)

data class Downlink(
    val freqMhz: Double, val band: String, val service: String, val modulation: String,
    val bandwidth: String, val polarization: String, val notes: String,
    val eirpDbm: Double?, val powerSource: String?,
)

data class Signal(val grade: String, val belowOverheadDb: Double, val lossDb: Double, val dbm: Double?)

data class SkyPoint(val t: Long, val az: Double, val el: Double)

data class Pass(
    val aos: Long, val tca: Long, val los: Long, val aosAz: Double, val maxEl: Double,
    val losAz: Double, val durationSecs: Long, val visual: Boolean, val path: String,
    val signal: List<Signal>, val sky: List<SkyPoint>,
) {
    fun isLive(now: Long) = now in aos..los
}

data class Sat(
    val norad: Long, val name: String, val category: String, val badge: String, val summary: String,
    val tleAgeDays: Double, val el: Double?, val downlinks: List<Downlink>, val passes: List<Pass>,
) {
    fun nextPass(now: Long) = passes.firstOrNull { it.los > now }
}

data class LiveDownlink(val rxMhz: Double, val shiftKhz: Double, val signal: Signal)

data class Live(
    val az: Double, val el: Double, val rangeKm: Double, val rangeRateKmS: Double,
    val altKm: Double, val speedKmS: Double, val sunlit: Boolean, val downlinks: List<LiveDownlink>,
)

private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
private fun JSONObject.optDoubleOrNull(k: String) = if (isNull(k)) null else getDouble(k)
private fun JSONObject.optStringOrNull(k: String) = if (isNull(k)) null else getString(k)

private fun parseSignal(o: JSONObject) =
    Signal(o.getString("grade"), o.getDouble("belowOverheadDb"), o.getDouble("lossDb"), o.optDoubleOrNull("dbm"))

private fun parseSat(o: JSONObject) = Sat(
    norad = o.getLong("norad"), name = o.getString("name"), category = o.getString("category"),
    badge = o.getString("badge"), summary = o.getString("summary"), tleAgeDays = o.getDouble("tleAgeDays"),
    el = o.optDoubleOrNull("el"),
    downlinks = o.getJSONArray("downlinks").objects().map {
        Downlink(
            it.getDouble("freqMhz"), it.getString("band"), it.getString("service"), it.getString("modulation"),
            it.getString("bandwidth"), it.getString("polarization"), it.getString("notes"),
            it.optDoubleOrNull("eirpDbm"), it.optStringOrNull("powerSource"),
        )
    },
    passes = o.getJSONArray("passes").objects().map { p ->
        Pass(
            aos = p.getLong("aos"), tca = p.getLong("tca"), los = p.getLong("los"), aosAz = p.getDouble("aosAz"),
            maxEl = p.getDouble("maxEl"), losAz = p.getDouble("losAz"), durationSecs = p.getLong("durationSecs"),
            visual = p.getBoolean("visual"), path = p.getString("path"),
            signal = p.getJSONArray("signal").objects().map(::parseSignal),
            sky = p.getJSONArray("sky").let { a ->
                (0 until a.length()).map { i -> a.getJSONArray(i).let { SkyPoint(it.getLong(0), it.getDouble(1), it.getDouble(2)) } }
            },
        )
    },
)
