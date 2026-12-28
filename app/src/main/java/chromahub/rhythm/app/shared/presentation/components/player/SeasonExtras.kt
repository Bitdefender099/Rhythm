package chromahub.rhythm.app.shared.presentation.components.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.*
import kotlin.random.Random
import androidx.compose.ui.graphics.Canvas as BitmapCanvas

private fun bake(w: Int, h: Int, block: DrawScope.() -> Unit): ImageBitmap {
    val image = ImageBitmap(w, h)
    CanvasDrawScope().draw(
        Density(1f), LayoutDirection.Ltr, BitmapCanvas(image), Size(w.toFloat(), h.toFloat()), block
    )
    return image
}

/** Season-specific layers. season: 0 spring, 1 summer, 2 autumn, 3 winter. */
internal class SeasonExtras(
    private val season: Int, private val w: Float, private val h: Float, private val d: Float
) {
    private val rng = Random(System.nanoTime())
    private var time = 0f
    private var amp = 0f
    private var slow = 0f
    private var cooldown = 0f
    private var beat = false
    private val path = Path()
    private fun r() = rng.nextFloat()

    // ── Spring: water pool ──
    private val columns = 72
    private val level = FloatArray(columns)
    private val speed = FloatArray(columns)
    private val splash = FloatArray(70 * 5)          // x, y, vx, vy, life
    private var nextSplash = 0
    private val water = Brush.verticalGradient(
        listOf(Color(0x99BFE6FF), Color(0x884A90C8), Color(0xAA16466E)), h * .84f, h
    )

    // ── Spring: wet glass ──
    private val drop = if (season == 0) bake(64, 64) {
        drawCircle(Color(0x55001422), 27f, Offset(34f, 35f))
        drawCircle(Brush.verticalGradient(listOf(Color(0x99102A40), Color(0x33A0D0F0), Color(0xEEF2FCFF)), 6f, 58f), 26f, Offset(32f, 32f))
        drawCircle(Color(0x88213A50), 26f, Offset(32f, 32f), style = Stroke(2.5f))
        drawOval(Color.White, Offset(19f, 13f), Size(13f, 9f))
    } else null
    private val beads = FloatArray(if (season == 0) 240 * 3 else 0) {
        when (it % 3) { 0 -> r() * w; 1 -> r() * h; else -> (1.2f + r().pow(4) * 7f) * d }
    }
    private val runners = if (season == 0) 7 else 0
    private val trailX = Array(runners) { FloatArray(36) }
    private val trailY = Array(runners) { FloatArray(36) }
    private val runX = FloatArray(runners)
    private val runY = FloatArray(runners)
    private val runV = FloatArray(runners)
    private val runSize = FloatArray(runners)
    private var trailClock = 0f

    // ── Winter: frost and cracks ──
    private val frost = if (season == 3) bakeFrost() else null
    private var frostAlpha = 0f
    private var hits = 0
    private var lastHit = 0f
    private val rays = 11
    private val points = 6
    private val crack = FloatArray(3 * rays * points * 2)
    private val shards = FloatArray(46 * 6)          // x, y, vx, vy, size, angle
    private var shardTime = 0f

    // ── Summer ──
    private val blades = FloatArray(if (season == 1) 80 * 3 else 0) {
        when (it % 3) { 0 -> (it / 3 + r()) * w / 80f; 1 -> h * (.07f + r() * .11f); else -> r() * 6.28f }
    }
    private val flies = FloatArray(if (season == 1) 22 * 3 else 0) {
        when (it % 3) { 0 -> r() * w; 1 -> h * (.35f + r() * .6f); else -> r() * 6.28f }
    }
    private val glow = if (season == 1) bake(64, 64) {
        for (i in 10 downTo 1) drawCircle(Color(0xFFFFE27A).copy(alpha = .07f), i * 3.2f)
        drawCircle(Color(0xFFFFFBE0), 4f)
    } else null

    init { for (i in 0 until runners) respawnRunner(i) }

    private fun respawnRunner(i: Int) {
        runX[i] = r() * w
        runY[i] = -r() * h * .3f
        runSize[i] = (7f + r() * 7f) * d
        runV[i] = 0f
        trailX[i].fill(runX[i])
        trailY[i].fill(runY[i])
    }

    private fun bakeFrost(): ImageBitmap {
        val bw = max(1, (w / 2).toInt())
        val bh = max(1, (h / 2).toInt())
        return bake(bw, bh) {
            fun fern(x: Float, y: Float, angle: Float, length: Float, depth: Int) {
                val ex = x + cos(angle) * length
                val ey = y + sin(angle) * length
                drawLine(Color.White.copy(alpha = .18f + depth * .14f), Offset(x, y), Offset(ex, ey), depth * .7f + .5f)
                if (depth == 0) return
                for (k in 1..4) {
                    val t = k / 5f
                    val child = length * (.48f - t * .22f)
                    fern(x + (ex - x) * t, y + (ey - y) * t, angle - 1.05f, child, depth - 1)
                    fern(x + (ex - x) * t, y + (ey - y) * t, angle + 1.05f, child, depth - 1)
                }
            }
            repeat(70) {
                val side = it % 4
                val x = when (side) { 0 -> 0f; 1 -> size.width; else -> r() * size.width }
                val y = when (side) { 2 -> 0f; 3 -> size.height; else -> r() * size.height }
                val toCenter = atan2(size.height / 2 - y, size.width / 2 - x)
                fern(x, y, toCenter + (r() - .5f) * 1.6f, size.width * (.07f + r() * .17f), 2)
            }
        }
    }

    fun update(dt: Float, amplitude: Float) {
        time += dt
        amp = amplitude
        slow += (amp - slow) * min(1f, dt * 1.5f)
        cooldown -= dt
        beat = cooldown <= 0f && amp > .25f && amp - slow > .1f
        if (beat) cooldown = if (season == 3) 1.6f else .28f
        when (season) {
            0 -> updateSpring(dt)
            3 -> updateWinter(dt)
        }
    }

    private fun updateSpring(dt: Float) {
        if (r() < dt * 14f) speed[rng.nextInt(columns)] += (18f + r() * 30f) * d
        if (beat) {
            val c = 3 + rng.nextInt(columns - 6)
            for (k in -3..3) speed[c + k] -= (150f + amp * 260f) * d * (1f - abs(k) / 4f)
            repeat(14) {
                val i = nextSplash * 5
                splash[i] = c * w / (columns - 1)
                splash[i + 1] = h * .9f
                splash[i + 2] = (r() - .5f) * 190f * d
                splash[i + 3] = -(110f + r() * 300f * amp) * d
                splash[i + 4] = 1f
                nextSplash = (nextSplash + 1) % 70
            }
        }
        // Wave equation: each column is pulled by its neighbours and damped
        for (i in 0 until columns) {
            val left = level[max(0, i - 1)]
            val right = level[min(columns - 1, i + 1)]
            speed[i] += ((left + right - 2 * level[i]) * 380f - level[i] * 18f) * dt
            speed[i] *= 1f - dt * 1.4f
        }
        for (i in 0 until columns) level[i] = (level[i] + speed[i] * dt).coerceIn(-h * .06f, h * .06f)
        for (i in splash.indices step 5) {
            if (splash[i + 4] <= 0f) continue
            splash[i + 3] += 620f * d * dt
            splash[i] += splash[i + 2] * dt
            splash[i + 1] += splash[i + 3] * dt
            splash[i + 4] -= dt * .9f
        }
        trailClock += dt
        val record = trailClock > .06f
        if (record) trailClock = 0f
        for (i in 0 until runners) {
            // Stick and slip, like real water on glass
            if (r() < dt * 1.6f) runV[i] = h * (.02f + r() * .26f)
            runV[i] *= 1f - dt * .9f
            runY[i] += (runV[i] * (1f + amp) + 5f * d) * dt
            runX[i] += sin(runY[i] / (23f * d) + i) * runV[i] * .09f * dt
            if (record) {
                for (k in 35 downTo 1) { trailX[i][k] = trailX[i][k - 1]; trailY[i][k] = trailY[i][k - 1] }
                trailX[i][0] = runX[i]
                trailY[i][0] = runY[i]
            }
            for (b in beads.indices step 3) {   // a running drop wipes the beads it meets
                if (abs(beads[b] - runX[i]) < runSize[i] && abs(beads[b + 1] - runY[i]) < runSize[i]) {
                    beads[b] = r() * w
                    beads[b + 1] = r() * h
                    beads[b + 2] = d * 1.2f
                }
            }
            if (runY[i] > h + 40f) respawnRunner(i)
        }
        for (b in 2 until beads.size step 3) if (beads[b] < 3.5f * d) beads[b] += dt * .12f * d
    }

    private fun updateWinter(dt: Float) {
        if (shardTime > 0f) {
            shardTime -= dt
            for (i in shards.indices step 6) {
                shards[i + 3] += 900f * d * dt
                shards[i] += shards[i + 2] * dt
                shards[i + 1] += shards[i + 3] * dt
                shards[i + 5] += shards[i + 2] * dt * .4f
            }
            return
        }
        frostAlpha = min(1f, frostAlpha + dt / 14f)
        lastHit += dt
        // Music beats crack the ice; a slow timer is the fallback when no level arrives
        if (frostAlpha < .55f || !(beat || lastHit > 25f)) return
        lastHit = 0f
        if (hits == 3) {
            for (i in shards.indices step 6) {
                shards[i] = r() * w
                shards[i + 1] = r() * h
                shards[i + 2] = (r() - .5f) * 200f * d
                shards[i + 3] = -r() * 160f * d
                shards[i + 4] = (10f + r() * 34f) * d
                shards[i + 5] = r() * 360f
            }
            shardTime = 2.2f
            hits = 0
            frostAlpha = 0f
            return
        }
        val cx = w * (.15f + r() * .7f)
        val cy = h * (.15f + r() * .7f)
        for (ray in 0 until rays) {
            var x = cx
            var y = cy
            val angle = ray * 6.283f / rays + r() * .4f
            for (p in 0 until points) {
                val i = ((hits * rays + ray) * points + p) * 2
                crack[i] = x
                crack[i + 1] = y
                val a = angle + (r() - .5f) * .9f
                val len = (18f + r() * 38f) * d
                x += cos(a) * len
                y += sin(a) * len
            }
        }
        hits++
    }

    fun draw(scope: DrawScope) = with(scope) {
        when (season) {
            0 -> drawSpring()
            1 -> drawSummer()
            3 -> drawWinter()
            else -> Unit
        }
    }

    private fun DrawScope.drawSpring() {
        for (k in 0 until 26) {   // fine rain
            val x = (k * .618f % 1f) * w
            val y = ((time * (1.1f + k % 5 * .12f) + k * .37f) % 1f) * h * .92f
            drawLine(Color.White, Offset(x, y), Offset(x - 2f * d, y + 18f * d), d, alpha = .3f)
        }
        val base = h * .91f
        path.reset()
        path.moveTo(0f, h)
        for (i in 0 until columns) {
            val x = i * w / (columns - 1)
            val ripple = sin(time * 2.6f + i * .38f) * 2.5f * d + sin(time * 4.1f - i * .71f) * (1f + amp * 4f) * d
            path.lineTo(x, base + level[i] + ripple)
        }
        path.lineTo(w, h)
        path.close()
        drawPath(path, water)
        drawPath(path, Color.White, alpha = .55f, style = Stroke(1.6f * d))
        for (i in splash.indices step 5) {
            val life = splash[i + 4]
            if (life <= 0f || splash[i + 1] > base + 20f * d) continue
            drawCircle(Color(0xFFE5F6FF), (1f + life * 2.6f) * d, Offset(splash[i], splash[i + 1]), alpha = life.coerceAtMost(.85f))
        }
        val image = drop ?: return
        for (b in beads.indices step 3) stamp(image, beads[b], beads[b + 1], beads[b + 2] * 2f, 1f, .8f)
        for (i in 0 until runners) {
            val width = runSize[i]
            for (k in 1 until 36) {
                val fade = 1f - k / 36f
                val from = Offset(trailX[i][k - 1], trailY[i][k - 1])
                val to = Offset(trailX[i][k], trailY[i][k])
                drawLine(Color(0xFF17344D), from, to, width * .72f * fade, StrokeCap.Round, alpha = .13f * fade)
                drawLine(Color.White, from, to, width * .2f * fade, StrokeCap.Round, alpha = .42f * fade)
            }
            stamp(image, runX[i], runY[i], width * 1.5f, 1.3f, 1f)
        }
    }

    private fun DrawScope.stamp(image: ImageBitmap, x: Float, y: Float, size: Float, tall: Float, alpha: Float) {
        withTransform({
            translate(x, y)
            scale(size / image.width, size * tall / image.width, Offset.Zero)
        }) { drawImage(image, Offset(-image.width / 2f, -image.height / 2f), alpha = alpha) }
    }

    private fun DrawScope.drawSummer() {
        for (k in 0 until 6) {   // sun rays
            val a = 1.75f + k * .22f + sin(time * .25f + k) * .05f
            path.reset()
            path.moveTo(w * .95f, -h * .04f)
            path.lineTo(w * .95f + cos(a - .045f) * h * 1.2f, sin(a - .045f) * h * 1.2f)
            path.lineTo(w * .95f + cos(a + .045f) * h * 1.2f, sin(a + .045f) * h * 1.2f)
            path.close()
            drawPath(path, Color(0xFFFFE9A0), alpha = .06f + amp * .12f)
        }
        for (i in blades.indices step 3) {
            val x = blades[i]
            val length = blades[i + 1]
            val bend = sin(time * 1.6f + x / (60f * d) + blades[i + 2] * .2f) * (8f + amp * 34f) * d
            path.reset()
            path.moveTo(x - 3f * d, h)
            path.quadraticBezierTo(x, h - length * .6f, x + bend, h - length)
            path.quadraticBezierTo(x + 3f * d, h - length * .5f, x + 3f * d, h)
            path.close()
            drawPath(path, if (i % 2 == 0) Color(0xFF3F7D32) else Color(0xFF7FA83C), alpha = .85f)
        }
        val light = glow ?: return
        for (i in flies.indices step 3) {
            val p = flies[i + 2]
            val x = flies[i] + sin(time * .5f + p) * 40f * d
            val y = flies[i + 1] + cos(time * .7f + p * 1.7f) * 30f * d - amp * 26f * d
            val blink = (.55f + .45f * sin(time * 2.3f + p * 3f)) * (.7f + amp * .6f)
            stamp(light, x, y, 34f * d, 1f, blink.coerceIn(0f, 1f))
        }
        for (b in 0 until 4) {   // butterflies
            val x = w * (.5f + .42f * sin(time * (.17f + b * .03f) + b * 2.1f))
            val y = h * (.3f + .13f * b) + sin(time * 1.3f + b) * 30f * d - amp * 40f * d
            val open = .25f + .75f * abs(sin(time * (7f + b) + b))
            val s = (13f + b * 2f) * d
            val color = if (b % 2 == 0) Color(0xFFFF9F2E) else Color(0xFFFFD84D)
            for (side in -1..1 step 2) {
                val sx = side * open
                path.reset()
                path.moveTo(x, y)
                path.cubicTo(x + sx * s * .5f, y - s * 1.3f, x + sx * s * 1.6f, y - s, x + sx * s, y)
                path.cubicTo(x + sx * s * 1.3f, y + s * .7f, x + sx * s * .5f, y + s, x, y + s * .25f)
                path.close()
                drawPath(path, color, alpha = .9f)
                drawPath(path, Color(0xFF4A2508), alpha = .8f, style = Stroke(1.2f * d))
            }
            drawLine(Color(0xFF2E1A0A), Offset(x, y - s * .4f), Offset(x, y + s * .5f), 2f * d, StrokeCap.Round)
        }
    }

    private fun DrawScope.drawWinter() {
        val image = frost
        if (image != null && frostAlpha > 0f) {
            withTransform({ scale(w / image.width, h / image.height, Offset.Zero) }) {
                drawImage(image, Offset.Zero, alpha = frostAlpha * .9f)
            }
        }
        for (hit in 0 until hits) {
            for (ray in 0 until rays) {
                for (p in 1 until points) {
                    val i = ((hit * rays + ray) * points + p) * 2
                    val from = Offset(crack[i - 2], crack[i - 1])
                    val to = Offset(crack[i], crack[i + 1])
                    val width = (points - p) * .55f * d
                    drawLine(Color(0xFF12324D), from + Offset(d, d), to + Offset(d, d), width, alpha = .5f)
                    drawLine(Color.White, from, to, width, alpha = .9f)
                    if (p == 2 || p == 4) {   // ring cracks between neighbouring rays
                        val n = ((hit * rays + (ray + 1) % rays) * points + p) * 2
                        drawLine(Color.White, to, Offset(crack[n], crack[n + 1]), d, alpha = .45f)
                    }
                }
            }
        }
        if (shardTime <= 0f) return
        val fade = (shardTime / 2.2f).coerceIn(0f, 1f)
        for (i in shards.indices step 6) {
            val s = shards[i + 4]
            withTransform({
                translate(shards[i], shards[i + 1])
                rotate(shards[i + 5], Offset.Zero)
            }) {
                path.reset()
                path.moveTo(0f, -s)
                path.lineTo(s * .75f, s * .45f)
                path.lineTo(-s * .55f, s * .7f)
                path.close()
                drawPath(path, Color(0xFFCFE9FF), alpha = .45f * fade)
                drawPath(path, Color.White, alpha = .9f * fade, style = Stroke(d))
            }
        }
    }
}
