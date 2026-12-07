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
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rtbishop.look4sat.core.domain.predict.OrbitalPos
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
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

// Returns (field of view along the long sensor side, along the short side) in degrees
private fun cameraFovDeg(context: Context): Pair<Double, Double>? {
    return try {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_BACK
        } ?: return null
        val chars = manager.getCameraCharacteristics(id)
        val size = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.firstOrNull() ?: return null
        val longSide = max(size.width, size.height).toDouble()
        val shortSide = min(size.width, size.height).toDouble()
        val f = focal.toDouble()
        Math.toDegrees(2.0 * atan(longSide / (2.0 * f))) to Math.toDegrees(2.0 * atan(shortSide / (2.0 * f)))
    } catch (e: Exception) {
        null
    }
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
    val fov = remember { cameraFovDeg(context) ?: (68.0 to 52.0) }
    var showCalibration by rememberSaveable { mutableStateOf(false) }

    val decl = uiState.magDeclination
    val azOffset = PointingConfig.azOffset
    val elOffset = PointingConfig.elOffset
    val fovScale = PointingConfig.fovScale
    val pos = uiState.orbitalPos
    val track = uiState.satTrack
    val satAbove = pos != null && pos.aboveHorizon
    val target: OrbitalPos? = if (satAbove) pos else track.firstOrNull()

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (hasPermission) ArCameraPreview(Modifier.fillMaxSize())

        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h / 2f
            drawCrosshair(cx, cy)
            val rot = rotation.matrix ?: return@Canvas

            // Pixel focal length: the preview is scaled to fill the screen (center crop)
            val fLong = max(w, h) / (2f * tan(Math.toRadians(fov.first / 2.0)).toFloat())
            val fShort = min(w, h) / (2f * tan(Math.toRadians(fov.second / 2.0)).toFloat())
            val focal = max(fLong, fShort) * fovScale

            fun camOf(azDeg: Double, elDeg: Double): ArVec =
                toCamera(rot, azDeg - decl - azOffset, elDeg - elOffset)

            fun camOfPos(p: OrbitalPos): ArVec = camOf(p.azDeg(), p.elDeg())

            fun screenOf(c: ArVec): Offset? =
                if (c.z > 0.05f) Offset(cx + c.x / c.z * focal, cy - c.y / c.z * focal) else null

            // Sun and Moon: handy for checking that the AR view matches the real sky
            uiState.sunPosition?.let { sun ->
                val sunEl = sun.elevation.toDouble()
                if (sunEl > -1.0) {
                    screenOf(camOf(sun.azimuth.toDouble(), sunEl))
                        ?.let { drawBody(it, ArSunColor, "Солнце", true, textMeasurer) }
                }
            }
            uiState.moonPosition?.let { moon ->
                val moonEl = moon.elevation.toDouble()
                if (moonEl > -1.0) {
                    screenOf(camOf(moon.azimuth.toDouble(), moonEl))
                        ?.let { drawBody(it, ArMoonColor, "Луна", false, textMeasurer) }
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
                Box(modifier = Modifier.background(ArPanelColor)) { AxisButton() }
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
                uiState.sunPosition?.let { sun ->
                    val sunEl = sun.elevation.toDouble()
                    if (sunEl > -1.0) {
                        ArInfoText("Солнце: Az %.0f°  El %.0f°".format(sun.azimuth.toDouble(), sunEl))
                    }
                }
                if (pos != null) {
                    ArInfoText("КА: Az %.0f°  El %.0f°".format(pos.azDeg(), pos.elDeg()))
                }
                ArReadout(rotation, decl, target, if (satAbove) "КА" else "AOS")
                TextButton(onClick = { showCalibration = !showCalibration }) {
                    Text(if (showCalibration) "Скрыть калибровку" else "Калибровка")
                }
                if (showCalibration) {
                    Column(modifier = Modifier.fillMaxWidth().background(ArPanelColor).padding(8.dp)) {
                        Text("Азимут: %.1f°".format(azOffset), color = Color.White)
                        Slider(
                            value = azOffset,
                            onValueChange = { PointingConfig.setAzOffset(it) },
                            valueRange = -30f..30f
                        )
                        Text("Высота: %.1f°".format(elOffset), color = Color.White)
                        Slider(
                            value = elOffset,
                            onValueChange = { PointingConfig.setElOffset(it) },
                            valueRange = -15f..15f
                        )
                        Text("Масштаб поля зрения: %.2f".format(fovScale), color = Color.White)
                        Slider(
                            value = fovScale,
                            onValueChange = { PointingConfig.setFovScale(it) },
                            valueRange = 0.7f..1.3f
                        )
                        TextButton(onClick = { PointingConfig.resetCalibration() }) { Text("Сбросить") }
                    }
                }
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
    val axis = PointingConfig.axisIndex
    val antenna = axisPointing(rot, axis)
    val acAz = normalizeDeg(antenna.azimuth + decl + azOffset)
    val acEl = antenna.elevation + elOffset
    if (axis != 0) {
        ArInfoText("АС (${AXIS_LABELS[axis]}): Az %.0f°  El %.0f°".format(acAz, acEl))
    }
    if (target != null) {
        val dAz = ((target.azDeg() - acAz + 540.0) % 360.0) - 180.0
        val dEl = target.elDeg() - acEl
        ArInfoText("АС → %s: ΔAz %+.0f°  ΔEl %+.0f°".format(targetLabel, dAz, dEl))
    }
}

@Composable
private fun ArCameraPreview(modifier: Modifier) {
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
                    val preview = Preview.Builder().build()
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

// Sun (with rays) or Moon marker
private fun DrawScope.drawBody(
    center: Offset, color: Color, label: String, rays: Boolean, textMeasurer: TextMeasurer
) {
    val r = 11.dp.toPx()
    if (rays) {
        for (i in 0 until 8) {
            val a = i * Math.PI / 4.0
            val dx = cos(a).toFloat()
            val dy = sin(a).toFloat()
            val from = Offset(center.x + dx * (r + 4.dp.toPx()), center.y + dy * (r + 4.dp.toPx()))
            val to = Offset(center.x + dx * (r + 12.dp.toPx()), center.y + dy * (r + 12.dp.toPx()))
            drawLine(color, from, to, 2.dp.toPx())
        }
    }
    drawCircle(color, r, center)
    drawText(
        textMeasurer,
        label,
        topLeft = Offset(center.x + r + 16.dp.toPx(), center.y - 9.dp.toPx()),
        style = TextStyle(color = Color.White, fontSize = 13.sp)
    )
}

private fun DrawScope.drawGuideArrow(cx: Float, cy: Float, dir: Offset, radius: Float) {
    val len = sqrt(dir.x * dir.x + dir.y * dir.y)
    val ux = if (len < 1e-4f) 1f else dir.x / len
    val uy = if (len < 1e-4f) 0f else dir.y / len
    val s = 18.dp.toPx()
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
    drawPath(path, ArSatColor)
}
