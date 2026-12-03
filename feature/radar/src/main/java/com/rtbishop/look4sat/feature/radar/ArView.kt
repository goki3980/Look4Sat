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
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.view.Surface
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.platform.LocalView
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
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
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
private val ArPanelColor = Color(0x99000000)

// Vector in camera frame: x = right, y = up, z = forward (into the scene)
private data class ArVec(val x: Float, val y: Float, val z: Float)

private fun OrbitalPos.azDeg(): Double = Math.toDegrees(azimuth.toDouble())
private fun OrbitalPos.elDeg(): Double = Math.toDegrees(elevation.toDouble())

/**
 * Converts a direction given by azimuth/elevation (degrees, measured from magnetic north)
 * to the camera frame, using the device rotation matrix (row-major 3x3, device -> world ENU).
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
    val view = LocalView.current
    val textMeasurer = rememberTextMeasurer()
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

    // --- Orientation sensor ---
    val rotationState = remember { mutableStateOf<FloatArray?>(null) }
    var sensorAccuracy by remember { mutableIntStateOf(SensorManager.SENSOR_STATUS_ACCURACY_HIGH) }
    var hasSensor by remember { mutableStateOf(true) }
    DisposableEffect(Unit) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val matrix = FloatArray(9)
        val remapped = FloatArray(9)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(matrix, event.values)
                when (view.display?.rotation ?: Surface.ROTATION_0) {
                    Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(
                        matrix, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, remapped
                    )
                    Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(
                        matrix, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, remapped
                    )
                    Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(
                        matrix, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, remapped
                    )
                    else -> matrix.copyInto(remapped)
                }
                rotationState.value = remapped.copyOf()
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
                sensorAccuracy = accuracy
            }
        }
        if (sensor != null) {
            sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
        } else {
            hasSensor = false
        }
        onDispose { sm.unregisterListener(listener) }
    }

    // --- Camera field of view and manual calibration ---
    val fov = remember { cameraFovDeg(context) ?: (68.0 to 52.0) }
    var showCalibration by rememberSaveable { mutableStateOf(false) }
    var azOffset by rememberSaveable { mutableStateOf(0f) }
    var elOffset by rememberSaveable { mutableStateOf(0f) }
    var fovScale by rememberSaveable { mutableStateOf(1f) }

    val decl = uiState.magDeclination
    val pos = uiState.orbitalPos
    val track = uiState.satTrack

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (hasPermission) ArCameraPreview(Modifier.fillMaxSize())

        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h / 2f
            drawCrosshair(cx, cy)
            val rot = rotationState.value ?: return@Canvas

            // Pixel focal length: the preview is scaled to fill the screen (center crop)
            val fLong = max(w, h) / (2f * tan(Math.toRadians(fov.first / 2.0)).toFloat())
            val fShort = min(w, h) / (2f * tan(Math.toRadians(fov.second / 2.0)).toFloat())
            val focal = max(fLong, fShort) * fovScale

            fun camOf(p: OrbitalPos): ArVec =
                toCamera(rot, p.azDeg() - decl - azOffset, p.elDeg() - elOffset)

            fun screenOf(c: ArVec): Offset? =
                if (c.z > 0.05f) Offset(cx + c.x / c.z * focal, cy - c.y / c.z * focal) else null

            // Track polyline from AOS to LOS
            var prev: Offset? = null
            for (p in track) {
                val s = screenOf(camOf(p))
                val last = prev
                if (last != null && s != null) {
                    drawLine(ArTrackColor, last, s, strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
                }
                prev = s
            }
            track.firstOrNull()?.let { p ->
                screenOf(camOf(p))?.let { drawDot(it, ArAosColor, 7.dp.toPx(), "AOS", textMeasurer) }
            }
            track.lastOrNull()?.let { p ->
                screenOf(camOf(p))?.let { drawDot(it, ArLosColor, 7.dp.toPx(), "LOS", textMeasurer) }
            }

            // Satellite marker (only while above the horizon)
            val satAbove = pos != null && pos.aboveHorizon
            if (pos != null && satAbove) {
                screenOf(camOf(pos))?.let { s ->
                    drawCircle(ArSatColor, 16.dp.toPx(), s, style = Stroke(3.dp.toPx()))
                    drawDot(s, ArSatColor, 5.dp.toPx(), uiState.currentPass?.name, textMeasurer)
                }
            }

            // Guide arrow towards the satellite (or the pass start) when it is off screen
            val target: OrbitalPos? = if (satAbove) pos else track.firstOrNull()
            if (target != null) {
                val c = camOf(target)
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
                Text(
                    text = (if (uiState.isTimeAos) "AOS " else "LOS ") + uiState.currentTime,
                    color = Color.White,
                    fontSize = 20.sp,
                    modifier = Modifier.background(ArPanelColor).padding(8.dp)
                )
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                if (!hasPermission) ArInfoText("Нужен доступ к камере")
                if (!hasSensor) ArInfoText("В телефоне нет датчика ориентации")
                if (hasSensor && sensorAccuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW) {
                    ArInfoText("Компас неточен: покрутите телефон «восьмёркой»")
                }
                if (track.isEmpty()) ArInfoText("Для этого КА нет трека")
                if (pos != null) {
                    ArInfoText("КА: Az %.0f°  El %.0f°".format(pos.azDeg(), pos.elDeg()))
                }
                ArReadout(rotationState, decl, azOffset, elOffset)
                TextButton(onClick = { showCalibration = !showCalibration }) {
                    Text(if (showCalibration) "Скрыть калибровку" else "Калибровка")
                }
                if (showCalibration) {
                    Column(modifier = Modifier.fillMaxWidth().background(ArPanelColor).padding(8.dp)) {
                        Text("Азимут: %.1f°".format(azOffset), color = Color.White)
                        Slider(value = azOffset, onValueChange = { azOffset = it }, valueRange = -30f..30f)
                        Text("Высота: %.1f°".format(elOffset), color = Color.White)
                        Slider(value = elOffset, onValueChange = { elOffset = it }, valueRange = -15f..15f)
                        Text("Масштаб поля зрения: %.2f".format(fovScale), color = Color.White)
                        Slider(value = fovScale, onValueChange = { fovScale = it }, valueRange = 0.7f..1.3f)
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

// Shows where the camera is pointing; reads the sensor state itself so only this text recomposes
@Composable
private fun ArReadout(rotation: State<FloatArray?>, decl: Float, azOffset: Float, elOffset: Float) {
    val rot = rotation.value ?: return
    val el = Math.toDegrees(asin((-rot[8]).toDouble().coerceIn(-1.0, 1.0))) + elOffset
    val az = (Math.toDegrees(atan2((-rot[2]).toDouble(), (-rot[5]).toDouble())) + decl + azOffset + 720.0) % 360.0
    ArInfoText("Камера: Az %.0f°  El %.0f°".format(az, el))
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
