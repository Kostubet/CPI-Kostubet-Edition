package com.cosmod.launcherglass.util

import kotlin.math.pow

/** Fits app and icon motion to the same launcher resize frame. Coordinates are relative to the app's full bounds. */
internal class AppGenieTrajectory {
    data class Frame(val x: Float, val y: Float, val width: Float, val height: Float)
    private var direction: Boolean? = null
    private var start = 0f

    @Synchronized
    fun fit(native: Frame, icon: Frame, opening: Boolean): Frame? {
        if (icon.width !in .015f.. .50f || icon.height !in .01f.. .30f ||
            icon.x !in 0f..1f || icon.y !in 0f..1f || native.width !in .01f..1.15f ||
            !native.x.isFinite() || !native.y.isFinite()) return null
        val p = (native.height - icon.height) / (1f - icon.height)
        if (p !in 0f..1f || native.height !in .01f..1f) {
            direction = null
            return null
        }
        if (direction != opening) {
            start = when {
                opening && p < .18f -> 0f
                !opening && p > .82f -> 1f
                else -> p
            }
            direction = opening
        }
        val distance = if (opening) 1f - start else start
        val travel = if (opening) p - start else start - p
        if ((opening && p == 1f) || (!opening && p == 0f)) {
            direction = null
            return null
        }
        val blend = smooth(travel / (distance * .15f).coerceAtLeast(.025f)) *
            smooth((if (opening) 1f - p else p) / .095f)
        if (blend == 0f) return null

        val reference = referenceFrame(p, native.height, icon, opening)
        val width = mix(native.width, reference.width, blend).coerceAtMost(1f)
        val x = mix(native.x, reference.x, blend)
        val y = mix(native.y, reference.y, blend)
        return Frame(x.coerceIn(width / 2f, 1f - width / 2f),
            y.coerceIn(native.height / 2f, 1f - native.height / 2f), width, native.height)
    }

    private fun referenceFrame(p: Float, height: Float, icon: Frame, opening: Boolean): Frame {
        val dock = dockInfluence(icon.y * 2f - 1f)
        // Measured in the reference: the width leads the height, and the dock
        // return keeps the shrinking window higher until the final approach.
        val lead = p * (1f - p)
        val widthProgress = p + lead * if (opening) .70f else .22f + .46f * dock
        val xProgress = if (opening) widthProgress else p + lead * (-.20f + 1.18f * dock)
        val yProgress = 1f - (1f - p).pow(if (opening) 2.30f + .35f * dock else 2.0f + 2.0f * dock)
        return Frame(mix(icon.x, .5f, xProgress), mix(icon.y, .5f, yProgress),
            mix(icon.width, 1f, widthProgress), height)
    }

    companion object {
        fun dockInfluence(row: Float) = smooth((row - .12f) / .71f)

        fun handoffWeight(openFraction: Double, heightRatio: Float): Float {
            if (!openFraction.isFinite() || !heightRatio.isFinite()) return 0f
            val progress = openFraction.toFloat()
            return smooth(progress / .07f) * smooth((.54f - progress) / .24f) *
                smooth((heightRatio - .48f) / .30f)
        }

        private fun smooth(value: Float): Float {
            val t = value.coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        private fun mix(from: Float, to: Float, amount: Float) = from + (to - from) * amount
    }
}
