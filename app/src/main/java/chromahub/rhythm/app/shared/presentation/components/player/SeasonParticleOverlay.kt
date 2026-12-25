/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.shared.presentation.components.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import chromahub.rhythm.app.shared.data.model.JalaliSeason
import chromahub.rhythm.app.infrastructure.audio.AudioReactiveMeter
import chromahub.rhythm.app.shared.data.model.SeasonVisualizationMode
import chromahub.rhythm.app.shared.data.model.gregorianToJalali
import chromahub.rhythm.app.shared.data.model.resolvedSeason
import chromahub.rhythm.app.shared.data.model.shouldRunSeasonAnimation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import androidx.compose.runtime.withFrameNanos
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

private data class Particle(
    val x: Float, val y: Float, val depth: Float, val size: Float,
    val speed: Float, val phase: Float, val rotation: Float, val kind: Int
)

private data class SeasonPaths(val leaf: Path, val leafVeins: Path, val snowflake: Path)

@Composable
fun SeasonParticleOverlay(
    mode: SeasonVisualizationMode,
    isPlaying: Boolean,
    hasActiveTrack: Boolean,
    modifier: Modifier = Modifier,
    amplitudeProvider: StateFlow<Float>? = AudioReactiveMeter.amplitude
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var started by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    var month by remember { mutableIntStateOf(currentJalaliMonth()) }
    DisposableEffect(lifecycle, mode) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> {
                    started = true
                    if (mode == SeasonVisualizationMode.AUTO) month = currentJalaliMonth()
                }
                Lifecycle.Event.ON_STOP -> started = false
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(mode, started) {
        if (mode == SeasonVisualizationMode.AUTO && started) {
            month = currentJalaliMonth()
            while (isActive) { delay(30L * 60L * 1000L); month = currentJalaliMonth() }
        }
    }

    val season = resolvedSeason(mode, month)
    val suppliedEnergy by (amplitudeProvider?.collectAsState(initial = 0f)
        ?: remember { mutableFloatStateOf(0f) })
    val latestEnergy by rememberUpdatedState(suppliedEnergy.coerceIn(0f, 1f))
    val animate = shouldRunSeasonAnimation(mode, started, isPlaying, hasActiveTrack)
    var clock by remember { mutableLongStateOf(0L) }
    var energy by remember { mutableFloatStateOf(0f) }
    var physics by remember { mutableStateOf(SeasonParticlePhysics.State()) }

    LaunchedEffect(animate, amplitudeProvider) {
        if (!animate) {
            clock = 0L
            energy = 0f
            physics = SeasonParticlePhysics.State()
            return@LaunchedEffect
        }
        var previous = 0L
        var elapsed = 0L
        while (isActive) {
            val frame = withFrameNanos { it }
            val dtNanos = if (previous == 0L) 0L else (frame - previous).coerceIn(0L, 50_000_000L)
            previous = frame
            elapsed += dtNanos
            clock = elapsed
            val seconds = elapsed / 1_000_000_000.0
            val target = if (isPlaying && amplitudeProvider != null) {
                if (amplitudeProvider === AudioReactiveMeter.amplitude) AudioReactiveMeter.freshAmplitude() else latestEnergy
            } else 0f
            val smoothing = (1f - kotlin.math.exp(-dtNanos / 360_000_000f)).coerceIn(0f, 1f)
            energy += (target - energy) * smoothing
            val bands = SeasonParticlePhysics.Bands(
                bass = (energy * 0.92f).coerceIn(0f, 1f),
                mid = (energy * (0.72f + 0.18f * sin(seconds * 1.1).toFloat())).coerceIn(0f, 1f),
                treble = (energy * (0.58f + 0.3f * abs(sin(seconds * 2.6)).toFloat())).coerceIn(0f, 1f)
            )
            physics = SeasonParticlePhysics.step(physics, dtNanos / 1_000_000_000f, bands)
        }
    }

    if (season != null && mode != SeasonVisualizationMode.OFF && hasActiveTrack) {
        val paths = rememberSeasonPaths()
        val snow = remember { particles(29, 46) }
        val rain = remember { particles(41, 28) }
        val leaves = remember { particles(73, 22) }
        val motes = remember { particles(97, 24) }
        Crossfade(season, animationSpec = tween(900), label = "seasonParticleCrossfade") { selected ->
            Canvas(modifier.fillMaxSize()) {
                val seconds = clock / 1_000_000_000.0
                val bands = SeasonParticlePhysics.Bands(
                    physics.bass, physics.mid, physics.treble
                )
                when (selected) {
                    JalaliSeason.WINTER -> drawWinter(snow, paths, seconds, bands, physics.snow, size)
                    JalaliSeason.SPRING -> drawSpring(rain, leaves, paths, seconds, bands, physics.puddle, size)
                    JalaliSeason.AUTUMN -> drawAutumn(leaves, paths, seconds, bands, size)
                    JalaliSeason.SUMMER -> drawSummer(motes, seconds, bands, size)
                }
            }
        }
    }
}

@Composable
private fun rememberSeasonPaths() = remember {
    val leaf = Path().apply {
        moveTo(0f, -0.5f)
        cubicTo(0.38f, -0.34f, 0.47f, 0.16f, 0f, 0.5f)
        cubicTo(-0.44f, 0.28f, -0.4f, -0.2f, 0f, -0.5f)
        close()
    }
    val veins = Path().apply {
        moveTo(0f, -0.43f); cubicTo(0.02f, -0.1f, -0.02f, 0.18f, 0f, 0.43f)
        for (i in 0..3) {
            val y = -0.25f + i * 0.13f
            val x = 0.16f - i * 0.025f
            moveTo(0f, y); cubicTo(x * 0.3f, y - 0.06f, x * 0.7f, y - 0.09f, x, y - 0.1f)
            moveTo(0f, y); cubicTo(-x * 0.3f, y - 0.06f, -x * 0.7f, y - 0.09f, -x, y - 0.1f)
        }
    }
    val snowflake = Path().apply {
        for (i in 0..5) {
            val a = i * PI / 3.0
            val x = sin(a).toFloat(); val y = -cos(a).toFloat()
            moveTo(0f, 0f); lineTo(x * 0.48f, y * 0.48f)
            moveTo(x * 0.27f, y * 0.27f)
            lineTo((x * 0.27f + cos(a) * 0.1f).toFloat(), (y * 0.27f + sin(a) * 0.1f).toFloat())
            moveTo(x * 0.27f, y * 0.27f)
            lineTo((x * 0.27f - cos(a) * 0.1f).toFloat(), (y * 0.27f - sin(a) * 0.1f).toFloat())
        }
    }
    SeasonPaths(leaf, veins, snowflake)
}

private fun particles(seed: Int, count: Int): List<Particle> {
    val random = Random(seed)
    return List(count) {
        Particle(random.nextFloat(), random.nextFloat(), 0.25f + random.nextFloat() * 0.75f,
            0.004f + random.nextFloat() * 0.014f, 0.035f + random.nextFloat() * 0.13f,
            random.nextFloat() * 6.28f, random.nextFloat() * 360f, it % 4)
    }
}

private fun DrawScope.drawWinter(
    flakes: List<Particle>, paths: SeasonPaths, t: Double,
    bands: SeasonParticlePhysics.Bands, snow: Float, canvas: Size
) {
    val unit = min(canvas.width, canvas.height)
    val bass = bands.bass
    // Frosted edge framing, deliberately limited to four thin strips.
    val frost = Color(0xFFBCEBFF).copy(alpha = 0.08f + snow * 0.09f)
    drawRect(frost, size = Size(canvas.width, canvas.height * 0.025f))
    drawRect(frost, topLeft = Offset(0f, canvas.height * 0.975f), size = Size(canvas.width, canvas.height * 0.025f))
    drawRect(frost, size = Size(canvas.width * 0.012f, canvas.height))
    drawRect(frost, topLeft = Offset(canvas.width * 0.988f, 0f), size = Size(canvas.width * 0.012f, canvas.height))

    flakes.forEach { p ->
        val y = ((p.y + t.toFloat() * p.speed * (0.45f + p.depth)) % 1.12f) - 0.06f
        val drift = sin(t.toFloat() * (0.45f + p.depth) + p.phase) * (0.009f + bass * 0.018f)
        val x = (p.x + drift + 1f) % 1f
        val radius = unit * p.size * (0.55f + p.depth * 1.7f)
        val alpha = (0.25f + p.depth * 0.62f).coerceIn(0f, 1f)
        val center = Offset(x * canvas.width, y * canvas.height)
        drawCircle(Color(0xFFB7E7FF).copy(alpha = alpha * 0.22f), radius * 1.8f, center)
        withTransform({ translate(center.x, center.y); rotate(p.rotation + sin(t.toFloat() + p.phase) * 30f); scale(radius, radius) }) {
            drawPath(paths.snowflake, Color.White.copy(alpha = alpha), style = Stroke(width = 0.055f, cap = StrokeCap.Round))
        }
        drawCircle(Color.White.copy(alpha = alpha * 0.8f), radius * 0.1f, center)
    }

    val bankTop = canvas.height * (0.94f - snow * 0.10f)
    val bank = Path().apply {
        moveTo(0f, canvas.height); lineTo(0f, bankTop + unit * 0.008f)
        for (i in 1..24) {
            val x = canvas.width * i / 24f
            val wave = sin(i * 0.54f + t.toFloat() * 2.0f) * unit * (0.0015f + bass * 0.007f)
            lineTo(x, bankTop + wave)
        }
        lineTo(canvas.width, canvas.height); close()
    }
    drawPath(bank, Color(0xFFE8F7FF).copy(alpha = 0.94f))
    val agitation = Path().apply {
        moveTo(0f, bankTop)
        for (i in 1..24) {
            val x = canvas.width * i / 24f
            lineTo(x, bankTop + sin(i * 0.55f + t.toFloat() * 2.3f) * unit * (0.001f + bass * 0.008f))
        }
    }
    drawPath(agitation, Color.White.copy(alpha = 0.85f), style = Stroke(width = unit * 0.002f))
    // Fine branching frost cracks only emerge during strong accumulation/peaks.
    if (snow > 0.42f || bass > 0.72f) {
        repeat(3) { i ->
            val x = canvas.width * (0.18f + i * 0.31f)
            val y = canvas.height * 0.055f
            val crack = Path().apply {
                moveTo(x, y); lineTo(x + unit * 0.012f, y + unit * 0.028f)
                lineTo(x - unit * 0.002f, y + unit * 0.047f)
                moveTo(x + unit * 0.006f, y + unit * 0.018f)
                lineTo(x + unit * 0.025f, y + unit * 0.024f)
                moveTo(x + unit * 0.002f, y + unit * 0.039f)
                lineTo(x - unit * 0.018f, y + unit * 0.052f)
            }
            drawPath(crack, Color(0xFFDDF7FF).copy(alpha = 0.28f + bass * 0.2f), style = Stroke(width = unit * 0.0012f))
        }
    }
}

private fun DrawScope.drawSpring(
    rain: List<Particle>, leaves: List<Particle>, paths: SeasonPaths, t: Double,
    bands: SeasonParticlePhysics.Bands, puddle: Float, canvas: Size
) {
    val unit = min(canvas.width, canvas.height)
    // Rain is rendered as water attached to a tilted glass pane: each drop has
    // its own gravity-biased velocity, a tapered trail, a refractive rim and a
    // short-lived impact halo. Stable particle seeds keep the frame allocation-light.
    val gust = (bands.bass * 0.72f + bands.mid * 0.28f).coerceIn(0f, 1f)
    val tilt = (sin(t.toFloat() * 0.19f) * 0.16f + gust * 0.22f).coerceIn(-0.22f, 0.38f)
    rain.forEachIndexed { index, p ->
        val velocity = 0.10f + p.speed * (1.15f + p.depth * 1.9f) + bands.gust * 0.16f
        val phase = ((p.y + t.toFloat() * velocity) % 1.12f) - 0.06f
        val slide = (phase.coerceAtLeast(0f) * tilt) + sin(t.toFloat() * 0.31f + p.phase) * 0.012f
        val x = (p.x + slide + sin(t.toFloat() * 0.42f + p.phase) * 0.008f) * canvas.width
        val y = phase * canvas.height
        val length = unit * (0.012f + p.depth * 0.032f) * (0.75f + bands.treble * 0.35f)
        val width = unit * (0.0011f + p.depth * 0.0011f)
        val alpha = (0.18f + p.depth * 0.34f).coerceIn(0.18f, 0.56f)
        val driftX = tilt * length * 0.75f
        val tail = Path().apply {
            moveTo(x, y - length * 0.7f)
            cubicTo(x - driftX * 0.2f, y - length * 0.2f, x + driftX * 0.35f, y + length * 0.2f, x + driftX, y + length)
        }
        drawPath(tail, Color(0xFFB8E8F7).copy(alpha = alpha * 0.48f),
            style = Stroke(width = width, cap = StrokeCap.Round))
        val radius = unit * (0.0022f + p.depth * 0.0038f)
        // A nearby, phase-aligned drop visually joins the lower bead into a larger
        // coalesced droplet; the shared trail makes the merge read as one flow.
        val merge = index % 7 == 0 && abs(sin(t.toFloat() * 0.37f + p.phase)) > 0.72f
        val beadRadius = radius * if (merge) 1.75f else 1f
        drawOval(Color(0xFFB9E8F8).copy(alpha = alpha * 0.24f),
            Offset(x - beadRadius * 0.72f, y - beadRadius * 1.25f),
            Size(beadRadius * 1.44f, beadRadius * 2.5f))
        drawOval(Color(0xFFE8FBFF).copy(alpha = alpha * 0.74f),
            Offset(x - beadRadius * 0.68f, y - beadRadius),
            Size(beadRadius * 1.36f, beadRadius * 1.55f),
            style = Stroke(width = width * 0.85f))
        drawCircle(Color.White.copy(alpha = alpha * 0.72f), radius * 0.25f,
            Offset(x - radius * 0.28f, y - radius * 0.34f))
        // A droplet that reaches the pane edge spreads into a fading impact ring.
        if (phase > 0.88f) {
            val impact = (1f - (phase - 0.88f) / 0.12f).coerceIn(0f, 1f)
            val ring = radius * (2.5f + (1f - impact) * 2f)
            drawOval(Color(0xFFD8FAFF).copy(alpha = impact * alpha * 0.48f),
                Offset(x - ring * 1.8f, canvas.height * 0.92f),
                Size(ring * 3.6f, ring * 0.72f),
                style = Stroke(width = width * 0.8f))
        }
    }
    // Subtle pane reflections make the droplets read as water on glass rather
    // than rain falling through open air.
    repeat(5) { i ->
        val x = canvas.width * (0.12f + i * 0.19f)
        val shimmer = 0.018f + bands.treble * 0.025f
        drawLine(Color(0xFFDDF7FF).copy(alpha = shimmer),
            Offset(x, canvas.height * 0.08f), Offset(x + tilt * unit * 0.08f, canvas.height * 0.86f),
            unit * 0.0012f, cap = StrokeCap.Round)
    }
    // Distinct curved leaves: silhouette, central stem, and paired branching veins.
    leaves.take(9).forEach { p ->
        val y = ((p.y + t.toFloat() * p.speed * 0.24f) % 1.12f) - 0.06f
        val x = (p.x + sin(t.toFloat() * 0.6f + p.phase) * 0.018f) * canvas.width
        val s = unit * (0.009f + p.depth * 0.009f)
        withTransform({ translate(x, y * canvas.height); rotate(p.rotation + sin(t.toFloat() + p.phase) * 16f); scale(s, s * 1.45f) }) {
            drawPath(paths.leaf, Color(0xFF68B987).copy(alpha = 0.45f + p.depth * 0.35f))
            drawPath(paths.leafVeins, Color(0xFFD7F7D8).copy(alpha = 0.75f), style = Stroke(width = 0.018f))
        }
    }
    val surfaceY = canvas.height * (0.985f - puddle * 0.075f)
    drawRect(Color(0xFF7CCBD8).copy(alpha = 0.11f + puddle * 0.13f),
        Offset(0f, surfaceY), Size(canvas.width, canvas.height - surfaceY))
    repeat(11) { i ->
        val x = canvas.width * (i + 0.5f) / 11f
        val phase = t.toFloat() * (1.4f + bands.bass * 3.2f) + i * 0.83f
        val radius = unit * (0.006f + bands.bass * 0.009f) * (0.7f + 0.3f * sin(phase))
        drawOval(Color(0xFFDCFAFF).copy(alpha = 0.16f + bands.mid * 0.13f),
            Offset(x - radius * 1.8f, surfaceY - radius * 0.25f),
            Size(radius * 3.6f, radius * 0.5f), style = Stroke(width = unit * 0.0014f))
    }
}

private fun DrawScope.drawAutumn(
    leaves: List<Particle>, paths: SeasonPaths, t: Double,
    bands: SeasonParticlePhysics.Bands, canvas: Size
) {
    val unit = min(canvas.width, canvas.height)
    val gust = (0.3f + bands.bass * 1.4f + bands.mid * 0.55f).coerceAtMost(2.1f)
    leaves.forEachIndexed { index, p ->
        val travel = t.toFloat() * p.speed * gust
        val x = (p.x + travel * (0.45f + p.depth * 0.8f) + sin(t.toFloat() * 1.7f + p.phase) * 0.055f)
        val y = (p.y + travel * (0.52f + p.depth * 0.2f) + sin(t.toFloat() * 0.7f + p.phase) * 0.025f)
        val px = (x % 1.16f - 0.08f) * canvas.width
        val py = (y % 1.18f - 0.08f) * canvas.height
        val s = unit * (0.009f + p.depth * 0.013f)
        val yaw = cos(t.toFloat() * (2.2f + p.depth) + p.phase) // foreshortening / 3D flip
        val roll = p.rotation + sin(t.toFloat() * 1.1f + p.phase) * (45f + gust * 42f)
        val color = when (index % 4) {
            0 -> Color(0xFFC65B2D); 1 -> Color(0xFFE99A38)
            2 -> Color(0xFFB94B27); else -> Color(0xFFD77A32)
        }
        withTransform({ translate(px, py); rotate(roll); scale(s * max(0.12f, abs(yaw)), s * (0.85f + p.depth * 0.6f)) }) {
            drawPath(paths.leaf, color.copy(alpha = 0.68f + p.depth * 0.25f))
            drawPath(paths.leafVeins, Color(0xFFFFD7A1).copy(alpha = 0.8f), style = Stroke(width = 0.018f))
        }
        // Glass glances: short, fading elliptical ripples at selected impacts.
        if (index % 5 == 0 && abs(sin(t.toFloat() * 1.4f + p.phase)) > 0.93f) {
            val r = s * (1.1f + bands.treble)
            drawOval(Color(0xFFFFE4C4).copy(alpha = 0.2f),
                Offset(px - r, py - r * 0.35f), Size(r * 2f, r * 0.7f),
                style = Stroke(width = unit * 0.0015f))
        }
        // Curved gust trails suggest sliding/skidding motion toward the nearest edge.
        if (gust > 0.95f && index % 4 == 0) {
            val trail = Path().apply {
                moveTo(px - s * 1.4f, py - s * 0.3f)
                quadraticTo(px - s * 0.5f, py + s * 0.8f, px + s * 0.8f, py + s * 0.45f)
            }
            drawPath(trail, Color(0xFFFFD4A1).copy(alpha = 0.22f), style = Stroke(width = unit * 0.0014f))
        }
    }
}

private fun DrawScope.drawSummer(motes: List<Particle>, t: Double, bands: SeasonParticlePhysics.Bands, canvas: Size) {
    val unit = min(canvas.width, canvas.height)
    val treble = bands.treble
    // Atmospheric heat ribbons: narrow paths only, no full-screen blur.
    repeat(5) { band ->
        val base = canvas.height * (0.55f + band * 0.085f)
        val path = Path().apply {
            moveTo(0f, base)
            for (step in 1..18) {
                val x = canvas.width * step / 18f
                val wave = sin(t.toFloat() * (0.7f + band * 0.12f) + step * 0.52f + band) *
                    unit * (0.002f + bands.mid * 0.006f)
                lineTo(x, base + wave)
            }
        }
        drawPath(path, Color(0xFFFFD88B).copy(alpha = 0.035f + bands.mid * 0.055f),
            style = Stroke(width = unit * 0.0022f))
    }
    // Soft sunbeams and restrained bokeh.
    val sun = Offset(canvas.width * 0.78f, canvas.height * 0.12f)
    repeat(4) { i ->
        val x = sun.x - unit * (0.09f + i * 0.035f)
        drawLine(Color(0xFFFFE8B5).copy(alpha = 0.035f + treble * 0.035f),
            Offset(x, sun.y), Offset(x - unit * 0.12f, canvas.height * 0.72f),
            unit * (0.012f - i * 0.0018f))
    }
    repeat(7) { i ->
        val phase = t.toFloat() * 0.6f + i * 0.91f
        val r = unit * (0.008f + (i % 3) * 0.004f)
        val x = canvas.width * ((i * 0.157f + 0.08f) % 1f)
        val y = canvas.height * (0.12f + (i % 4) * 0.17f) + sin(phase) * unit * 0.012f
        drawCircle(Color(0xFFFFE5AE).copy(alpha = 0.06f + treble * 0.11f), r * 2.2f, Offset(x, y))
        drawCircle(Color.White.copy(alpha = 0.10f + treble * 0.18f), r * 0.55f, Offset(x - r * 0.25f, y - r * 0.25f))
    }
    motes.forEach { p ->
        val x = ((p.x + sin(t.toFloat() * 0.35f + p.phase) * 0.035f + 1f) % 1f) * canvas.width
        val y = ((p.y - t.toFloat() * p.speed * 0.22f + 1f) % 1f) * canvas.height
        val pulse = 0.5f + 0.5f * sin(t.toFloat() * (1.8f + treble * 3f) + p.phase)
        val r = unit * p.size * (0.6f + pulse * 0.65f)
        drawCircle(Color(0xFFFFC85B).copy(alpha = 0.12f + treble * 0.32f), r, Offset(x, y))
        drawCircle(Color(0xFFFFF1C8).copy(alpha = 0.18f + treble * 0.4f), r * 0.24f, Offset(x, y))
    }
}

private fun currentJalaliMonth(): Int {
    val calendar = GregorianCalendar(TimeZone.getDefault(), Locale.ROOT)
    return gregorianToJalali(calendar).month
}
