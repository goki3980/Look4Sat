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

import android.content.Context
import android.content.SharedPreferences
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

const val AXIS_COUNT = 5

// The classic (original Look4Sat) radar axis: the top edge of the phone
const val CLASSIC_AXIS = 1

// Axis choices: 0 = perpendicular to the phone plane (out of the back, the camera direction),
// 1..4 = axis lying in the phone plane: top edge, then rotated by 90, 180 and 270 degrees
val AXIS_LABELS = listOf("⊥ плоскости", "в плоскости 0°", "в плоскости 90°", "в плоскости 180°", "в плоскости 270°")

// Axis vectors in the screen frame: x = right, y = up (towards the top edge), z = out of the screen
private val AXIS_VECTORS = arrayOf(
    floatArrayOf(0f, 0f, -1f),
    floatArrayOf(0f, 1f, 0f),
    floatArrayOf(1f, 0f, 0f),
    floatArrayOf(0f, -1f, 0f),
    floatArrayOf(-1f, 0f, 0f)
)

/**
 * Settings shared by the radar and the AR screen (antenna axis and AR calibration).
 * Values survive app restarts: they are kept in SharedPreferences.
 */
object PointingConfig {
    private var prefs: SharedPreferences? = null

    var axisIndex by mutableIntStateOf(0)
        private set
    var azOffset by mutableFloatStateOf(0f)
        private set
    var elOffset by mutableFloatStateOf(0f)
        private set
    var fovScale by mutableFloatStateOf(1f)
        private set
    var focusInfinity by mutableStateOf(false)
        private set
    var showRulers by mutableStateOf(true)
        private set
    var showMiniMap by mutableStateOf(true)
        private set

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("look4sat_pointing", Context.MODE_PRIVATE)
        prefs = p
        axisIndex = p.getInt("axis", 0).coerceIn(0, AXIS_COUNT - 1)
        azOffset = p.getFloat("azOffset", 0f)
        elOffset = p.getFloat("elOffset", 0f)
        fovScale = p.getFloat("fovScale", 1f)
        focusInfinity = p.getBoolean("focusInfinity", false)
        showRulers = p.getBoolean("showRulers", true)
        showMiniMap = p.getBoolean("showMiniMap", true)
    }

    fun setAxis(index: Int) {
        axisIndex = index
        prefs?.edit()?.putInt("axis", index)?.apply()
    }

    fun updateAzOffset(value: Float) {
        azOffset = value
        prefs?.edit()?.putFloat("azOffset", value)?.apply()
    }

    fun updateElOffset(value: Float) {
        elOffset = value
        prefs?.edit()?.putFloat("elOffset", value)?.apply()
    }

    fun updateFovScale(value: Float) {
        fovScale = value
        prefs?.edit()?.putFloat("fovScale", value)?.apply()
    }

    fun updateFocusInfinity(value: Boolean) {
        focusInfinity = value
        prefs?.edit()?.putBoolean("focusInfinity", value)?.apply()
    }

    fun updateShowRulers(value: Boolean) {
        showRulers = value
        prefs?.edit()?.putBoolean("showRulers", value)?.apply()
    }

    fun updateShowMiniMap(value: Boolean) {
        showMiniMap = value
        prefs?.edit()?.putBoolean("showMiniMap", value)?.apply()
    }

    fun resetCalibration() {
        updateAzOffset(0f)
        updateElOffset(0f)
        updateFovScale(1f)
    }
}

/** Direction of an axis in the world: azimuth from MAGNETIC north (deg), elevation (deg) */
class AxisPointing(val azimuth: Float, val elevation: Float, val horizontal: Float)

/**
 * Calculates where the chosen phone axis points. [rot] is the row-major 3x3 rotation matrix
 * (screen frame -> world East/North/Up) produced by [rememberRotation].
 */
fun axisPointing(rot: FloatArray, axisIndex: Int): AxisPointing {
    val v = AXIS_VECTORS[axisIndex.coerceIn(0, AXIS_COUNT - 1)]
    val e = rot[0] * v[0] + rot[1] * v[1] + rot[2] * v[2]
    val n = rot[3] * v[0] + rot[4] * v[1] + rot[5] * v[2]
    val u = rot[6] * v[0] + rot[7] * v[1] + rot[8] * v[2]
    val horizontal = sqrt(e * e + n * n)
    val length = sqrt(e * e + n * n + u * u)
    val elevation = Math.toDegrees(asin((u / length).toDouble().coerceIn(-1.0, 1.0))).toFloat()
    val azimuth = Math.toDegrees(atan2(e.toDouble(), n.toDouble())).toFloat()
    return AxisPointing(azimuth, elevation, horizontal)
}

fun normalizeDeg(value: Float): Float = ((value % 360f) + 360f) % 360f

/** Latest (smoothed) rotation matrix of the phone and the state of the orientation sensor */
class RotationHolder {
    var matrix by mutableStateOf<FloatArray?>(null)
    var accuracy by mutableIntStateOf(SensorManager.SENSOR_STATUS_ACCURACY_HIGH)
    var available by mutableStateOf(true)
}

/**
 * Listens to the rotation vector sensor while the calling composable is on screen.
 * [smoothing] is the low-pass factor (1 = no smoothing, smaller = smoother but slower).
 */
@Composable
fun rememberRotation(smoothing: Float): RotationHolder {
    val context = LocalContext.current
    val view = LocalView.current
    val holder = remember { RotationHolder() }
    DisposableEffect(smoothing) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val raw = FloatArray(9)
        val remapped = FloatArray(9)
        val smooth = FloatArray(9)
        var initialized = false
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(raw, event.values)
                when (view.display?.rotation ?: Surface.ROTATION_0) {
                    Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(
                        raw, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, remapped
                    )
                    Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(
                        raw, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, remapped
                    )
                    Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(
                        raw, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, remapped
                    )
                    else -> raw.copyInto(remapped)
                }
                if (!initialized) {
                    remapped.copyInto(smooth)
                    initialized = true
                } else {
                    for (i in 0 until 9) smooth[i] += smoothing * (remapped[i] - smooth[i])
                }
                holder.matrix = smooth.copyOf()
            }

            override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {
                holder.accuracy = accuracy
            }
        }
        if (sensor != null) {
            holder.available = true
            sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
        } else {
            holder.available = false
        }
        onDispose { sm.unregisterListener(listener) }
    }
    return holder
}

/** Button that cycles through the antenna axis choices (shared by the radar and the AR screen) */
@Composable
fun AxisButton(modifier: Modifier = Modifier) {
    TextButton(
        onClick = { PointingConfig.setAxis((PointingConfig.axisIndex + 1) % AXIS_COUNT) },
        modifier = modifier
    ) {
        Text("АС: " + AXIS_LABELS[PointingConfig.axisIndex])
    }
}
