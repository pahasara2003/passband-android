package app.sattrack

import android.content.Context

/** Ground station and receiver settings; same fields and defaults as the desktop config.toml. */
data class Station(
    val name: String = "",
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val altM: Double = 0.0,
    val minEl: Double = 12.0,
    val hours: Int = 48,
    val gainVhf: Double = 2.0,
    val gainL: Double = 20.0,
) {
    // No location yet: the app asks for one on first launch instead of using a made-up place
    val isSet get() = name.isNotEmpty()

    fun save(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        .putString("name", name)
        .putString("lat", lat.toString()).putString("lon", lon.toString()).putString("alt", altM.toString())
        .putString("minEl", minEl.toString()).putInt("hours", hours)
        .putString("gainVhf", gainVhf.toString()).putString("gainL", gainL.toString())
        .apply()

    companion object {
        private const val PREFS = "station"

        fun load(ctx: Context): Station {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val d = Station()
            fun dbl(k: String, def: Double) = p.getString(k, null)?.toDoubleOrNull() ?: def
            return Station(
                name = p.getString("name", d.name)!!,
                lat = dbl("lat", d.lat), lon = dbl("lon", d.lon), altM = dbl("alt", d.altM),
                minEl = dbl("minEl", d.minEl), hours = p.getInt("hours", d.hours),
                gainVhf = dbl("gainVhf", d.gainVhf), gainL = dbl("gainL", d.gainL),
            )
        }
    }
}
