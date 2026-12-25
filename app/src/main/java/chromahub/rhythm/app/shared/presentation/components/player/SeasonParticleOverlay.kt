/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package chromahub.rhythm.app.shared.presentation.components.player

import android.animation.ValueAnimator
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import chromahub.rhythm.app.shared.data.model.JalaliSeason
import chromahub.rhythm.app.shared.data.model.SeasonVisualizationMode
import chromahub.rhythm.app.shared.data.model.gregorianToJalali
import chromahub.rhythm.app.shared.data.model.resolvedSeason
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import androidx.compose.runtime.withFrameNanos
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.*
import kotlin.random.Random
import androidx.compose.ui.graphics.Canvas as BitmapCanvas

private enum class SpriteSeason(
    val top: Color, val bottom: Color, val palette: List<Color>,
    val groundGlow: Color, val groundMax: Int, private val count: Int
) {
    SPRING(Color(0xFFF8CFDD), Color(0xFFBFE3BC),
        listOf(Color(0xFFF48FB1), Color(0xFFF8A9C2), Color(0xFFFFC4D6)), Color(0xFF81C784), 24, 60),
    SUMMER(Color(0xFFF6E7A1), Color(0xFF5E9B55),
        listOf(Color(0xFFFFC107), Color(0xFFFFD54F), Color(0xFFD4E157)), Color.Transparent, 0, 55),
    AUTUMN(Color(0xFFE9A15B), Color(0xFF7A5241),
        listOf(Color(0xFFC0481B), Color(0xFFE07B16), Color(0xFF9E2F14), Color(0xFFE5A50F)), Color(0xFFFFB74D), 36, 65),
    // Deeper than "pale blue" so that white snow stays visible
    WINTER(Color(0xFF6F93BD), Color(0xFFC3DAF0),
        listOf(Color.White, Color(0xFFEAF6FF)), Color.White, 48, 130);

    fun defaultParticleCount() = count
}

private val GlassWaterTint = Color(0xFFB3D9FF)

// ───────────── Sprites: drawn once, then only moved each frame ─────────────

private fun sprite(px: Int, block: DrawScope.() -> Unit): ImageBitmap {
    val image = ImageBitmap(px, px)
    CanvasDrawScope().draw(
        Density(1f), LayoutDirection.Ltr, BitmapCanvas(image),
        Size(px.toFloat(), px.toFloat()), block
    )
    return image
}

private fun petal(c: Color) = sprite(96) {
    val p = Path().apply {
        moveTo(48f, 90f)
        cubicTo(14f, 70f, 6f, 24f, 34f, 8f)
        quadraticBezierTo(43f, 6f, 48f, 18f)      // notch of a cherry petal
        quadraticBezierTo(54f, 6f, 64f, 9f)
        cubicTo(90f, 28f, 80f, 70f, 48f, 90f)
    }
    drawPath(p, Brush.verticalGradient(listOf(lerp(c, Color.White, .55f), c)))
    drawOval(Color.White.copy(alpha = .35f), Offset(30f, 22f), Size(22f, 36f))
    drawLine(lerp(c, Color(0xFF9C2F5C), .4f).copy(alpha = .5f), Offset(48f, 86f), Offset(46f, 30f), 1.6f)
}

private fun leaf(c: Color) = sprite(96) {
    val dark = lerp(c, Color(0xFF3E1F0D), .55f)
    val body = Path().apply {   // deliberately asymmetric
        moveTo(50f, 4f)
        cubicTo(66f, 18f, 90f, 38f, 76f, 60f)
        cubicTo(72f, 72f, 60f, 78f, 48f, 80f)
        cubicTo(30f, 76f, 12f, 66f, 18f, 46f)
        cubicTo(22f, 28f, 40f, 22f, 50f, 4f)
    }
    drawPath(body, Brush.linearGradient(listOf(lerp(c, Color(0xFFFFE082), .4f), c, lerp(c, dark, .35f)),
        Offset(20f, 10f), Offset(80f, 82f)))
    drawPath(body, dark.copy(alpha = .8f), style = Stroke(1.8f))
    val rib = Path().apply { moveTo(48f, 80f); quadraticBezierTo(55f, 44f, 50f, 8f) }
    drawPath(rib, dark, style = Stroke(2.2f, cap = StrokeCap.Round))
    // 4 vein pairs, spacing grows toward the tip
    floatArrayOf(70f, 60f, 47f, 31f).forEachIndexed { i, y ->
        val reach = 24f - i * 4f
        drawLine(dark.copy(alpha = .55f), Offset(51f, y), Offset(51f + reach, y - 11f), 1.3f, StrokeCap.Round)
        drawLine(dark.copy(alpha = .55f), Offset(51f, y), Offset(51f - reach, y - 9f), 1.3f, StrokeCap.Round)
    }
    drawLine(dark, Offset(48f, 79f), Offset(43f, 94f), 3.5f, StrokeCap.Round)
}

private fun pollen(c: Color) = sprite(64) {
    for (i in 8 downTo 1) drawCircle(c.copy(alpha = .09f), i * 4f)   // soft halo
    drawCircle(Color.White, 5f)
}

private fun flake(c: Color) = sprite(64) {
    for (i in 0 until 6) rotate(i * 60f) {
        drawLine(c, center, Offset(32f, 4f), 3f, StrokeCap.Round)
        for (y in intArrayOf(19, 11)) {
            val len = if (y == 19) 10f else 7f
            val o = Offset(32f, y.toFloat())
            drawLine(c, o, Offset(32f - len * .866f, y - len * .5f), 2f, StrokeCap.Round)
            drawLine(c, o, Offset(32f + len * .866f, y - len * .5f), 2f, StrokeCap.Round)
        }
    }
    drawCircle(c, 5f)
    drawCircle(Color.White, 2.5f)
}

/** Water lens: shaded on top, bright at the bottom, thin rim, specular dot. */
private fun waterDrop() = sprite(96) {
    val at = Offset(20f, 6f)
    val s = Size(56f, 82f)
    drawOval(Color(0x33001828), Offset(23f, 11f), s)   // contact shadow
    drawOval(Brush.verticalGradient(listOf(Color(0x66355070), Color(0x44B3D9FF), Color(0xCCF4FBFF)), 6f, 88f), at, s)
    drawOval(Color(0x77405870), at, s, style = Stroke(2.5f))
    drawOval(Color.White, Offset(31f, 18f), Size(13f, 18f))
    drawCircle(Color.White.copy(alpha = .8f), 4f, Offset(58f, 70f))
}

// ───────────── Simulation (everything preallocated) ─────────────

private const val FALLING = 0
private const val STUCK = 1
private const val SLIDING = 2

private class Particle {
    var x = 0f; var y = 0f; var depth = 1f; var size = 0f
    var speed = 0f; var angle = 0f; var spin = 0f; var flip = 0f; var phase = 0f
    var color = 0; var mode = FALLING; var timer = 0f; var vx = 0f; var vy = 0f
}

private class Drop {
    var x = 0f; var y = 0f; var r = 0f; var v = 0f; var terminal = 0f
    var hold = 0f; var age = 0f; var phase = 0f; var startY = 0f
    var vx = 0f; var adhesion = 0f; var impact = 0f
}

private class Settled { var x = 0f; var y = 0f; var size = 0f; var angle = 0f; var color = 0 }

private class FrameContext { var dt = 0f; var time = 0f; var amp = 0f; var wind = 0f }

private class Scene(
    val season: SpriteSeason, val w: Float, val h: Float, val density: Float, count: Int
) {
    val rng = Random(System.nanoTime())
    val ctx = FrameContext()
    val sprites = Array(season.palette.size) {
        val c = season.palette[it]
        when (season) {
            SpriteSeason.SPRING -> petal(c)
            SpriteSeason.SUMMER -> pollen(c)
            SpriteSeason.AUTUMN -> leaf(c)
            SpriteSeason.WINTER -> flake(c)
        }
    }
    val drop = if (season == SpriteSeason.SPRING) waterDrop() else null

    // Sorted far → near so close particles overlap distant ones
    val particles = Array(count) { Particle().also { p -> spawn(p, true) } }
        .apply { sortBy { it.depth } }

    val ground = Array(season.groundMax) { Settled() }   // ring buffer
    var groundSize = 0
    private var groundNext = 0

    val drops = Array(if (drop != null) 15 else 0) { Drop().also { d -> spawn(d) } }
    // Tiny static beads that make the glass look wet: x, y, radius
    val beads = FloatArray(if (drop != null) 270 else 0) {
        when (it % 3) {
            0 -> rng.nextFloat() * w
            1 -> rng.nextFloat() * h
            else -> (1f + rng.nextFloat().pow(3) * 3f) * density
        }
    }
    val rain = FloatArray(if (drop != null) 40 else 0) { rng.nextFloat() * if (it % 2 == 0) w else h }

    private fun spawn(p: Particle, anywhere: Boolean) {
        p.x = rng.nextFloat() * w
        p.y = if (anywhere) rng.nextFloat() * h else -60f
        if (anywhere) p.depth = .35f + rng.nextFloat() * .65f   // fixed to keep draw order
        val base = when (season) {
            SpriteSeason.SPRING -> 20f; SpriteSeason.SUMMER -> 26f; SpriteSeason.AUTUMN -> 36f; SpriteSeason.WINTER -> 17f
        }
        p.size = base * density * p.depth * (.75f + rng.nextFloat() * .5f)
        p.speed = h * p.depth * (.06f + rng.nextFloat() * .05f) * if (season == SpriteSeason.AUTUMN) 1.4f else 1f
        p.angle = rng.nextFloat() * 360f
        p.spin = (rng.nextFloat() - .5f) * if (season == SpriteSeason.WINTER) 40f else 120f
        p.flip = rng.nextFloat() * 6.28f
        p.phase = rng.nextFloat() * 6.28f
        p.color = rng.nextInt(season.palette.size)
        p.mode = FALLING
        p.timer = 2f + rng.nextFloat() * 3f
    }

    private fun spawn(d: Drop) {
        d.x = rng.nextFloat() * w
        d.y = rng.nextFloat() * h * .7f
        d.startY = d.y
        d.r = (5f + rng.nextFloat() * 6f) * density
        d.v = 0f
        d.vx = 0f
        d.terminal = h * (.08f + rng.nextFloat() * .1f)
        d.hold = .8f + rng.nextFloat() * 5.2f // surface tension holds the bead before it releases
        d.adhesion = .72f + rng.nextFloat() * .25f
        d.impact = .35f + rng.nextFloat() * .65f
        d.age = 0f
        d.phase = rng.nextFloat() * 6.28f
    }

    private fun settle(p: Particle) {
        if (ground.isEmpty()) return
        val g = ground[groundNext]
        g.x = p.x.coerceIn(0f, w)
        g.y = h - (4f + rng.nextFloat() * 30f) * density
        g.size = p.size
        g.angle = 70f + rng.nextFloat() * 40f
        g.color = p.color
        groundNext = (groundNext + 1) % ground.size
        groundSize = minOf(groundSize + 1, ground.size)
    }

    fun update(dt: Float, amplitude: Float) {
        ctx.dt = dt
        ctx.time += dt
        // Fast attack, slow release: beats are felt without jitter
        val target = amplitude.coerceIn(0f, 1f)
        ctx.amp += (target - ctx.amp) * min(1f, dt * if (target > ctx.amp) 12f else 3f)
        // Wind = two out-of-phase sines, strengthened by the music
        ctx.wind = (sin(ctx.time * .5f) * .65f + sin(ctx.time * 1.7f + 1.3f) * .35f) * (1f + ctx.amp * 2f)
        for (p in particles) move(p)
        for (d in drops) {
            d.age += dt
            if (d.age > d.hold) {
                // A released bead accelerates under gravity, then settles at a size-dependent
                // terminal speed; adhesion and music-driven airflow create subtle glass drift.
                val release = ((d.age - d.hold) / 1.1f).coerceIn(0f, 1f)
                val gravity = h * (.19f + ctx.amp * .035f) * (1f - d.adhesion * .35f)
                d.v = min(d.terminal * (1f + ctx.amp * .22f), d.v + gravity * dt * release)
                val airflow = sin(ctx.time * .7f + d.phase) * .16f + ctx.wind * .035f
                d.vx += (airflow * h - d.vx * (1.4f + d.adhesion)) * dt
                d.x += d.vx * dt + sin(d.y / (22f * density) + d.phase) * d.v * .055f * dt
                d.y += d.v * dt
            } else {
                // Tiny impact settling and capillary creep before the droplet begins to slide.
                d.impact *= (1f - dt * 1.8f).coerceAtLeast(.0f)
                d.x += sin(ctx.time * .8f + d.phase) * d.impact * density * .12f * dt
            }
            if (d.y > h + 40f || d.x < -d.r * 4f || d.x > w + d.r * 4f) spawn(d)
        }
        for (i in rain.indices step 2) {
            rain[i + 1] += h * (1.1f + (i % 6) * .1f) * (1f + ctx.amp) * dt
            if (rain[i + 1] > h + 60f) {
                rain[i] = rng.nextFloat() * w
                rain[i + 1] = -40f
            }
        }
    }

    private fun move(p: Particle) {
        val dt = ctx.dt
        val boost = 1f + ctx.amp * 1.8f
        when (p.mode) {
            STUCK -> {   // released by timer or by a strong gust
                p.timer -= dt
                if (p.timer <= 0f || abs(ctx.wind) > 1.7f) {
                    p.mode = SLIDING
                    p.vx = w * (.35f + rng.nextFloat() * .15f) * if (ctx.wind >= 0) 1f else -1f
                    p.vy = h * (.15f + rng.nextFloat() * .07f)
                }
                return
            }
            SLIDING -> {
                p.x += p.vx * dt
                p.y += p.vy * dt
                p.angle += p.vx / w * 220f * dt
                if (p.x < -80f || p.x > w + 80f) spawn(p, false)   // side exit: no pile
                else if (p.y > h + 30f) { settle(p); spawn(p, false) }
                return
            }
        }
        val sway = sin(ctx.time * 1.4f + p.phase)
        if (season == SpriteSeason.SUMMER) {
            p.x += (sway * 18f + ctx.wind * 6f) * density * p.depth * boost * dt
            p.y += cos(ctx.time * .8f + p.phase) * 16f * density * p.depth * boost * dt
        } else {
            p.x += (sway * 26f + ctx.wind * if (season == SpriteSeason.WINTER) 22f else 45f) * density * p.depth * dt
            p.y += p.speed * boost * (1f + .25f * sin(ctx.time * 2.1f + p.phase)) * dt
        }
        p.angle += p.spin * boost * dt
        p.flip += (.8f + p.depth) * boost * dt

        if (p.x < -80f) p.x = w + 80f else if (p.x > w + 80f) p.x = -80f
        if (season == SpriteSeason.SUMMER) {
            if (p.y < -80f) p.y = h + 30f else if (p.y > h + 30f) p.y = -80f
            return
        }
        if (p.y > h + 30f) { settle(p); spawn(p, false); return }

        if (season == SpriteSeason.AUTUMN) {
            p.timer -= dt
            if (p.timer <= 0f) {
                if (p.y > h * .3f && p.y < h * .9f && rng.nextFloat() < .2f) {
                    p.mode = STUCK
                    p.timer = 1.2f + rng.nextFloat() * 1.3f
                } else p.timer = 2f + rng.nextFloat() * 3f
            }
        }
    }
}

// ───────────── Drawing ─────────────

private fun DrawScope.stamp(
    image: ImageBitmap, x: Float, y: Float, sx: Float, sy: Float, angle: Float, alpha: Float
) {
    val half = image.width / 2f
    withTransform({
        translate(x, y)
        rotate(angle, Offset.Zero)
        scale(sx / image.width, sy / image.width, Offset.Zero)
    }) { drawImage(image, Offset(-half, -half), alpha = alpha) }
}

private fun DrawScope.drawScene(s: Scene) {
    val d = s.density

    for (i in 0 until s.groundSize) {
        val g = s.ground[i]
        if (s.season == SpriteSeason.WINTER) {
            drawOval(Color.White, Offset(g.x - g.size, g.y), Size(g.size * 2f, g.size * .65f), alpha = .8f)
        } else withTransform({
            translate(g.x, g.y)
            scale(1f, .45f, Offset.Zero)   // lying flat, seen in perspective
        }) { stamp(s.sprites[g.color], 0f, 0f, g.size, g.size, g.angle, .85f) }
    }

    for (i in s.rain.indices step 2) {
        val x = s.rain[i]
        val y = s.rain[i + 1]
        drawLine(Color.White, Offset(x + 3f * d, y - 24f * d), Offset(x, y), d, alpha = .45f)
    }

    for (p in s.particles) {
        val fade = if (s.season == SpriteSeason.SUMMER || p.mode != FALLING) 1f
        else minOf(p.y / 120f, (s.h - p.y) / 80f).coerceIn(0f, 1f)
        var alpha = (.3f + .7f * p.depth) * fade
        if (s.season == SpriteSeason.SUMMER) alpha *= .75f + .25f * sin(s.ctx.time * 2f + p.phase)   // twinkle
        if (alpha <= .01f) continue

        // Narrowing the width fakes a 3D tumble
        val tumbles = p.mode == FALLING && (s.season == SpriteSeason.SPRING || s.season == SpriteSeason.AUTUMN)
        val sx = if (tumbles) p.size * (.3f + .7f * abs(cos(p.flip))) else p.size

        if (p.mode == STUCK) {
            drawCircle(GlassWaterTint, p.size * .65f, Offset(p.x, p.y), alpha = .28f)
        }
        stamp(s.sprites[p.color], p.x, p.y, sx, p.size, p.angle, alpha)

        if (s.season == SpriteSeason.SUMMER && p.depth > .65f) {
            val len = p.size * .28f
            drawLine(Color.White, Offset(p.x - len, p.y), Offset(p.x + len, p.y), d, alpha = alpha * .7f)
            drawLine(Color.White, Offset(p.x, p.y - len), Offset(p.x, p.y + len), d, alpha = alpha * .7f)
        }
    }

    // Glass layer: always on top
    val drop = s.drop ?: return
    for (i in s.beads.indices step 3) {
        val size = s.beads[i + 2] * 2.4f
        stamp(drop, s.beads[i], s.beads[i + 1], size, size, 0f, .65f)
    }
    for (g in s.drops) {
        val a = (g.age / .4f).coerceAtMost(1f)
        val trail = min(g.y - g.startY, 110f * d)
        if (trail > 1f) {
            val end = Offset(g.x, g.y - g.r)
            drawLine(GlassWaterTint, Offset(g.x, g.y - trail), end, g.r * .7f, StrokeCap.Round, alpha = a * .2f)
            drawLine(Color.White, Offset(g.x, g.y - trail * .5f), end, g.r * .25f, StrokeCap.Round, alpha = a * .3f)
            stamp(drop, g.x, g.y - trail * .8f, g.r, g.r, 0f, a * .8f)
        }
        val stretch = 1f + g.v / g.terminal * .25f
        stamp(drop, g.x, g.y, g.r * 2.8f, g.r * 2.8f * stretch, 0f, a)
    }
}


private fun currentJalaliMonth(): Int {
    val calendar = GregorianCalendar(TimeZone.getDefault(), Locale.ROOT)
    return gregorianToJalali(calendar).month
}

private fun JalaliSeason.toSpriteSeason(): SpriteSeason = when (this) {
    JalaliSeason.SPRING -> SpriteSeason.SPRING
    JalaliSeason.SUMMER -> SpriteSeason.SUMMER
    JalaliSeason.AUTUMN -> SpriteSeason.AUTUMN
    JalaliSeason.WINTER -> SpriteSeason.WINTER
}

@Composable
private fun rememberSystemAnimationsEnabled(): Boolean {
    val context = LocalContext.current
    var enabled by remember(context) { mutableStateOf(readSystemAnimationsEnabled(context)) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled = readSystemAnimationsEnabled(context)
            }
        }
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        context.contentResolver.registerContentObserver(uri, false, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    return enabled
}

private fun readSystemAnimationsEnabled(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        ValueAnimator.areAnimatorsEnabled()
    } else {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) > 0f
    }

/**
 * Optional transparent seasonal particle layer for Rhythm's existing player screens.
 * The original public parameters remain intact; drawSky is additive and defaults to false
 * so existing album art and the active player background remain visible.
 */
@Composable
fun SeasonParticleOverlay(
    mode: SeasonVisualizationMode,
    isPlaying: Boolean,
    hasActiveTrack: Boolean,
    modifier: Modifier = Modifier,
    amplitudeProvider: StateFlow<Float>? = null,
    drawSky: Boolean = false
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val animationsEnabled = rememberSystemAnimationsEnabled()
    var started by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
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
            while (isActive) {
                delay(30L * 60L * 1000L)
                month = currentJalaliMonth()
            }
        }
    }

    val season = resolvedSeason(mode, month)
    val suppliedAmplitude by (amplitudeProvider?.collectAsState(initial = 0f)
        ?: remember { mutableFloatStateOf(0f) })
    val latestAmplitude by rememberUpdatedState(
        if (isPlaying) suppliedAmplitude.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f else 0f
    )
    // Pausing silences the audio response but does not stop the natural seasonal motion.
    val runAnimation = mode != SeasonVisualizationMode.OFF && started &&
        animationsEnabled && hasActiveTrack

    if (runAnimation && season != null) {
        Crossfade(
            targetState = season,
            modifier = modifier,
            animationSpec = tween(900),
            label = "seasonParticleCrossfade"
        ) { selected ->
            SpriteSeasonalBackground(
                season = selected.toSpriteSeason(),
                modifier = Modifier.fillMaxSize(),
                amplitude = latestAmplitude,
                drawSky = drawSky,
                runAnimation = runAnimation
            )
        }
    }
}

@Composable
private fun SpriteSeasonalBackground(
    season: SpriteSeason,
    modifier: Modifier,
    amplitude: Float,
    drawSky: Boolean,
    runAnimation: Boolean
) {
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current.density
    val latestAmplitude by rememberUpdatedState(amplitude)
    val frame = remember { mutableLongStateOf(0L) }
    val scene = remember(season, canvasSize, density) {
        if (canvasSize.width == 0 || canvasSize.height == 0) null
        else Scene(
            season,
            canvasSize.width.toFloat(),
            canvasSize.height.toFloat(),
            density,
            season.defaultParticleCount()
        )
    }
    val sky = remember(season) { Brush.verticalGradient(listOf(season.top, season.bottom)) }
    val glow = remember(season, canvasSize) {
        Brush.verticalGradient(
            listOf(Color.Transparent, season.groundGlow.copy(alpha = .15f)),
            startY = canvasSize.height * .8f,
            endY = canvasSize.height.toFloat()
        )
    }

    LaunchedEffect(scene, runAnimation) {
        val activeScene = scene ?: return@LaunchedEffect
        if (!runAnimation) {
            frame.longValue = 0L
            return@LaunchedEffect
        }
        var previous = 0L
        while (isActive) {
            val now = withFrameNanos { it }
            if (previous != 0L) {
                activeScene.update(
                    ((now - previous) / 1_000_000_000f).coerceAtMost(.05f),
                    latestAmplitude
                )
            }
            previous = now
            frame.longValue = now
        }
    }

    Canvas(modifier.fillMaxSize().clipToBounds().onSizeChanged { canvasSize = it }) {
        frame.longValue
        if (drawSky) {
            drawRect(sky)
            if (season != SpriteSeason.SUMMER) drawRect(glow)
        }
        scene?.let { drawScene(it) }
    }
}
