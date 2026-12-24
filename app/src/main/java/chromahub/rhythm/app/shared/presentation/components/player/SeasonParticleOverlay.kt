/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.shared.presentation.components.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.withFrameNanos
import chromahub.rhythm.app.shared.data.model.JalaliSeason
import chromahub.rhythm.app.shared.data.model.SeasonVisualizationMode
import chromahub.rhythm.app.shared.data.model.gregorianToJalali
import chromahub.rhythm.app.shared.data.model.resolvedSeason
import chromahub.rhythm.app.shared.data.model.shouldRunSeasonAnimation
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

private data class SeasonPalette(
    val far: Color,
    val near: Color,
    val detail: Color,
    val ground: Color
)

private data class ParticleSeed(
    val x: Float,
    val y: Float,
    val size: Float,
    val speed: Float,
    val phase: Float,
    val rotation: Float
)

private data class SeasonPaths(
    val petal: Path,
    val petalVein: Path,
    val leaf: Path,
    val leafBorder: Path,
    val leafStem: Path,
    val leafMidrib: Path,
    val leafVeins: Path,
    val snowflake: Path
)

@Composable
fun SeasonParticleOverlay(
    mode: SeasonVisualizationMode,
    isPlaying: Boolean,
    hasActiveTrack: Boolean,
    modifier: Modifier = Modifier,
    amplitudeProvider: StateFlow<Float>? = null
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var lifecycleStarted by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    var autoJalaliMonth by remember { mutableIntStateOf(currentJalaliMonth()) }

    DisposableEffect(lifecycle, mode) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START,
                Lifecycle.Event.ON_RESUME -> {
                    lifecycleStarted = true
                    if (mode == SeasonVisualizationMode.AUTO) autoJalaliMonth = currentJalaliMonth()
                }
                Lifecycle.Event.ON_STOP -> lifecycleStarted = false
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(mode, lifecycleStarted) {
        if (mode == SeasonVisualizationMode.AUTO && lifecycleStarted) {
            autoJalaliMonth = currentJalaliMonth()
            while (isActive) {
                delay(AUTO_SEASON_REFRESH_MS)
                autoJalaliMonth = currentJalaliMonth()
            }
        }
    }

    val currentSeason = resolvedSeason(mode, autoJalaliMonth)
    val externalAmplitude by (amplitudeProvider?.collectAsState(initial = 0f)
        ?: remember { mutableFloatStateOf(0f) })
    val latestExternalAmplitude by rememberUpdatedState(externalAmplitude)
    var smoothedAmplitude by remember { mutableFloatStateOf(0f) }
    var animationNanos by remember { mutableLongStateOf(0L) }
    val shouldAnimate = shouldRunSeasonAnimation(mode, lifecycleStarted, isPlaying, hasActiveTrack)

    LaunchedEffect(shouldAnimate, amplitudeProvider) {
        if (!shouldAnimate) {
            smoothedAmplitude = 0f
            animationNanos = 0L
            return@LaunchedEffect
        }
        var previousFrame = 0L
        var elapsedNanos = 0L
        while (isActive) {
            val frame = withFrameNanos { it }
            val deltaNanos = if (previousFrame == 0L) 0L else (frame - previousFrame).coerceIn(0L, MAX_FRAME_DELTA_NANOS)
            previousFrame = frame
            elapsedNanos += deltaNanos
            animationNanos = elapsedNanos
            val seconds = elapsedNanos / NANOS_PER_SECOND
            val fallbackTarget = (0.18 + 0.035 * sin(seconds * 1.8)).toFloat().coerceIn(0f, 1f)
            val target: Float = if (amplitudeProvider == null) {
                fallbackTarget
            } else {
                latestExternalAmplitude.coerceIn(0f, 1f)
            }
            val smoothing = (1.0 - exp(-deltaNanos.toDouble() / SMOOTHING_NANOS)).toFloat()
            smoothedAmplitude += (target - smoothedAmplitude) * smoothing
        }
    }

    if (currentSeason != null && mode != SeasonVisualizationMode.OFF && hasActiveTrack) {
        val paths = rememberSeasonPaths()
        val farParticles = remember { createParticles(seed = 21, count = 12, sizeRange = 0.014f..0.022f, speedRange = 0.012f..0.026f) }
        val nearParticles = remember { createParticles(seed = 77, count = 10, sizeRange = 0.021f..0.034f, speedRange = 0.027f..0.052f) }
        val groundParticles = remember { createGroundParticles(count = 12) }
        val farStroke = remember { Stroke(width = 0.025f, cap = StrokeCap.Round) }
        val nearStroke = remember { Stroke(width = 0.035f, cap = StrokeCap.Round) }

        Crossfade(
            targetState = currentSeason,
            animationSpec = tween(durationMillis = 1_100),
            label = "seasonParticleCrossfade"
        ) { season ->
            val palette = remember(season) { paletteFor(season) }
            Canvas(modifier = modifier.fillMaxSize()) {
                val elapsedSeconds = animationNanos / NANOS_PER_SECOND
                drawSeasonGlassEffects(
                    season = season,
                    elapsedSeconds = elapsedSeconds,
                    amplitude = if (season == JalaliSeason.WINTER) 0f else smoothedAmplitude,
                    canvasSize = size
                )
                if (season != JalaliSeason.WINTER) {
                    drawSeasonGround(season, groundParticles, paths, palette, size)
                    drawParticles(season, farParticles, paths, palette, elapsedSeconds, smoothedAmplitude, size, 0.42f, farStroke)
                    drawParticles(season, nearParticles, paths, palette, elapsedSeconds, smoothedAmplitude, size, 0.82f, nearStroke)
                }
            }
        }
    }
}

@Composable
private fun rememberSeasonPaths(): SeasonPaths = remember {
    val petal = Path().apply {
        moveTo(0f, -0.5f)
        cubicTo(0.39f, -0.35f, 0.42f, 0.25f, 0f, 0.5f)
        cubicTo(-0.42f, 0.25f, -0.39f, -0.35f, 0f, -0.5f)
        close()
    }
    val petalVein = Path().apply {
        moveTo(0f, -0.36f)
        cubicTo(0.025f, -0.08f, -0.025f, 0.18f, 0f, 0.39f)
        moveTo(0f, -0.04f)
        lineTo(0.19f, -0.18f)
        moveTo(0f, 0.08f)
        lineTo(-0.18f, -0.06f)
    }
    val leaf = Path().apply {
        moveTo(0f, -0.5f)
        cubicTo(0.42f, -0.34f, 0.48f, 0.18f, 0f, 0.5f)
        cubicTo(-0.43f, 0.3f, -0.4f, -0.22f, 0f, -0.5f)
        close()
    }
    val leafBorder = Path().apply {
        moveTo(0f, -0.43f)
        cubicTo(0.34f, -0.28f, 0.39f, 0.15f, 0f, 0.43f)
        cubicTo(-0.35f, 0.25f, -0.34f, -0.19f, 0f, -0.43f)
    }
    val leafStem = Path().apply {
        moveTo(0f, 0.38f)
        cubicTo(-0.03f, 0.49f, -0.08f, 0.56f, -0.14f, 0.62f)
    }
    val leafMidrib = Path().apply {
        moveTo(0f, -0.43f)
        cubicTo(0.02f, -0.14f, -0.02f, 0.20f, 0f, 0.43f)
    }
    val leafVeins = Path().apply {
        for (pair in 0..3) {
            val y = -0.25f + pair * 0.12f
            val endX = 0.16f - pair * 0.025f
            val endY = y - 0.09f
            moveTo(0f, y)
            cubicTo(0.05f, y - 0.01f, endX * 0.65f, endY, endX, endY)
            moveTo(0f, y)
            cubicTo(-0.05f, y - 0.01f, -endX * 0.65f, endY, -endX, endY)
        }
    }
    val snowflake = Path().apply {
        for (arm in 0..5) {
            val angle = arm * 60.0 * PI / 180.0
            val dx = (sin(angle) * 0.47).toFloat()
            val dy = (-kotlin.math.cos(angle) * 0.47).toFloat()
            val bx = (sin(angle) * 0.27).toFloat()
            val by = (-kotlin.math.cos(angle) * 0.27).toFloat()
            val branchLength = 0.12f
            val branchAngle = angle + PI / 3.0
            val leftX = bx + (sin(branchAngle) * branchLength).toFloat()
            val leftY = by - (kotlin.math.cos(branchAngle) * branchLength).toFloat()
            val rightX = bx + (sin(angle - PI / 3.0) * branchLength).toFloat()
            val rightY = by - (kotlin.math.cos(angle - PI / 3.0) * branchLength).toFloat()
            moveTo(0f, 0f)
            lineTo(dx, dy)
            moveTo(bx, by)
            lineTo(leftX, leftY)
            moveTo(bx, by)
            lineTo(rightX, rightY)
        }
    }
    SeasonPaths(petal, petalVein, leaf, leafBorder, leafStem, leafMidrib, leafVeins, snowflake)
}

private fun createParticles(
    seed: Int,
    count: Int,
    sizeRange: ClosedFloatingPointRange<Float>,
    speedRange: ClosedFloatingPointRange<Float>
): List<ParticleSeed> {
    val random = Random(seed)
    return List(count) {
        ParticleSeed(
            x = random.nextFloat(),
            y = random.nextFloat(),
            size = random.nextFloat() * (sizeRange.endInclusive - sizeRange.start) + sizeRange.start,
            speed = random.nextFloat() * (speedRange.endInclusive - speedRange.start) + speedRange.start,
            phase = random.nextFloat() * (2f * PI.toFloat()),
            rotation = random.nextFloat() * 360f
        )
    }
}

private fun createGroundParticles(count: Int): List<ParticleSeed> =
    List(count) { index ->
        ParticleSeed(
            x = (index + 0.5f) / count,
            y = 0.965f,
            size = 0.014f + (index % 3) * 0.003f,
            speed = 0f,
            phase = index * 0.71f,
            rotation = ((index * 37) % 80 - 40).toFloat()
        )
    }

private fun paletteFor(season: JalaliSeason): SeasonPalette = when (season) {
    JalaliSeason.SPRING -> SeasonPalette(
        far = Color(0xFFFFB5CD),
        near = Color(0xFFFF84AD),
        detail = Color(0xFFFFE7EE),
        ground = Color(0xFFFFABC4)
    )
    JalaliSeason.SUMMER -> SeasonPalette(
        far = Color(0xFFFFD873),
        near = Color(0xFFFFC04D),
        detail = Color(0xFFFFF2C4),
        ground = Color.Transparent
    )
    JalaliSeason.AUTUMN -> SeasonPalette(
        far = Color(0xFFD98B55),
        near = Color(0xFFB96838),
        detail = Color(0xFFFFD0A0),
        ground = Color(0xFFBC7447)
    )
    JalaliSeason.WINTER -> SeasonPalette(
        far = Color(0xFFB8E4FF),
        near = Color(0xFF8BCDF2),
        detail = Color(0xFFE7F8FF),
        ground = Color(0xFFC9EBFC)
    )
}

private fun DrawScope.drawSeasonGround(
    season: JalaliSeason,
    particles: List<ParticleSeed>,
    paths: SeasonPaths,
    palette: SeasonPalette,
    canvasSize: Size
) {
    if (season == JalaliSeason.SUMMER) return
    for (particle in particles) {
        val center = Offset(particle.x * canvasSize.width, particle.y * canvasSize.height)
        val width = particle.size * min(canvasSize.width, canvasSize.height) * 1.35f
        val height = particle.size * min(canvasSize.width, canvasSize.height) * 0.42f
        val path = when (season) {
            JalaliSeason.SPRING -> paths.petal
            JalaliSeason.AUTUMN -> paths.leaf
            JalaliSeason.WINTER -> null
            JalaliSeason.SUMMER -> null
        }
        if (path == null) {
            drawOval(
                color = palette.ground.copy(alpha = 0.28f),
                topLeft = Offset(center.x - width / 2f, center.y - height / 2f),
                size = Size(width, height)
            )
        } else {
            withTransform({
                translate(center.x, center.y)
                rotate(particle.rotation, pivot = Offset.Zero)
                scale(width, height, pivot = Offset.Zero)
            }) {
                drawPath(path, palette.ground.copy(alpha = 0.29f))
            }
        }
    }
}

private fun DrawScope.drawParticles(
    season: JalaliSeason,
    particles: List<ParticleSeed>,
    paths: SeasonPaths,
    palette: SeasonPalette,
    elapsedSeconds: Double,
    amplitude: Float,
    size: Size,
    depthAlpha: Float,
    stroke: Stroke
) {
    val speedScale = 1f + amplitude * 0.45f
    for (particle in particles) {
        val y = (particle.y + elapsedSeconds.toFloat() * particle.speed * speedScale) % 1.12f - 0.06f
        val edgeFade = min((y / 0.12f).coerceIn(0f, 1f), ((1f - y) / 0.12f).coerceIn(0f, 1f))
        if (edgeFade <= 0f) continue
        val sway = sin(elapsedSeconds.toFloat() * 0.48f + particle.phase) *
            (0.006f + amplitude * 0.012f)
        val centerX = (particle.x + sway) * size.width
        val centerY = y * size.height
        val pixelSize = particle.size * min(size.width, size.height)
        val rotation = particle.rotation + sin(elapsedSeconds.toFloat() * 0.34f + particle.phase) *
            (7f + amplitude * 9f)
        val alpha = edgeFade * depthAlpha
        val color = (if (depthAlpha < 0.5f) palette.far else palette.near).copy(alpha = alpha)
        val center = Offset(centerX, centerY)
        when (season) {
            JalaliSeason.SPRING -> withTransform({
                translate(centerX, centerY)
                rotate(rotation, pivot = Offset.Zero)
                scale(pixelSize * 0.78f, pixelSize, pivot = Offset.Zero)
            }) {
                drawPath(paths.petal, color)
                drawPath(paths.petalVein, palette.detail.copy(alpha = alpha * 0.8f), style = stroke)
            }
            JalaliSeason.SUMMER -> {
                val haloRadius = pixelSize * (0.9f + amplitude * 0.22f)
                drawCircle(color.copy(alpha = alpha * 0.18f), haloRadius, center)
                drawCircle(color, pixelSize * 0.27f, center)
                if (depthAlpha > 0.5f) {
                    val sparkle = pixelSize * 0.7f
                    drawLine(palette.detail.copy(alpha = alpha * 0.65f), Offset(centerX - sparkle, centerY), Offset(centerX + sparkle, centerY), strokeWidth = pixelSize * 0.07f)
                    drawLine(palette.detail.copy(alpha = alpha * 0.65f), Offset(centerX, centerY - sparkle), Offset(centerX, centerY + sparkle), strokeWidth = pixelSize * 0.07f)
                }
            }
            JalaliSeason.AUTUMN -> withTransform({
                translate(centerX, centerY)
                rotate(rotation, pivot = Offset.Zero)
                scale(pixelSize * 0.86f, pixelSize, pivot = Offset.Zero)
            }) {
                drawPath(paths.leaf, color)
                drawPath(paths.leafBorder, palette.detail.copy(alpha = alpha * 0.62f), style = stroke)
                drawPath(paths.leafStem, palette.detail.copy(alpha = alpha * 0.82f), style = stroke)
                drawPath(paths.leafMidrib, palette.detail.copy(alpha = alpha * 0.82f), style = stroke)
                drawPath(paths.leafVeins, palette.detail.copy(alpha = alpha * 0.76f), style = stroke)
            }
            JalaliSeason.WINTER -> withTransform({
                translate(centerX, centerY)
                rotate(rotation, pivot = Offset.Zero)
                scale(pixelSize, pixelSize, pivot = Offset.Zero)
            }) {
                drawPath(paths.snowflake, color, style = stroke)
                drawCircle(palette.detail.copy(alpha = alpha), radius = 0.07f, center = Offset.Zero)
            }
        }
    }
}

/**
 * Bounded edge-only glass effects: fixed primitive counts, no full-screen blur or
 * per-frame bitmap allocation. Winter is intentionally independent of time and audio.
 */
private fun DrawScope.drawSeasonGlassEffects(season: JalaliSeason, elapsedSeconds: Double, amplitude: Float, canvasSize: Size) {
    val w=canvasSize.width; val h=canvasSize.height; val unit=min(w,h)
    val bass=amplitude.coerceIn(0f,1f); val time=elapsedSeconds.toFloat()
    when(season) {
        JalaliSeason.AUTUMN -> {
            for(i in 0 until 9) {
                val x=((i*0.137f+0.09f)%1f)*w
                val phase=(time*(0.17f+(i%3)*0.035f)+i*0.193f)%1f
                val y=h*(0.08f+phase*0.72f); val len=unit*(0.025f+(i%3)*0.009f)
                val alpha=0.045f+(i%2)*0.018f
                drawLine(Color(0xFFFFD8BD).copy(alpha=alpha),Offset(x,y),Offset(x-unit*0.002f,y+len),unit*0.0018f)
                drawCircle(Color(0xFFFFE9D9).copy(alpha=alpha*1.7f),unit*(0.0025f+(i%2)*0.0008f),Offset(x,y))
            }
            val poolY=h*(0.972f-bass*0.002f)
            drawRect(Color(0xFF8EC6D8).copy(alpha=0.075f+bass*0.035f),Offset(0f,poolY),Size(w,h-poolY))
            for(i in 0 until 7) {
                val x=(i+0.5f)*w/7f; val phase=time*2.1f+i*0.83f
                val radius=unit*(0.009f+bass*0.012f)*(0.72f+0.28f*sin(phase))
                drawOval(Color(0xFFBDE8F1).copy(alpha=0.10f+bass*0.11f),Offset(x-radius*1.8f,poolY-radius*0.35f),Size(radius*3.6f,radius*(0.45f+bass*0.2f)),style=Stroke(width=unit*0.0015f))
            }
        }
        JalaliSeason.WINTER -> {
            val top=h*0.925f
            val bank=Path().apply {
                moveTo(0f,h); lineTo(0f,top+h*0.018f)
                cubicTo(w*0.16f,top-h*0.008f,w*0.25f,top+h*0.022f,w*0.43f,top)
                cubicTo(w*0.62f,top-h*0.015f,w*0.78f,top+h*0.019f,w,top-h*0.004f)
                lineTo(w,h); close()
            }
            drawPath(bank,Color(0xFFEAF7FF).copy(alpha=0.88f))
            drawPath(bank,Color.White.copy(alpha=0.56f),style=Stroke(width=unit*0.0022f))
            drawRect(Color(0xFFBDE3F5).copy(alpha=0.075f),Offset(0f,0f),Size(w,h*0.055f))
            drawRect(Color(0xFFBDE3F5).copy(alpha=0.08f),Offset(0f,0f),Size(w*0.018f,h))
            drawRect(Color(0xFFBDE3F5).copy(alpha=0.08f),Offset(w*0.982f,0f),Size(w*0.018f,h))
            for(i in 0 until 6) {
                val x=w*(0.08f+i*0.167f); val y=h*(0.035f+(i%3)*0.012f)
                drawLine(Color.White.copy(alpha=0.18f),Offset(x,y),Offset(x+unit*0.018f,y+unit*0.012f),unit*0.0014f)
            }
        }
        JalaliSeason.SPRING -> {
            val band=unit*(0.006f+bass*0.009f); val top=h-band
            drawRect(Color(0xFFBDECF0).copy(alpha=0.075f+bass*0.035f),Offset(0f,top),Size(w,band))
            drawLine(Color(0xFFE9FFFF).copy(alpha=0.20f+bass*0.10f),Offset(0f,top),Offset(w,top),unit*0.0018f)
            for(i in 0 until 8) {
                val x=w*((i*0.173f+0.061f)%1f); val y=h*(0.16f+(i%4)*0.13f)
                val r=unit*(0.0035f+(i%3)*0.0012f)
                drawCircle(Color(0xFFB9E9EC).copy(alpha=0.11f),r*1.8f,Offset(x,y))
                drawCircle(Color(0xFFE8FFFF).copy(alpha=0.30f),r,Offset(x-r*0.22f,y-r*0.25f))
            }
            val shimmer=0.035f+0.025f*(0.5f+0.5f*sin(time*0.8f))
            for(i in 0 until 5) {
                val x=w*(i+0.5f)/5f
                drawLine(Color.White.copy(alpha=shimmer),Offset(x,top),Offset(x+unit*0.018f,top-unit*0.004f),unit*0.002f)
            }
        }
        JalaliSeason.SUMMER -> {
            val quietFade=(bass/0.12f).coerceIn(0f,1f)
            for(ribbon in 0 until 4) {
                val baseY=h*(0.952f+ribbon*0.009f)
                val path=Path().apply {
                    moveTo(0f,baseY)
                    for(step in 1..12) {
                        val x=w*step/12f
                        val wave=sin(time*(0.9f+ribbon*0.12f)+step*0.72f+ribbon)*unit*(0.0025f+bass*0.006f)
                        lineTo(x,baseY+wave)
                    }
                }
                drawPath(path,Color(0xFFFFD58A).copy(alpha=quietFade*(0.035f+bass*0.055f)*(1f-ribbon*0.13f)),style=Stroke(width=unit*(0.002f+bass*0.001f)))
            }
            for(i in 0 until 6) {
                val x=w*(i+0.5f)/6f; val shimmer=(0.5f+0.5f*sin(time*1.15f+i*0.91f))*quietFade
                drawLine(Color(0xFFFFE8B5).copy(alpha=shimmer*(0.035f+bass*0.07f)),Offset(x,h*0.94f),Offset(x+unit*0.012f,h*0.965f),unit*0.002f)
            }
        }
    }
}

private fun currentJalaliMonth(): Int {
    val calendar = GregorianCalendar(TimeZone.getDefault(), Locale.ROOT)
    return gregorianToJalali(calendar).month
}

private const val AUTO_SEASON_REFRESH_MS = 30L * 60L * 1000L
private const val MAX_FRAME_DELTA_NANOS = 50_000_000L
private const val NANOS_PER_SECOND = 1_000_000_000.0
private const val SMOOTHING_NANOS = 450_000_000.0
