package com.cosmod.launcherglass.util

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * ColorOS supplies the window crop and its path. Project the outer rows of the
 * Genie spring model onto that crop, with an independent perspective envelope.
 */
internal class Ba31kGenieMotion {
    private val bounds = Spring()
    private val top = Spring()
    private val bottom = Spring()
    private var lastTime = Long.MIN_VALUE
    private var nominalDirection = 0.0
    private var destination = 0.0
    private var furthest = 0.0
    private var closeBlend = 0.0

    @Synchronized
    fun sample(openFraction: Double, iconLeft: Double, iconWidth: Double, iconRow: Double,
        strength: Double, response: Double, damping: Double, initialVelocity: Double,
        opening: Boolean, now: Long, tilt: Double = 0.0): AppWindowDeformation? {
        if (!openFraction.isFinite() || !iconLeft.isFinite() || !iconWidth.isFinite() ||
            !iconRow.isFinite() || !strength.isFinite() || !tilt.isFinite() || (strength <= 0 && tilt <= 0)) return null
        val minimized = 1 - openFraction.coerceIn(0.0, 1.0)
        val elapsed = if (lastTime == Long.MIN_VALUE) Double.POSITIVE_INFINITY else (now - lastTime) * 1e-9
        if (elapsed < 0) return null
        val fresh = elapsed > .25
        lastTime = now
        val nominal = if (opening) 0.0 else 1.0
        if (fresh || nominal != nominalDirection) {
            nominalDirection = nominal
            destination = nominal
            furthest = minimized
        } else {
            val direction = if (destination == 0.0) -1.0 else 1.0
            if ((minimized - furthest) * direction >= 0) {
                furthest = minimized
            } else if (abs(minimized - furthest) > .025 && minimized in .02.. .98) {
                destination = 1 - destination
                furthest = minimized
            }
        }
        if (fresh) {
            val start = if (abs(minimized - destination) < .002) destination else 1 - destination
            bounds.reset(start)
            top.reset(start)
            bottom.reset(start)
            val velocity = (destination - start) * (initialVelocity - 1) / response
            top.velocity = velocity
            bottom.velocity = velocity
            closeBlend = destination
        }

        val dt = if (fresh) 1.0 / 120 else elapsed.coerceAtMost(.05)
        val direction = if (destination == 0.0) -1.0 else 1.0
        val cropTrails = (minimized - bounds.position) * direction < -.018 &&
            bounds.velocity * direction >= -.001 && abs(minimized - destination) >= .001
        val step = followCrop(minimized, direction, response, damping, dt, fresh)
        bounds.advance(destination, response, damping, step)
        if (cropTrails) bounds.position = minimized
        val row = iconRow.coerceIn(-1.0, 1.0)
        val bias = if (row < 0) .75 * row else row
        val rowDelay = .5 * direction * bias
        top.advance(destination, response * (1 + rowDelay), damping, step)
        bottom.advance(destination, response * (1 - rowDelay), damping, step)
        // The interpolated profile follows a reversed gesture without a jump.
        closeBlend += (destination - closeBlend) * (1 - exp(-dt / .045))

        val fraction = 1 - minimized
        val openingTail = .20 * ease(minimized / .12) * ease((fraction - .50) / .35)
        val openEnvelope = ease(fraction / .22) * (ease(minimized / .68) + openingTail)
        val dock = AppGenieTrajectory.dockInfluence(row.toFloat()).toDouble()
        val closeEnvelope = ease(fraction / .19) * ease((.80 + .15 * dock - fraction) / (.51 + .14 * dock))
        val envelope = openEnvelope + (closeEnvelope - openEnvelope) * closeBlend
        // The dock-side edge stays planted as the window unfolds above it.
        val openingPitch = if (row < 0) .19 else .27
        val closingPitch = if (row < 0) .13 else .24 + .08 * dock
        // Preserve the saved slider range while keeping high values close to the reference.
        val extraTilt = (tilt - 1).coerceAtLeast(0.0)
        val tiltGain = tilt.coerceIn(0.0, 1.0) + .22 * extraTilt / (1 + extraTilt)
        val pitch = tiltGain * row * (openingPitch + (closingPitch - openingPitch) * closeBlend)
        val elastic = (strength * .14 * (bottom.position - top.position)).coerceIn(-.18, .18)
        val taper = ((pitch + elastic) * envelope).coerceIn(-.45, .45)
        if (abs(taper) < .0002) return null

        // Keep the side closest to the icon on the native path. Near the
        // center column, distribute the narrowing across both edges.
        val pivotX = ((iconLeft + iconWidth * .5 - .5) / .35 + .5).coerceIn(0.0, 1.0)
        val topWidth = 1 + taper.coerceAtMost(0.0)
        val bottomWidth = 1 - taper.coerceAtLeast(0.0)
        return AppWindowDeformation(0f, 0f, topWidth.toFloat(), bottomWidth.toFloat(),
            (pivotX + (.5 - pivotX) * topWidth).toFloat(),
            (pivotX + (.5 - pivotX) * bottomWidth).toFloat())
    }

    private fun followCrop(measured: Double, direction: Double, response: Double, damping: Double,
        dt: Double, fresh: Boolean): Double {
        if (abs(measured - destination) < .001 || bounds.velocity * direction < -.001) return dt
        val distance = (measured - bounds.position) * direction
        if (distance <= 0) return if (distance > -.018) 0.0 else dt
        var low = 0.0
        var high = if (fresh) 3 * response else maxOf(.10, 4 * dt)
        if ((bounds.evaluate(destination, response, damping, high) - measured) * direction < 0) return dt
        repeat(14) {
            val at = (low + high) * .5
            if ((bounds.evaluate(destination, response, damping, at) - measured) * direction < 0) low = at
            else high = at
        }
        return (low + high) * .5
    }

    companion object {
        fun ease(value: Double): Double {
            val t = value.coerceIn(0.0, 1.0)
            return t * t * (3 - 2 * t)
        }

        fun droplet(fraction: Double, opening: Boolean, strength: Double): Float {
            val release = if (opening) .86 else .76
            return (.24 * strength * ease(fraction / .11) * ease((release - fraction) / .54)).toFloat()
        }

        fun backdrop(openFraction: Double, opening: Boolean): Double {
            val progress = if (opening) openFraction else 1 - openFraction
            val appear = if (opening) .16 else .22
            val disappear = if (opening) .10 else .20
            return ease(progress / appear) * ease((1 - progress) / disappear)
        }
    }

    internal class Spring(var position: Double = 0.0, var velocity: Double = 0.0) {
        private var evaluatedVelocity = 0.0

        fun reset(value: Double) {
            position = value
            velocity = 0.0
        }

        fun evaluate(target: Double, response: Double, damping: Double, seconds: Double): Double {
            val omega = 2 * PI / response
            val displacement = position - target
            val decayRate = omega * damping
            if (damping > 1.0) {
                val root = omega * sqrt(damping * damping - 1)
                val slow = root - decayRate
                val fast = -root - decayRate
                val slowStart = (velocity - fast * displacement) / (slow - fast)
                val a = slowStart * exp(slow * seconds)
                val b = (displacement - slowStart) * exp(fast * seconds)
                evaluatedVelocity = slow * a + fast * b
                return target + a + b
            }
            val decay = exp(-decayRate * seconds)
            val impulse = velocity + decayRate * displacement
            val rate = omega * sqrt(1 - damping * damping)
            val sine = if (rate < 1e-6) seconds else sin(rate * seconds) / rate
            val cosine = cos(rate * seconds)
            val next = displacement * cosine + impulse * sine
            evaluatedVelocity = (impulse * cosine - displacement * rate * rate * sine - decayRate * next) * decay
            return target + next * decay
        }

        fun advance(target: Double, response: Double, damping: Double, seconds: Double) {
            position = evaluate(target, response, damping, seconds)
            velocity = evaluatedVelocity
        }
    }
}
