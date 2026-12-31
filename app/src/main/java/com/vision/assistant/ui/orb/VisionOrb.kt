package com.vision.assistant.ui.orb

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

private val hudPalette = listOf(
    Color(0xFF00E5FF), // Cyber Cyan
    Color(0xFF00E676), // Emerald Green
    Color(0xFFAEEA00), // Lime
    Color(0xFFFFB300), // Mystic Gold
    Color(0xFFF06292)  // Cosmic Pink
)

/**
 * Computes the smoothly cycling HUD accent color (no mode-name text).
 */
fun hudAccentColor(elapsedTime: Float): Color {
    val cycleSeconds = 4.5f
    val pos = (elapsedTime / cycleSeconds) % hudPalette.size
    val idx = pos.toInt() % hudPalette.size
    val nextIdx = (idx + 1) % hudPalette.size
    val frac = pos - pos.toInt()
    return lerp(hudPalette[idx], hudPalette[nextIdx], frac)
}

/**
 * Multi-color animated HUD Reactor Orb matching the user's screenshot & 3s video.
 */
@Composable
fun VisionOrb(
    state: OrbState,
    audioLevel: Float,
    pulseEnabled: Boolean = true,
    size: Dp = 270.dp,
    accentOverride: Color? = null,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val currentState by rememberUpdatedState(state)
    val currentAudio by rememberUpdatedState(audioLevel.coerceIn(0f, 1f))
    val currentPulse by rememberUpdatedState(pulseEnabled)

    var rotOuter by remember { mutableFloatStateOf(0f) }
    var rotMid by remember { mutableFloatStateOf(0f) }
    var rotInner by remember { mutableFloatStateOf(0f) }
    var smoothedAudio by remember { mutableFloatStateOf(0f) }
    var scale by remember { mutableFloatStateOf(1f) }
    var elapsedTime by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        var lastNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                if (lastNanos == 0L) {
                    lastNanos = frameNanos
                    return@withFrameNanos
                }
                val dt = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastNanos = frameNanos
                elapsedTime += dt

                val audioDamp = 1f - exp(-14f * dt)
                smoothedAudio += (currentAudio - smoothedAudio) * audioDamp

                val activePulse = if (currentPulse) 1f else 0f
                val speedMult: Float
                val targetScale: Float

                when (currentState) {
                    OrbState.STANDBY -> {
                        val breath = sin(elapsedTime * 1.8f) * 0.03f * activePulse
                        speedMult = 1f
                        targetScale = 1f + breath
                    }
                    OrbState.LISTENING -> {
                        speedMult = 1.9f + smoothedAudio * 1.2f
                        targetScale = 1.03f + smoothedAudio * 0.14f * activePulse
                    }
                    OrbState.THINKING -> {
                        speedMult = 3.2f
                        targetScale = 0.96f + sin(elapsedTime * 5f) * 0.03f * activePulse
                    }
                    OrbState.SPEAKING -> {
                        speedMult = 2.4f + smoothedAudio * 1.5f
                        targetScale = 1.04f + smoothedAudio * 0.18f * activePulse
                    }
                }

                val paramDamp = 1f - exp(-8f * dt)
                scale += (targetScale - scale) * paramDamp

                rotOuter = (rotOuter + 24f * speedMult * dt) % 360f
                rotMid = (rotMid - 42f * speedMult * dt) % 360f
                rotInner = (rotInner + 68f * speedMult * dt) % 360f
            }
        }
    }

    val tapModifier = if (onClick != null) {
        Modifier.pointerInput(onClick) {
            detectTapGestures(onTap = { onClick() })
        }
    } else {
        Modifier
    }

    val accent = accentOverride ?: hudAccentColor(elapsedTime)
    val secondary = lerp(accent, Color(0xFFFFD54F), 0.35f)

    Canvas(
        modifier = modifier
            .size(size)
            .then(tapModifier)
    ) {
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val baseR = (this.size.minDimension * 0.44f) * scale
        val strokeThin = this.size.minDimension * 0.008f
        val strokeMed = this.size.minDimension * 0.014f

        // 1. Soft radial core glow
        val glowR = baseR * (0.68f + smoothedAudio * 0.25f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    accent.copy(alpha = 0.55f),
                    accent.copy(alpha = 0.18f),
                    Color.Transparent
                ),
                center = Offset(cx, cy),
                radius = glowR
            ),
            radius = glowR,
            center = Offset(cx, cy)
        )

        // 2. Outer arc segments
        rotate(degrees = rotOuter, pivot = Offset(cx, cy)) {
            val r = baseR * 0.96f
            val topLeft = Offset(cx - r, cy - r)
            val arcSize = Size(r * 2f, r * 2f)
            for (i in 0 until 4) {
                drawArc(
                    color = accent.copy(alpha = 0.78f),
                    startAngle = i * 90f + 12f,
                    sweepAngle = 58f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeMed, cap = StrokeCap.Round)
                )
            }
        }

        // 3. Secondary dotted/segmented ring
        rotate(degrees = rotMid, pivot = Offset(cx, cy)) {
            val r = baseR * 0.80f
            val topLeft = Offset(cx - r, cy - r)
            val arcSize = Size(r * 2f, r * 2f)
            for (i in 0 until 6) {
                drawArc(
                    color = secondary.copy(alpha = 0.82f),
                    startAngle = i * 60f + 10f,
                    sweepAngle = 32f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeThin * 1.4f, cap = StrokeCap.Round)
                )
            }

            // Radial tick marks
            val tickCount = 36
            for (i in 0 until tickCount) {
                val rad = (i * (360.0 / tickCount)) * PI / 180.0
                val innerR = baseR * 0.65f
                val outerR = if (i % 3 == 0) baseR * 0.74f else baseR * 0.70f
                val start = Offset(
                    cx + (cos(rad) * innerR).toFloat(),
                    cy + (sin(rad) * innerR).toFloat()
                )
                val end = Offset(
                    cx + (cos(rad) * outerR).toFloat(),
                    cy + (sin(rad) * outerR).toFloat()
                )
                drawLine(
                    color = accent.copy(alpha = if (i % 3 == 0) 0.9f else 0.45f),
                    start = start,
                    end = end,
                    strokeWidth = if (i % 3 == 0) strokeThin * 1.2f else strokeThin * 0.7f,
                    cap = StrokeCap.Round
                )
            }
        }

        // 4. Inner rotating ring
        rotate(degrees = rotInner, pivot = Offset(cx, cy)) {
            val r = baseR * 0.56f
            val topLeft = Offset(cx - r, cy - r)
            val arcSize = Size(r * 2f, r * 2f)
            drawCircle(
                color = accent.copy(alpha = 0.42f),
                radius = r,
                center = Offset(cx, cy),
                style = Stroke(width = strokeThin)
            )
            for (i in 0 until 3) {
                drawArc(
                    color = Color.White.copy(alpha = 0.85f),
                    startAngle = i * 120f,
                    sweepAngle = 45f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeMed * 0.9f, cap = StrokeCap.Round)
                )
            }
        }

        // 4b. Smooth radar sweep arc
        rotate(degrees = rotOuter * 1.6f, pivot = Offset(cx, cy)) {
            val sweepR = baseR * 0.88f
            val sweepTopLeft = Offset(cx - sweepR, cy - sweepR)
            val sweepSize = Size(sweepR * 2f, sweepR * 2f)
            drawArc(
                color = accent.copy(alpha = 0.22f),
                startAngle = 0f,
                sweepAngle = 55f,
                useCenter = true,
                topLeft = sweepTopLeft,
                size = sweepSize
            )
            drawArc(
                color = Color.White.copy(alpha = 0.55f),
                startAngle = 52f,
                sweepAngle = 3f,
                useCenter = false,
                topLeft = sweepTopLeft,
                size = sweepSize,
                style = Stroke(width = strokeMed * 0.7f, cap = StrokeCap.Round)
            )
        }

        // 4c. Pulsing concentric energy wave ring
        val waveProgress = ((rotOuter / 120f) % 1f + 1f) % 1f
        val waveR = baseR * (0.36f + waveProgress * 0.62f)
        drawCircle(
            color = accent.copy(alpha = (1f - waveProgress) * 0.38f),
            radius = waveR,
            center = Offset(cx, cy),
            style = Stroke(width = strokeThin * 1.2f)
        )

        // 4d. Orbiting energy particles
        val particleCount = 8
        for (i in 0 until particleCount) {
            val orbitR = baseR * (if (i % 2 == 0) 0.94f else 0.76f)
            val speed = if (i % 2 == 0) 1.3f else -1.8f
            val angleDeg = i * (360f / particleCount) + rotOuter * speed
            val rad = angleDeg * PI / 180.0
            val px = cx + (cos(rad) * orbitR).toFloat()
            val py = cy + (sin(rad) * orbitR).toFloat()
            val pColor = if (i % 2 == 0) Color.White.copy(alpha = 0.9f) else secondary.copy(alpha = 0.9f)
            drawCircle(
                color = pColor,
                radius = strokeMed * (if (i % 2 == 0) 0.9f else 0.7f),
                center = Offset(px, py)
            )
        }

        // 4e. Cardinal HUD targeting ticks
        val bracketIn = baseR * 0.96f
        val bracketOut = baseR * 1.04f
        for (i in 0 until 4) {
            val rad = (i * 90.0) * PI / 180.0
            drawLine(
                color = accent.copy(alpha = 0.78f),
                start = Offset(cx + (cos(rad) * bracketIn).toFloat(), cy + (sin(rad) * bracketIn).toFloat()),
                end = Offset(cx + (cos(rad) * bracketOut).toFloat(), cy + (sin(rad) * bracketOut).toFloat()),
                strokeWidth = strokeMed * 0.8f,
                cap = StrokeCap.Round
            )
        }

        // 5. Crisp bright core sphere
        val coreR = baseR * (0.30f + smoothedAudio * 0.12f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.92f),
                    accent.copy(alpha = 0.85f),
                    accent.copy(alpha = 0.15f)
                ),
                center = Offset(cx, cy),
                radius = coreR
            ),
            radius = coreR,
            center = Offset(cx, cy)
        )
    }
}
