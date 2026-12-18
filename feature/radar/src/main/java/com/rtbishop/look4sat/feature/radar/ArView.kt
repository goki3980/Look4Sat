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

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rtbishop.look4sat.core.domain.predict.OrbitalPos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

private val ArTrackColor = Color(0xFFFFC107)
private val ArSatColor = Color(0xFF00E5FF)
private val ArAosColor = Color(0xFF4CAF50)
private val ArLosColor = Color(0xFFF44336)
private val ArCrossColor = Color(0xFFFFFFFF)
private val ArSunColor = Color(0xFFFFEB3B)
private val ArMoonColor = Color(0xFFCFD8DC)
private val ArPanelColor = Color(0x99000000)
private val ArRulerColor = Color(0xCCFFFFFF)

// Vector in camera frame: x = right, y = up, z = forward (into the scene)
private data class ArVec(val x: Float, val y: Float, val z: Float)

private fun OrbitalPos.azDeg(): Double = Math.toDegrees(azimuth.toDouble())
private fun OrbitalPos.elDeg(): Double = Math.toDegrees(elevation.toDouble())

/**
 * Converts a direction given by azimuth/elevation (degrees, measured from magnetic north)
 * to the camera frame, using the device rotation matrix (row-major 3x3, screen frame -> world ENU).
 * The rear camera looks along the device -Z axis.
 */
private fun toCamera(rot: FloatArray, azDeg: Double, elDeg: Double): ArVec {
    val az = Math.toRadians(azDeg)
    val el = Math.toRadians(elDeg)
    val e = cos(el) * sin(az)
    val n = cos(el) * cos(az)
    val u = sin(el)
    val x = rot[0] * e + rot[3] * n + rot[6] * u
    val y = rot[1] * e + rot[4] * n + rot[7] * u
    val z = -(rot[2] * e + rot[5] * n + rot[8] * u)
    return ArVec(x.toFloat(), y.toFloat(), z.toFloat())
}

// Field of view along the long and the short side of the camera image, degrees, and where it came from
private class ArFov(val longDeg: Double, val shortDeg: Double, val source: String)

private fun cameraFov(context: Context): ArFov? {
    return try {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_BACK
        } ?: return null
        val chars = manager.getCameraCharacteristics(id)
        // Best source: the lens calibration reported by the phone (focal length in pixels)
        val intrinsics = chars.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
        val array = chars.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
        if (intrinsics != null && intrinsics.size >= 2 && array != null && intrinsics[0] > 0f && intrinsics[1] > 0f) {
            val a = Math.toDegrees(2.0 * atan(array.width() / (2.0 * intrinsics[0])))
            val b = Math.toDegrees(2.0 * atan(array.height() / (2.0 * intrinsics[1])))
            return ArFov(max(a, b), min(a, b), "калибровка объектива")
        }
        // Fallback: physical sensor size and focal length
        val size = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.firstOrNull() ?: return null
        val longSide = max(size.width, size.height).toDouble()
        val shortSide = min(size.width, size.height).toDouble()
        val f = focal.toDouble()
        ArFov(
            Math.toDegrees(2.0 * atan(longSide / (2.0 * f))),
            Math.toDegrees(2.0 * atan(shortSide / (2.0 * f))),
            "размер матрицы и фокусное расстояние"
        )
    } catch (e: Exception) {
        null
    }
}

// Pixel focal length: the preview is scaled to fill the screen (center crop)
private fun focalPx(w: Float, h: Float, fov: ArFov, scale: Float): Float {
    val fLong = max(w, h) / (2f * tan(Math.toRadians(fov.longDeg / 2.0)).toFloat())
    val fShort = min(w, h) / (2f * tan(Math.toRadians(fov.shortDeg / 2.0)).toFloat())
    return max(fLong, fShort) * scale
}

private fun isAutoTimeOn(context: Context): Boolean = try {
    Settings.Global.getInt(context.contentResolver, Settings.Global.AUTO_TIME, 1) == 1
} catch (e: Exception) {
    true
}

// Our own Sun position when the station coordinates are known, otherwise the radar's one
private fun computeSun(state: RadarState): SunAzEl? {
    return if (state.hasStation) {
        SunCalc.position(System.currentTimeMillis(), state.stationLat, state.stationLon)
    } else {
        state.sunPosition?.let { SunAzEl(it.azimuth.toDouble(), it.elevation.toDouble()) }
    }
}

private class AlignResult(val message: String, val done: Boolean)

/**
 * Calibration on the real Sun: the user taps the centre of the Sun's disc in the camera image,
 * the tap is converted to a direction in the world and compared with the calculated Sun position.
 * The difference becomes the azimuth and elevation correction.
 */
private fun alignToSun(rot: FloatArray?, state: RadarState, tap: Offset, size: IntSize, fov: ArFov): AlignResult {
    if (rot == null) return AlignResult("Нет данных датчика ориентации", false)
    if (size.width == 0 || size.height == 0) return AlignResult("Экран ещё не готов", false)
    val sun = computeSun(state) ?: return AlignResult("Нет данных о положении Солнца", false)
    if (sun.elevation < 2.0) return AlignResult("Солнце ниже 2° над горизонтом, юстировка неточна", false)
    val w = size.width.toFloat()
    val h = size.height.toFloat()
    val focal = focalPx(w, h, fov, PointingConfig.fovScale)
    // Tapped direction in the camera frame (z forward) -> device frame (-Z forward) -> world
    val dx = (tap.x - w / 2f) / focal
    val dy = -(tap.y - h / 2f) / focal
    val dz = -1f
    val e = rot[0] * dx + rot[1] * dy + rot[2] * dz
    val n = rot[3] * dx + rot[4] * dy + rot[5] * dz
    val u = rot[6] * dx + rot[7] * dy + rot[8] * dz
    val len = sqrt(e * e + n * n + u * u)
    val measuredEl = Math.toDegrees(asin((u / len).toDouble().coerceIn(-1.0, 1.0)))
    val measuredAzMag = Math.toDegrees(atan2(e.toDouble(), n.toDouble()))
    val azOffset = ((sun.azimuth - state.magDeclination - measuredAzMag + 540.0) % 360.0) - 180.0
    val elOffset = sun.elevation - measuredEl
    PointingConfig.updateAzOffset(azOffset.toFloat())
    PointingConfig.updateElOffset(elOffset.toFloat())
    return AlignResult("Юстировка по Солнцу: Az %+.1f°, El %+.1f°".format(azOffset, elOffset), true)
}

@Composable
internal fun ArOverlay(uiState: RadarState, onClose: () -> Unit) {
    val context = LocalContext.current
    val textMeasurer = rememberTextMeasurer()
    remember { PointingConfig.init(context) }
    BackHandler(onBack = onClose)

    // --- Camera permission ---
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }
    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    // --- Orientation sensor (shared helper) and camera field of view ---
    val rotation = rememberRotation(0.3f)
    val fov = remember { cameraFov(context) ?: ArFov(68.0, 52.0, "запасное значение") }
    val autoTime = remember { isAutoTimeOn(context) }
    val hasGyro = remember {
        (context.getSystemService(Context.SENSOR_SERVICE) as SensorManager)
            .getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
    }
    var showCalibration by rememberSaveable { mutableStateOf(false) }
    var alignMode by remember { mutableStateOf(false) }
    var alignMessage by remember { mutableStateOf("") }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val latestState by rememberUpdatedState(uiState)
    // Where the camera axis points (north fixed mini radar); updated in 0.5 degree steps
    val declState = rememberUpdatedState(uiState.magDeclination)
    val miniAim by remember {
        derivedStateOf {
            rotation.matrix?.let { m ->
                val p = axisPointing(m, 0)
                val az = normalizeDeg(p.azimuth + declState.value + PointingConfig.azOffset)
                val el = p.elevation + PointingConfig.elOffset
                Pair(round(az * 2f) / 2f, round(el * 2f) / 2f)
            }
        }
    }

    val decl = uiState.magDeclination
    val topInset = WindowInsets.systemBars.asPaddingValues().calculateTopPadding()
    val showRulers = PointingConfig.showRulers
    val azOffset = PointingConfig.azOffset
    val elOffset = PointingConfig.elOffset
    val fovScale = PointingConfig.fovScale
    val pos = uiState.orbitalPos
    val track = uiState.satTrack
    val satAbove = pos != null && pos.aboveHorizon
    val target: OrbitalPos? = if (satAbove) pos else track.firstOrNull()
    val sunNow = remember(uiState.currentTime, uiState.hasStation, uiState.stationLat, uiState.stationLon) {
        computeSun(uiState)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { boxSize = it }
            .pointerInput(alignMode) {
                if (alignMode) {
                    detectTapGestures { tap ->
                        val result = alignToSun(rotation.matrix, latestState, tap, boxSize, fov)
                        alignMessage = result.message
                        if (result.done) alignMode = false
                    }
                }
            }
    ) {
        if (hasPermission) {
            key(PointingConfig.focusInfinity) {
                ArCameraPreview(Modifier.fillMaxSize(), PointingConfig.focusInfinity)
            }
        }

        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h / 2f
            drawCrosshair(cx, cy)
            val rot = rotation.matrix ?: return@Canvas

            val focal = focalPx(w, h, fov, fovScale)

            fun camOf(azDeg: Double, elDeg: Double): ArVec =
                toCamera(rot, azDeg - decl - azOffset, elDeg - elOffset)

            fun camOfPos(p: OrbitalPos): ArVec = camOf(p.azDeg(), p.elDeg())

            fun screenOf(c: ArVec): Offset? =
                if (c.z > 0.05f) Offset(cx + c.x / c.z * focal, cy - c.y / c.z * focal) else null

            // Angular rulers: azimuth along the top, elevation along the left edge
            if (showRulers) {
                val center = axisPointing(rot, 0)
                val centerAz = normalizeDeg(center.azimuth + decl + azOffset).toDouble()
                val centerEl = (center.elevation + elOffset).toDouble()
                val topY = topInset.toPx() + 72.dp.toPx()
                drawLine(ArRulerColor, Offset(0f, topY), Offset(w, topY), 1.dp.toPx())
                val startAz = (centerAz.toInt() / 5) * 5 - 70
                for (k in 0..28) {
                    val az = startAz + 5 * k
                    val s = screenOf(camOf(az.toDouble(), centerEl)) ?: continue
                    if (s.x < 0f || s.x > w) continue
                    val azN = ((az % 360) + 360) % 360
                    val major = azN % 10 == 0
                    drawLine(
                        ArRulerColor, Offset(s.x, topY), Offset(s.x, topY + if (major) 14.dp.toPx() else 7.dp.toPx()),
                        1.dp.toPx()
                    )
                    if (major) {
                        val label = when (azN) {
                            0 -> "С"
                            90 -> "В"
                            180 -> "Ю"
                            270 -> "З"
                            else -> azN.toString()
                        }
                        drawText(
                            textMeasurer, label, topLeft = Offset(s.x - 10.dp.toPx(), topY + 15.dp.toPx()),
                            style = TextStyle(color = Color.White, fontSize = 11.sp)
                        )
                    }
                }
                drawLine(ArRulerColor, Offset(0f, 0f), Offset(0f, h), 1.dp.toPx())
                for (e in -10..90 step 5) {
                    val s = screenOf(camOf(centerAz, e.toDouble())) ?: continue
                    if (s.y < 0f || s.y > h) continue
                    val major = e % 10 == 0
                    drawLine(ArRulerColor, Offset(0f, s.y), Offset(if (major) 14.dp.toPx() else 7.dp.toPx(), s.y), 1.dp.toPx())
                    if (major) {
                        drawText(
                            textMeasurer, "$e°", topLeft = Offset(17.dp.toPx(), s.y - 8.dp.toPx()),
                            style = TextStyle(color = Color.White, fontSize = 11.sp)
                        )
                    }
                }
            }

            // Sun and Moon drawn with their real angular size (about 0.5 degree) so that the ring
            // can be compared with the real disc in the camera image
            val bodyRadius = max((focal * tan(Math.toRadians(SunCalc.angularRadiusDeg))).toFloat(), 8.dp.toPx())
            sunNow?.let { sun ->
                if (sun.elevation > -1.0) {
                    screenOf(camOf(sun.azimuth, sun.elevation))
                        ?.let { drawBodyRing(it, bodyRadius, ArSunColor, "Солнце", textMeasurer) }
                }
            }
            uiState.moonPosition?.let { moon ->
                val moonEl = moon.elevation.toDouble()
                if (moonEl > -1.0) {
                    screenOf(camOf(moon.azimuth.toDouble(), moonEl))
                        ?.let { drawBodyRing(it, bodyRadius, ArMoonColor, "Луна", textMeasurer) }
                }
            }

            // Track polyline from AOS to LOS
            var prev: Offset? = null
            for (p in track) {
                val s = screenOf(camOfPos(p))
                val last = prev
                if (last != null && s != null) {
                    drawLine(ArTrackColor, last, s, strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
                }
                prev = s
            }
            track.firstOrNull()?.let { p ->
                screenOf(camOfPos(p))?.let { drawDot(it, ArAosColor, 7.dp.toPx(), "AOS", textMeasurer) }
            }
            track.lastOrNull()?.let { p ->
                screenOf(camOfPos(p))?.let { drawDot(it, ArLosColor, 7.dp.toPx(), "LOS", textMeasurer) }
            }

            // Satellite marker (only while above the horizon)
            if (pos != null && satAbove) {
                screenOf(camOfPos(pos))?.let { s ->
                    drawCircle(ArSatColor, 16.dp.toPx(), s, style = Stroke(3.dp.toPx()))
                    drawDot(s, ArSatColor, 5.dp.toPx(), uiState.currentPass?.name, textMeasurer)
                }
            }

            // Guide arrow towards the satellite (or the pass start) when it is off screen
            if (target != null) {
                val c = camOfPos(target)
                val s = screenOf(c)
                val onScreen = s != null && s.x in 0f..w && s.y in 0f..h
                if (!onScreen) drawGuideArrow(cx, cy, Offset(c.x, -c.y), min(w, h) * 0.3f)
            }

            // Small yellow arrow towards the Sun
            sunNow?.let { sun ->
                if (sun.elevation > -1.0) {
                    val c = camOf(sun.azimuth, sun.elevation)
                    drawGuideArrow(cx, cy, Offset(c.x, -c.y), min(w, h) * 0.2f, ArSunColor, 9f)
                }
            }
        }

        // Mini radar of the upper hemisphere: north is fixed at the top, the line shows the azimuth
        // of the camera axis and the cross on it shows the elevation
        val miniPos = uiState.orbitalPos
        if (PointingConfig.showMiniMap && miniPos != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.systemBars)
                    .padding(top = 118.dp, end = 8.dp)
                    .size(132.dp)
                    .background(ArPanelColor, CircleShape)
            ) {
                RadarViewCompose(
                    item = miniPos,
                    items = uiState.satTrack,
                    azimElev = 0f to 0f,
                    shouldShowSweep = false,
                    shouldUseCompass = false,
                    shouldFlipRadar = false,
                    modifier = Modifier.size(132.dp),
                    sunPosition = uiState.sunPosition,
                    moonPosition = uiState.moonPosition,
                    aimAzimElev = miniAim,
                    aimAsLine = true
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars)
                .padding(8.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Button(onClick = onClose) { Text("X") }
                Text(
                    text = (if (uiState.isTimeAos) "AOS " else "LOS ") + uiState.currentTime,
                    color = Color.White,
                    fontSize = 20.sp,
                    modifier = Modifier.background(ArPanelColor).padding(8.dp)
                )
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                if (!hasPermission) ArInfoText("Нужен доступ к камере")
                if (!rotation.available) ArInfoText("В телефоне нет датчика ориентации")
                if (rotation.available && rotation.accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW) {
                    ArInfoText("Компас неточен: покрутите телефон «восьмёркой»")
                }
                if (track.isEmpty()) ArInfoText("Для этого КА нет трека")
                if (!autoTime) {
                    ArInfoText("Автоопределение времени выключено: ошибка часов в 1 с даёт до 1° ошибки")
                }
                if (alignMode) ArInfoText("Нажмите на центр диска Солнца (лучше ближе к центру экрана)")
                if (alignMessage.isNotEmpty()) ArInfoText(alignMessage)
                sunNow?.let { sun ->
                    if (sun.elevation > -1.0) {
                        ArInfoText("Солнце: Az %.1f°  El %.1f°".format(sun.azimuth, sun.elevation))
                    }
                }
                uiState.moonPosition?.let { moon ->
                    val moonEl = moon.elevation.toDouble()
                    if (moonEl > -1.0) {
                        ArInfoText("Луна: Az %.1f°  El %.1f°".format(moon.azimuth.toDouble(), moonEl))
                    }
                }
                if (pos != null) {
                    ArInfoText("КА: Az %.0f°  El %.0f°".format(pos.azDeg(), pos.elDeg()))
                }
                ArReadout(rotation, decl, target, if (satAbove) "КА" else "AOS")
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = {
                        alignMode = !alignMode
                        if (alignMode) alignMessage = ""
                    }) {
                        Text(if (alignMode) "Отмена" else "Юстировка по Солнцу")
                    }
                    TextButton(onClick = { showCalibration = !showCalibration }) {
                        Text(if (showCalibration) "Скрыть калибровку" else "Калибровка")
                    }
                }
                if (showCalibration) {
                    Column(modifier = Modifier.fillMaxWidth().background(ArPanelColor).padding(8.dp)) {
                        OffsetRow("Азимут:", azOffset) { PointingConfig.updateAzOffset(it) }
                        OffsetRow("Высота:", elOffset) { PointingConfig.updateElOffset(it) }
                        Text("Масштаб поля зрения: %.2f".format(fovScale), color = Color.White)
                        Slider(
                            value = fovScale,
                            onValueChange = { PointingConfig.updateFovScale(it) },
                            valueRange = 0.7f..1.3f
                        )
                        Text(
                            "Поле зрения: %.1f° × %.1f° (%s)".format(fov.longDeg, fov.shortDeg, fov.source),
                            color = Color.White
                        )
                        Text("Гироскоп: " + if (hasGyro) "есть" else "нет", color = Color.White)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { PointingConfig.updateFocusInfinity(!PointingConfig.focusInfinity) }) {
                                Text("Фокус: " + if (PointingConfig.focusInfinity) "∞" else "авто")
                            }
                            TextButton(onClick = { PointingConfig.updateShowRulers(!PointingConfig.showRulers) }) {
                                Text("Линейки: " + if (PointingConfig.showRulers) "вкл" else "выкл")
                            }
                            TextButton(onClick = { PointingConfig.updateShowMiniMap(!PointingConfig.showMiniMap) }) {
                                Text("Мини-радар: " + if (PointingConfig.showMiniMap) "вкл" else "выкл")
                            }
                        }
                        TextButton(onClick = { PointingConfig.resetCalibration() }) { Text("Сбросить") }
                    }
                }
            }
        }
    }
}

@Composable
private fun OffsetRow(label: String, value: Float, onChange: (Float) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("$label %.1f°".format(value), color = Color.White, modifier = Modifier.weight(1f))
        for (d in listOf(-1f, -0.1f, 0.1f, 1f)) {
            TextButton(onClick = { onChange(round((value + d) * 10f) / 10f) }) {
                Text(if (d > 0f) "+$d" else "$d")
            }
        }
    }
}

@Composable
private fun ArInfoText(text: String) {
    Text(
        text = text,
        color = Color.White,
        fontSize = 14.sp,
        modifier = Modifier.background(ArPanelColor).padding(horizontal = 8.dp, vertical = 2.dp)
    )
}

// Shows where the camera and the antenna axis point; reads the sensor state itself
// so only these lines recompose on every sensor update
@Composable
private fun ArReadout(rotation: RotationHolder, decl: Float, target: OrbitalPos?, targetLabel: String) {
    val rot = rotation.matrix ?: return
    val azOffset = PointingConfig.azOffset
    val elOffset = PointingConfig.elOffset
    val camera = axisPointing(rot, 0)
    val camAz = normalizeDeg(camera.azimuth + decl + azOffset)
    val camEl = camera.elevation + elOffset
    ArInfoText("Камера: Az %.0f°  El %.0f°".format(camAz, camEl))
    if (target != null) {
        val dAz = ((target.azDeg() - camAz + 540.0) % 360.0) - 180.0
        val dEl = target.elDeg() - camEl
        ArInfoText("Прицел → %s: ΔAz %+.0f°  ΔEl %+.0f°".format(targetLabel, dAz, dEl))
    }
}

// Preview with stabilization switched off so that the image does not drift relative to the sensors;
// the focus is automatic by default and can be fixed at infinity (constant field of view)
private fun buildFixedPreview(focusInfinity: Boolean): Preview {
    val builder = Preview.Builder()
    val extender = Camera2Interop.Extender(builder)
    if (focusInfinity) {
        extender.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
        extender.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, 0f)
    }
    extender
        .setCaptureRequestOption(
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
            CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
        )
        .setCaptureRequestOption(
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
            CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
        )
    return builder.build()
}

@Composable
private fun ArCameraPreview(modifier: Modifier, focusInfinity: Boolean) {
    val lifecycleOwner = LocalLifecycleOwner.current
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val previewView = PreviewView(ctx).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }
            val providerFuture = ProcessCameraProvider.getInstance(ctx)
            providerFuture.addListener({
                try {
                    val provider = providerFuture.get()
                    val preview = buildFixedPreview(focusInfinity)
                    preview.setSurfaceProvider(previewView.surfaceProvider)
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview)
                } catch (e: Exception) {
                    // Camera unavailable: the overlay is still drawn over a black background
                }
            }, ContextCompat.getMainExecutor(ctx))
            previewView
        }
    )
}

private fun DrawScope.drawCrosshair(cx: Float, cy: Float) {
    val r = 28.dp.toPx()
    val gap = 8.dp.toPx()
    val sw = 2.dp.toPx()
    val center = Offset(cx, cy)
    drawCircle(ArCrossColor, radius = r, center = center, style = Stroke(sw))
    drawLine(ArCrossColor, Offset(cx - r - gap * 2, cy), Offset(cx - gap, cy), sw)
    drawLine(ArCrossColor, Offset(cx + gap, cy), Offset(cx + r + gap * 2, cy), sw)
    drawLine(ArCrossColor, Offset(cx, cy - r - gap * 2), Offset(cx, cy - gap), sw)
    drawLine(ArCrossColor, Offset(cx, cy + gap), Offset(cx, cy + r + gap * 2), sw)
    drawCircle(ArCrossColor, radius = 2.dp.toPx(), center = center)
}

private fun DrawScope.drawDot(
    center: Offset, color: Color, radius: Float, label: String?, textMeasurer: TextMeasurer
) {
    drawCircle(Color.Black.copy(alpha = 0.6f), radius + 2.dp.toPx(), center)
    drawCircle(color, radius, center)
    if (label != null) {
        drawText(
            textMeasurer,
            label,
            topLeft = Offset(center.x + radius + 6.dp.toPx(), center.y - 9.dp.toPx()),
            style = TextStyle(color = Color.White, fontSize = 13.sp)
        )
    }
}

// Sun or Moon: ring of the real angular size with a small cross in the centre
private fun DrawScope.drawBodyRing(
    center: Offset, radius: Float, color: Color, label: String, textMeasurer: TextMeasurer
) {
    drawCircle(color, radius, center, style = Stroke(2.dp.toPx()))
    val c = 5.dp.toPx()
    drawLine(color, Offset(center.x - c, center.y), Offset(center.x + c, center.y), 1.5.dp.toPx())
    drawLine(color, Offset(center.x, center.y - c), Offset(center.x, center.y + c), 1.5.dp.toPx())
    drawText(
        textMeasurer,
        label,
        topLeft = Offset(center.x + radius + 6.dp.toPx(), center.y - 9.dp.toPx()),
        style = TextStyle(color = Color.White, fontSize = 13.sp)
    )
}

private fun DrawScope.drawGuideArrow(
    cx: Float, cy: Float, dir: Offset, radius: Float, color: Color = ArSatColor, sizeDp: Float = 18f
) {
    val len = sqrt(dir.x * dir.x + dir.y * dir.y)
    val ux = if (len < 1e-4f) 1f else dir.x / len
    val uy = if (len < 1e-4f) 0f else dir.y / len
    val s = sizeDp.dp.toPx()
    val tip = Offset(cx + ux * radius, cy + uy * radius)
    val base = Offset(tip.x - ux * s * 1.6f, tip.y - uy * s * 1.6f)
    val left = Offset(base.x - uy * s, base.y + ux * s)
    val right = Offset(base.x + uy * s, base.y - ux * s)
    val path = Path().apply {
        moveTo(tip.x, tip.y)
        lineTo(left.x, left.y)
        lineTo(right.x, right.y)
        close()
    }
    drawPath(path, color)
}
