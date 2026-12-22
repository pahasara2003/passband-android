package com.example.bandscope

import com.example.bandscope.ui.footprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin

class FootprintTest {
    /** Every edge point must see the satellite exactly on its horizon, also over a pole and the date line. */
    @Test fun edgeIsOneHorizonAway() {
        for ((lat, lon) in listOf(7.0 to 80.0, 85.0 to 10.0, -20.0 to 179.0)) {
            val want = Math.toDegrees(acos(6371.0 / (6371.0 + 820)))
            for ((la, lo) in footprint(lat, lon, 820.0)) {
                assertTrue(lo in -180.0..180.0)
                val (a, b, d) = Triple(Math.toRadians(lat), Math.toRadians(la), Math.toRadians(lo - lon))
                assertEquals(want, Math.toDegrees(acos(sin(a) * sin(b) + cos(a) * cos(b) * cos(d))), 1e-6)
            }
        }
    }
}
