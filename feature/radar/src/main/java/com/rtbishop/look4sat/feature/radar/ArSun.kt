/*
 * Look4Sat. Amateur radio satellite tracker and pass predictor.
 * Copyright (C) 2019-2026 Arty Bishop and contributors.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.rtbishop.look4sat.feature.radar

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Apparent position of the Sun: azimuth from TRUE north clockwise, elevation (both in degrees) */
class SunAzEl(val azimuth: Double, val elevation: Double)

/**
 * Independent low-precision solar position (J. Meeus, "Astronomical Algorithms", chapters 12, 13 and 25),
 * accurate to about 0.01 degree, plus atmospheric refraction for standard conditions.
 */
object SunCalc {
    private const val ANGULAR_RADIUS_DEG = 0.2666

    val angularRadiusDeg: Double get() = ANGULAR_RADIUS_DEG

    private fun norm360(x: Double): Double = ((x % 360.0) + 360.0) % 360.0

    fun position(timeMillis: Long, latDeg: Double, lonDeg: Double): SunAzEl {
        val jd = timeMillis / 86_400_000.0 + 2_440_587.5
        val t = (jd - 2_451_545.0) / 36_525.0
        // Sun's ecliptic longitude
        val l0 = 280.46646 + 36_000.76983 * t + 0.0003032 * t * t
        val m = Math.toRadians(357.52911 + 35_999.05029 * t - 0.0001537 * t * t)
        val c = (1.914602 - 0.004817 * t - 0.000014 * t * t) * sin(m) +
            (0.019993 - 0.000101 * t) * sin(2.0 * m) + 0.000289 * sin(3.0 * m)
        val omega = Math.toRadians(125.04 - 1_934.136 * t)
        val lambda = Math.toRadians(l0 + c - 0.00569 - 0.00478 * sin(omega))
        // Obliquity of the ecliptic
        val epsilon = Math.toRadians(23.439291 - 0.0130042 * t + 0.00256 * cos(omega))
        // Right ascension and declination
        val ra = Math.toDegrees(atan2(cos(epsilon) * sin(lambda), cos(lambda)))
        val dec = asin(sin(epsilon) * sin(lambda))
        // Greenwich mean sidereal time, local hour angle
        val gmst = 280.46061837 + 360.98564736629 * (jd - 2_451_545.0) + 0.000387933 * t * t - t * t * t / 38_710_000.0
        val hourAngle = Math.toRadians(norm360(gmst + lonDeg - ra))
        val lat = Math.toRadians(latDeg)
        // Horizontal coordinates
        val sinAlt = sin(lat) * sin(dec) + cos(lat) * cos(dec) * cos(hourAngle)
        val altitude = Math.toDegrees(asin(sinAlt.coerceIn(-1.0, 1.0)))
        val azFromSouth = Math.toDegrees(atan2(sin(hourAngle), cos(hourAngle) * sin(lat) - tan(dec) * cos(lat)))
        val azimuth = norm360(azFromSouth + 180.0)
        return SunAzEl(azimuth, altitude + refractionDeg(altitude))
    }

    // Atmospheric refraction (Bennett), degrees, for the true altitude given in degrees
    private fun refractionDeg(altitude: Double): Double {
        if (altitude < -1.0) return 0.0
        val arcMinutes = 1.02 / tan(Math.toRadians(altitude + 10.3 / (altitude + 5.11)))
        return arcMinutes.coerceAtLeast(0.0) / 60.0
    }
}
