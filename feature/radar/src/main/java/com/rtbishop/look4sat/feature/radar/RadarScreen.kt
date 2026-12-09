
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
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rtbishop.look4sat.core.domain.predict.OrbitalPos
import com.rtbishop.look4sat.core.domain.repository.IContainerProvider
import com.rtbishop.look4sat.core.domain.utility.DopplerFrequencyCalculator
import com.rtbishop.look4sat.core.domain.utility.toDegrees
import com.rtbishop.look4sat.core.presentation.EmptyListCard
import com.rtbishop.look4sat.core.presentation.IconCard
import com.rtbishop.look4sat.core.presentation.NextPassRow
import com.rtbishop.look4sat.core.presentation.R
import com.rtbishop.look4sat.core.presentation.TimerRow
import com.rtbishop.look4sat.core.presentation.TopBar
import com.rtbishop.look4sat.core.presentation.formatFrequency
import com.rtbishop.look4sat.core.presentation.getDefaultPass
import com.rtbishop.look4sat.core.presentation.isVerticalLayout
import com.rtbishop.look4sat.core.presentation.layoutPadding
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Button
import androidx.compose.ui.text.font.FontWeight
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import kotlin.math.min
import kotlin.math.round

@Composable
fun RadarDestination(navigateUp: () -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as IContainerProvider).getMainContainer()
    val viewModel: RadarViewModel = viewModel(factory = RadarViewModel.factory(container))
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // Sync actual permission state on every recomposition so it survives screen re-entry
    val hasPermission = ContextCompat.checkSelfPermission(
        context, Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED
    LaunchedEffect(hasPermission) {
        viewModel.onAction(RadarAction.SstvPermissionResult(hasPermission))
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> viewModel.onAction(RadarAction.SstvPermissionResult(granted)) }
    val saveImage = {
        viewModel.onAction(
            RadarAction.SstvSaveImage(
                context.getString(R.string.sstv_image_saved),
                context.getString(R.string.sstv_image_save_failed)
            )
        )
    }
    val storagePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            saveImage()
        } else {
            viewModel.onAction(
                RadarAction.ShowToast(context.getString(R.string.sstv_storage_permission_denied))
            )
        }
    }
    var showAr by rememberSaveable { mutableStateOf(false) }
    if (showAr) {
        ArOverlay(uiState = uiState, onClose = { showAr = false })
        return
    }
    RadarScreen(
        uiState, viewModel.timeNow, viewModel::onAction, navigateUp,
        requestMicPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
        requestSaveImage = {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            } else {
                saveImage()
            }
        },
        openAr = { showAr = true}
    )
}

@Composable
private fun RadarScreen(
    uiState: RadarState,
    timeNow: StateFlow<Long>,
    onAction: (RadarAction) -> Unit,
    navigateUp: () -> Unit,
    requestMicPermission: () -> Unit,
    requestSaveImage: () -> Unit,
    openAr: () -> Unit
) {
    val upcomingPass = uiState.currentPass ?: getDefaultPass()
    val addToCalendar: () -> Unit = {
        uiState.currentPass?.let { onAction(RadarAction.AddToCalendar(it.name, it.aosTime, it.losTime)) }
    }
    Column(
        modifier = Modifier
            .layoutPadding()
            .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
            .keepScreenOn(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val isVertical = isVerticalLayout()
        if (isVertical) {
            TopBar {
                IconCard(action = navigateUp, resId = R.drawable.ic_back)
                TimerRow(timeString = uiState.currentTime, isTimeAos = uiState.isTimeAos)
                IconCard(action = addToCalendar, resId = R.drawable.ic_calendar)
                ThreeDButton(openAr)
            }
            TopBar { NextPassRow(pass = upcomingPass, timeNow = timeNow) }
            uiState.currentPass?.let { if (!it.isDeepSpace) AosLosRow(it.aosTime, it.losTime) }
        } else {
            TopBar {
                IconCard(action = navigateUp, resId = R.drawable.ic_back)
                TimerRow(timeString = uiState.currentTime, isTimeAos = uiState.isTimeAos)
                NextPassRow(pass = upcomingPass, timeNow = timeNow, modifier = Modifier.weight(1f))
                IconCard(action = addToCalendar, resId = R.drawable.ic_calendar)
                ThreeDButton(openAr)
            }
        }
        if (!isVertical) {
            uiState.currentPass?.let { if (!it.isDeepSpace) AosLosRow(it.aosTime, it.losTime) }
        }
        RadarCard(uiState, Modifier.weight(1f))
    }
}

// Big, easy to hit button that opens the 3D (augmented reality) view
@Composable
private fun ThreeDButton(onClick: () -> Unit) {
    Button(onClick = onClick, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)) {
        Text("3D", fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

// Start and end of the radio visibility zone (AOS - LOS) of the selected pass
@Composable
private fun AosLosRow(aosTime: Long, losTime: Long) {
    val today = remember { Calendar.getInstance() }
    fun format(time: Long): String {
        val date = Calendar.getInstance().apply { timeInMillis = time }
        val sameDay = date.get(Calendar.YEAR) == today.get(Calendar.YEAR) &&
            date.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR)
        val pattern = if (sameDay) "HH:mm:ss" else "dd.MM HH:mm:ss"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(time))
    }
    val minutes = (losTime - aosTime) / 60_000L
    val seconds = ((losTime - aosTime) / 1000L) % 60L
    Text(
        text = "ЗРВ: ${format(aosTime)} – ${format(losTime)}  (${minutes} мин ${seconds} с)",
        fontSize = 14.sp,
        modifier = Modifier.padding(horizontal = 8.dp)
    )
}

@Composable
private fun RadarCard(uiState: RadarState, modifier: Modifier = Modifier) {
    val satellitePos = uiState.orbitalPos
    val shouldAnimateBorder = satellitePos?.aboveHorizon == true && satellitePos.eclipsed
    // Always call these composables unconditionally — conditional composable calls violate
    // Compose's slot-table stability rules and can crash or produce incorrect state
    val infiniteTransition = rememberInfiniteTransition(label = "eclipsedBorder")
    val borderAlpha by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 0.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000, delayMillis = 25, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "eclipsedBorderAlpha"
    )
    val borderModifier = if (shouldAnimateBorder) {
        Modifier.border(
            width = 0.5.dp,
            color = MaterialTheme.colorScheme.primary.copy(alpha = borderAlpha),
            shape = MaterialTheme.shapes.medium
        )
    } else Modifier

    // Antenna axis direction (shared settings with the AR screen)
    val context = LocalContext.current
    remember { PointingConfig.init(context) }
    val rotation = rememberRotation(0.15f)
    val declination = rememberUpdatedState(uiState.magDeclination)
    val lastAzimuth = remember { floatArrayOf(0f) }
    val aim by remember {
        derivedStateOf {
            val matrix = rotation.matrix
            if (matrix == null) {
                null
            } else {
                val pointing = axisPointing(matrix, CLASSIC_AXIS)
                // Keep the last azimuth while the axis points almost straight up or down
                if (pointing.horizontal > 0.05f) lastAzimuth[0] = pointing.azimuth
                val azimuth = normalizeDeg(lastAzimuth[0] + declination.value + PointingConfig.azOffset)
                val elevation = pointing.elevation + PointingConfig.elOffset
                Pair(round(azimuth * 5f) / 5f, round(elevation * 5f) / 5f)
            }
        }
    }

    // Zoom (pinch) and pan (drag) of the radar, double tap resets
    var zoom by rememberSaveable { mutableStateOf(1f) }
    var panX by rememberSaveable { mutableStateOf(0f) }
    var panY by rememberSaveable { mutableStateOf(0f) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    ElevatedCard(modifier = modifier.then(borderModifier)) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { boxSize = it }
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = {
                        zoom = 1f
                        panX = 0f
                        panY = 0f
                    })
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, gestureZoom, _ ->
                        val newZoom = (zoom * gestureZoom).coerceIn(1f, 5f)
                        val side = min(boxSize.width, boxSize.height).toFloat()
                        val maxPan = (newZoom - 1f) * side / 2f
                        zoom = newZoom
                        panX = (panX + pan.x).coerceIn(-maxPan, maxPan)
                        panY = (panY + pan.y).coerceIn(-maxPan, maxPan)
                    }
                }
        ) {
            val position = uiState.orbitalPos
            if (position == null) {
                ElevatedCard(modifier = Modifier.fillMaxSize()) {
                    EmptyListCard(message = "")
                }
            } else {
                RadarViewCompose(
                    item = position,
                    items = uiState.satTrack,
                    azimElev = uiState.orientationValues,
                    shouldShowSweep = uiState.shouldShowSweep,
                    shouldUseCompass = uiState.shouldUseCompass,
                    shouldFlipRadar = uiState.shouldFlipRadar,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .graphicsLayer {
                            scaleX = zoom
                            scaleY = zoom
                            translationX = panX
                            translationY = panY
                        },
                    sunPosition = uiState.sunPosition,
                    moonPosition = uiState.moonPosition,
                    aimAzimElev = aim,
                )
                PositionOverlay(position)
                aim?.let { AimReadout(it, position, Modifier.align(Alignment.BottomCenter)) }
                if (zoom > 1.02f) {
                    Text(
                        text = "×%.1f".format(zoom),
                        fontSize = 12.sp,
                        modifier = Modifier.align(Alignment.CenterEnd).padding(end = 6.dp)
                    )
                }
            }
        }
    }
}

// Where the antenna axis points now and how far it is from the satellite
@Composable
private fun AimReadout(aim: Pair<Float, Float>, position: OrbitalPos, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("АС  Az %.0f°  El %.0f°".format(aim.first, aim.second), fontSize = 12.sp)
        if (position.elevation > 0) {
            val dAz = ((position.azimuth.toDegrees() - aim.first + 540.0) % 360.0) - 180.0
            val dEl = position.elevation.toDegrees() - aim.second
            Text("Δ до КА  Az %+.0f°  El %+.0f°".format(dAz, dEl), fontSize = 12.sp)
        }
    }
}

@Composable
private fun PositionOverlay(position: OrbitalPos) {
    Column(
        verticalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 6.dp, vertical = 4.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            RadarLabel(
                value = stringResource(R.string.radar_az_value, position.azimuth.toDegrees()),
                label = stringResource(R.string.radar_az_text),
                alignment = Alignment.Start,
                labelFirst = false
            )
            RadarLabel(
                value = stringResource(R.string.radar_az_value, position.elevation.toDegrees()),
                label = stringResource(R.string.radar_el_text),
                alignment = Alignment.End,
                labelFirst = false
            )
        }
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            RadarLabel(
                value = stringResource(R.string.radar_alt_value, position.altitude),
                label = stringResource(R.string.radar_alt_text),
                alignment = Alignment.Start,
                labelFirst = true
            )
            RadarLabel(
                value = stringResource(R.string.radar_alt_value, position.distance),
                label = stringResource(R.string.radar_dist_text),
                alignment = Alignment.End,
                labelFirst = true
            )
        }
    }
}

@Composable
private fun RadarLabel(
    value: String,
    label: String,
    alignment: Alignment.Horizontal,
    labelFirst: Boolean
) {
    Column(horizontalAlignment = alignment) {
        if (labelFirst) {
            Text(text = label, fontSize = 15.sp)
            Text(text = value, fontSize = 18.sp)
        } else {
            Text(text = value, fontSize = 18.sp)
            Text(text = label, fontSize = 15.sp)
        }
    }
}
