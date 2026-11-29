package com.cosmod.launcherglass.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppGenieTrajectoryTest {
    private val dock = AppGenieTrajectory.Frame(.115f, .92f, .18f, .08f)
    private val upper = AppGenieTrajectory.Frame(.85f, .25f, .18f, .08f)

    private fun frame(icon: AppGenieTrajectory.Frame, fraction: Float) = AppGenieTrajectory.Frame(
        icon.x + (.5f - icon.x) * fraction, icon.y + (.5f - icon.y) * fraction,
        icon.width + (1f - icon.width) * fraction, icon.height + (1f - icon.height) * fraction,
    )

    @Test
    fun gestureReleaseStartsWithoutMovingTheNativeWindow() {
        val path = AppGenieTrajectory()
        assertNull(path.fit(frame(dock, .65f), dock, false))
        val moving = path.fit(frame(dock, .45f), dock, false)!!
        assertTrue(moving.y < frame(dock, .45f).y)
        assertNull(path.fit(frame(dock, 0f), dock, false))
    }

    @Test
    fun lowerIconsRiseBeforeTheWindowCanBeClippedByTheScreen() {
        for (opening in listOf(false, true)) {
            val path = AppGenieTrajectory()
            val fractions = (0..1000).map { if (opening) it / 1000f else 1f - it / 1000f }
            var last = frame(dock, fractions.first())
            for (fraction in fractions) {
                val native = frame(dock, fraction)
                val fitted = path.fit(native, dock, opening) ?: native
                assertEquals(native.height, fitted.height, 0f)
                assertTrue(fitted.y + fitted.height / 2f <= 1.001f)
                assertTrue(fitted.y - fitted.height / 2f >= -.001f)
                assertTrue(kotlin.math.abs(last.y - fitted.y) < .008f)
                last = fitted
            }
            assertEquals(frame(dock, fractions.last()), last)
        }
    }

    @Test
    fun representativeFramesFollowTheMeasuredReference() {
        fun fit(icon: AppGenieTrajectory.Frame, fraction: Float, opening: Boolean): AppGenieTrajectory.Frame {
            val path = AppGenieTrajectory()
            path.fit(frame(icon, if (opening) 0f else 1f), icon, opening)
            return path.fit(frame(icon, fraction), icon, opening)!!
        }
        val dockOpen = fit(dock, .47f, true)
        assertTrue(dockOpen.y in .55f.. .62f)
        assertTrue(dockOpen.width in .67f.. .74f)
        val dockClose = fit(dock, .40f, false)
        assertTrue(dockClose.y in .53f.. .59f)
        assertTrue(dockClose.width in .62f.. .70f)
        val upperOpen = fit(upper, .47f, true)
        assertTrue(upperOpen.y in .41f.. .47f)
        val upperClose = fit(upper, .49f, false)
        assertTrue(upperClose.y in .41f.. .46f)
        assertTrue(upperClose.x + upperClose.width / 2f <= 1.001f)
    }

    @Test
    fun alignmentIsLimitedToTheWindowAndIconOverlap() {
        assertEquals(0f, AppGenieTrajectory.handoffWeight(0.0, 1f), 0f)
        assertEquals(0f, AppGenieTrajectory.handoffWeight(1.0, 1f), 0f)
        assertEquals(0f, AppGenieTrajectory.handoffWeight(.25, .30f), 0f)
        assertTrue(AppGenieTrajectory.handoffWeight(.25, .85f) > .8f)
    }
}
