package com.example.globe

import android.opengl.GLSurfaceView
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.model.LiveSatelliteState
import com.example.model.OrbitTrack
import com.example.ui.theme.HudGlassStrong
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun EarthGlobeView(
    liveSatellites: List<LiveSatelliteState>,
    selectedSatellite: LiveSatelliteState?,
    orbitTrack: OrbitTrack?,
    followSatellite: Boolean,
    flyToNonce: Int,
    resetViewNonce: Int,
    zoomInNonce: Int = 0,
    zoomOutNonce: Int = 0,
    onSatelliteTapped: (LiveSatelliteState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val pickRadiusPx = with(density) { 32.dp.toPx() }

    var reticleX by remember { mutableFloatStateOf(0f) }
    var reticleY by remember { mutableFloatStateOf(0f) }
    var reticleVisible by remember { mutableStateOf(false) }

    val renderer = remember {
        EarthGlobeRenderer(context) { x, y, visible ->
            reticleX = x
            reticleY = y
            reticleVisible = visible
        }
    }

    // Asynchronously upgrade textures to high-res NASA Blue Marble / Black Marble if online
    LaunchedEffect(Unit) {
        val hiRes = EarthTextureGenerator.fetchOrLoadHighResTextures(context)
        if (hiRes != null) {
            renderer.updateHighResTextures(hiRes.dayBitmap, hiRes.nightBitmap)
        }
    }

    LaunchedEffect(liveSatellites, selectedSatellite?.record?.noradId, orbitTrack, followSatellite) {
        renderer.updateLiveState(
            liveSatellites = liveSatellites,
            selectedId = selectedSatellite?.record?.noradId,
            orbitTrack = orbitTrack,
            follow = followSatellite,
        )
    }

    LaunchedEffect(flyToNonce) {
        if (flyToNonce > 0 && selectedSatellite != null) {
            renderer.flyToSatellite(selectedSatellite)
        }
    }

    LaunchedEffect(resetViewNonce) {
        if (resetViewNonce > 0) {
            renderer.resetGlobalView()
        }
    }

    LaunchedEffect(zoomInNonce) {
        if (zoomInNonce > 0) {
            renderer.zoomBy(1.32f)
        }
    }

    LaunchedEffect(zoomOutNonce) {
        if (zoomOutNonce > 0) {
            renderer.zoomBy(0.75f)
        }
    }

    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            glViewRef?.onPause()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                var downX = 0f
                var downY = 0f
                var lastX = 0f
                var lastY = 0f
                var movedDistance = 0f
                var activePointerId = MotionEvent.INVALID_POINTER_ID

                val scaleDetector = ScaleGestureDetector(
                    ctx,
                    object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        override fun onScale(detector: ScaleGestureDetector): Boolean {
                            renderer.zoomBy(detector.scaleFactor)
                            return true
                        }
                    }
                )

                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(2)
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY

                    setOnTouchListener { _, event ->
                        scaleDetector.onTouchEvent(event)
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                activePointerId = event.getPointerId(0)
                                downX = event.x
                                downY = event.y
                                lastX = event.x
                                lastY = event.y
                                movedDistance = 0f
                            }
                            MotionEvent.ACTION_MOVE -> {
                                if (!scaleDetector.isInProgress && event.pointerCount == 1) {
                                    val idx = event.findPointerIndex(activePointerId)
                                    if (idx >= 0) {
                                        val x = event.getX(idx)
                                        val y = event.getY(idx)
                                        val dx = x - lastX
                                        val dy = y - lastY
                                        movedDistance += abs(dx) + abs(dy)
                                        val sensitivity = 0.0045f * (renderer.distance / 3.1f).coerceIn(0.4f, 1.8f)
                                        renderer.rotateBy(dx * sensitivity, dy * sensitivity)
                                        lastX = x
                                        lastY = y
                                    }
                                }
                            }
                            MotionEvent.ACTION_UP -> {
                                if (movedDistance < 18f && event.pointerCount == 1) {
                                    val picked = renderer.pickSatelliteAt(downX, downY, pickRadiusPx)
                                    if (picked != null) {
                                        onSatelliteTapped(picked)
                                    }
                                }
                                activePointerId = MotionEvent.INVALID_POINTER_ID
                            }
                            MotionEvent.ACTION_POINTER_UP -> {
                                val pointerIndex = event.actionIndex
                                val pointerId = event.getPointerId(pointerIndex)
                                if (pointerId == activePointerId) {
                                    val newIndex = if (pointerIndex == 0) 1 else 0
                                    if (newIndex < event.pointerCount) {
                                        lastX = event.getX(newIndex)
                                        lastY = event.getY(newIndex)
                                        activePointerId = event.getPointerId(newIndex)
                                    }
                                }
                            }
                        }
                        true
                    }
                    glViewRef = this
                }
            }
        )

        // Pulsing Radar Reticle + Floating Callout on Selected Satellite
        if (selectedSatellite != null && reticleVisible) {
            val infiniteTransition = rememberInfiniteTransition(label = "radar_pulse")
            val pulseRadius by infiniteTransition.animateFloat(
                initialValue = 16f,
                targetValue = 38f,
                animationSpec = infiniteRepeatable(
                    animation = tween(1400, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "pulse_r",
            )
            val pulseAlpha by infiniteTransition.animateFloat(
                initialValue = 0.9f,
                targetValue = 0.0f,
                animationSpec = infiniteRepeatable(
                    animation = tween(1400, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "pulse_a",
            )
            val agencyColor = selectedSatellite.record.agency.color

            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(reticleX, reticleY)
                drawCircle(
                    color = agencyColor.copy(alpha = pulseAlpha),
                    radius = pulseRadius,
                    center = center,
                    style = Stroke(width = 2.5f),
                )
                drawCircle(
                    color = agencyColor.copy(alpha = 0.9f),
                    radius = 12f,
                    center = center,
                    style = Stroke(width = 2f),
                )
            }

            // Floating HUD Callout Pill near the satellite
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (reticleX + 24f).roundToInt(),
                            (reticleY - 38f).roundToInt().coerceAtLeast(140),
                        )
                    }
                    .background(HudGlassStrong, RoundedCornerShape(8.dp))
                    .border(1.dp, agencyColor.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Column {
                    Text(
                        text = selectedSatellite.record.objectName,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary,
                    )
                    Text(
                        text = "${selectedSatellite.record.agency.shortLabel} · ${"%.0f".format(selectedSatellite.altKm)} km",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                    )
                }
            }
        }
    }
}
