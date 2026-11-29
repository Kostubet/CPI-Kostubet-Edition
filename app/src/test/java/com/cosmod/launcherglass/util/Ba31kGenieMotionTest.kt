package com.cosmod.launcherglass.util

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ba31kGenieMotionTest {
    private fun Ba31kGenieMotion.frame(fraction: Double, x: Double, y: Double, time: Long,
        opening: Boolean = true) = sample(fraction, x, .15, y, 1.0, .24, .88, 1.0, opening, time)

    @Test fun springRetainsVelocityWhenItsTargetChanges() {
        val spring = Ba31kGenieMotion.Spring()
        spring.advance(1.0, .36, .78, .045)
        val before = spring.position
        val velocity = spring.velocity
        spring.advance(0.0, .36, .78, .0001)
        assertEquals(velocity, (spring.position - before) / .0001, .06)
        repeat(50) { spring.advance(0.0, .36, .78, .016) }
        assertEquals(0.0, spring.position, .0001)
    }

    @Test fun springPositionIsIndependentOfRefreshRate() {
        for (damping in listOf(.84, 1.0, 1.1)) {
            fun position(rate: Int): Double {
                val spring = Ba31kGenieMotion.Spring()
                repeat(rate * 3 / 10) { spring.advance(1.0, .36, damping, 1.0 / rate) }
                return spring.position
            }
            assertEquals(position(60), position(90), 1e-12)
            assertEquals(position(60), position(120), 1e-12)
        }
    }

    @Test fun upperRowTapersWhileSmallAndStraightensAsTheCropFills() {
        val opening = Ba31kGenieMotion()
        assertNull(opening.frame(0.0, .80, -.80, 1L))
        val early = checkNotNull(opening.frame(.33, .80, -.80, 17_000_001L))
        val late = checkNotNull(opening.frame(.75, .80, -.80, 49_000_001L))
        val earlyRatio = early.topWidth / early.bottomWidth
        val lateRatio = late.topWidth / late.bottomWidth
        assertTrue("Unexpected opening taper: $earlyRatio",earlyRatio in .90f.. .97f)
        assertTrue(lateRatio > earlyRatio + .012f)
        val matrix = FloatArray(16)
        early.writeMatrix(matrix, 80f, 145f, 480f, 960f)
        assertTrue(matrix.all(Float::isFinite))
        assertNull(opening.frame(1.0, .80, -.80, 85_000_001L))
    }

    @Test fun oppositeRowsTaperInOppositeDirectionsAndFollowTheIconSide() {
        for (opening in listOf(false, true)) for (x in listOf(.07, .78)) {
            fun edge(y: Double): AppWindowDeformation {
                val motion = Ba31kGenieMotion()
                motion.frame(if (opening) 0.0 else 1.0, x, y, 10L, opening)
                return checkNotNull(motion.frame(.4, x, y, 26_000_010L, opening))
            }
            val upper = edge(-.76)
            val lower = edge(.76)
            assertTrue(upper.topWidth < upper.bottomWidth)
            assertTrue(lower.topWidth > lower.bottomWidth)
            val left = upper.topCenter - upper.topWidth * .5f
            val right = upper.topCenter + upper.topWidth * .5f
            val lowerLeft = upper.bottomCenter - upper.bottomWidth * .5f
            val lowerRight = upper.bottomCenter + upper.bottomWidth * .5f
            assertTrue(if (x < .5) abs(left - lowerLeft) < abs(right - lowerRight)
                else abs(right - lowerRight) < abs(left - lowerLeft))
        }
    }

    @Test fun geometryDoesNotJumpWhenTheGestureReverses() {
        val motion = Ba31kGenieMotion()
        val before = checkNotNull(motion.frame(.36, .73, -.75, 10L))
        val after = checkNotNull(motion.frame(.36, .73, -.75, 200_010L, opening = false))
        assertEquals(before.topWidth, after.topWidth, .01f)
        assertEquals(before.bottomWidth, after.bottomWidth, .01f)
    }

    @Test fun tiltAndDeformationWorkIndependentlyAndReturnToNativeEndpoints() {
        fun pose(strength:Double,tilt:Double,x:Double):AppWindowDeformation? {
            val motion=Ba31kGenieMotion()
            fun frame(fraction:Double,time:Long)=motion.sample(fraction,x,.15,-.7,
                strength,.24,.88,1.0,true,time,tilt=tilt)
            assertNull(frame(0.0,1))
            val result=frame(.4,17_000_001)
            assertNull(frame(1.0,240_000_001))
            return result
        }
        assertNull(pose(0.0,0.0,.68))
        val shape=checkNotNull(pose(1.0,0.0,.68))
        val right=checkNotNull(pose(0.0,1.0,.68))
        val left=checkNotNull(pose(0.0,1.0,.17))
        assertTrue(shape.topWidth < shape.bottomWidth)
        assertTrue(right.topCenter > right.bottomCenter)
        assertTrue(right.topWidth < right.bottomWidth)
        assertTrue(left.topCenter < left.bottomCenter)
        assertTrue(checkNotNull(pose(0.0,2.5,.68)).topCenter > right.topCenter)
    }

    @Test fun tiltAnchorsTheEdgeNearestTheIconAndMirrorsAcrossColumns() {
        fun pose(iconLeft: Double, row: Double) = checkNotNull(Ba31kGenieMotion().sample(
            .38, iconLeft, .15, row, 0.0, .24, .88, 1.0, true, 1L, tilt = 1.0,
        ))
        val left = pose(.07, -.7)
        val right = pose(.78, -.7)
        assertEquals(left.topWidth, right.topWidth, .0001f)
        assertEquals(1f, left.topCenter + right.topCenter, .0001f)
        assertEquals(left.bottomCenter - left.bottomWidth / 2, left.topCenter - left.topWidth / 2, .0001f)
        assertEquals(right.bottomCenter + right.bottomWidth / 2, right.topCenter + right.topWidth / 2, .0001f)
        assertTrue(left.bottomWidth - left.topWidth > .12f)
        assertTrue(pose(.07, .7).bottomWidth < 1f - (left.bottomWidth - left.topWidth))
        assertNull(Ba31kGenieMotion().sample(.38, .78, .15, 0.0, 0.0, .24, .88, 1.0, true, 1L, tilt = 1.0))
    }

    @Test fun closeKeepsTheLargeWindowFlatThenTiltsBeforeTheIconHandoff() {
        val motion = Ba31kGenieMotion()
        fun frame(fraction: Double, time: Long) = motion.sample(
            fraction, .78, .15, -.7, 1.0, .336, .88, 1.0, false, time, tilt = 1.0,
        )
        assertNull(frame(1.0, 1L))
        assertNull(frame(.81, 33_000_001L))
        val middle = checkNotNull(frame(.56, 66_000_001L))
        val nearIcon = checkNotNull(frame(.28, 99_000_001L))
        assertTrue(middle.topWidth > nearIcon.topWidth + .05f)
        assertNull(frame(0.0, 149_000_001L))
    }

    @Test fun maxTiltStaysInsideTheNativeFootprintWithAnOffsetCrop() {
        for (opening in listOf(false, true)) for (y in listOf(-1.0, 1.0)) {
            val motion = Ba31kGenieMotion()
            fun frame(fraction: Double, time: Long) = motion.sample(
                fraction, .78, .15, y, 2.0, .24, .65, 2.0, opening, time, tilt = 2.5,
            )
            frame(if (opening) 0.0 else 1.0, 1L)
            val deformation = frame(.32, 40_000_001L)
            assertNotNull(deformation)
            val matrix = FloatArray(16)
            val left = 96f
            val top = 145f
            val width = 1080f
            val height = 2220f
            checkNotNull(deformation).writeMatrix(matrix, left, top, width, height)
            for (x in listOf(left, left + width)) for (row in listOf(top, top + height)) {
                val w = matrix[13] * row + matrix[15]
                val px = (x + matrix[1] * row + matrix[3]) / w
                val py = (matrix[5] * row + matrix[7]) / w
                assertTrue(w >= 1f - .001f)
                assertTrue(px in left - .001f..left + width + .001f)
                assertEquals(row, py, .001f)
            }
        }
    }

    @Test fun aSavedMaximumTiltKeepsTheWindowCloseToTheReference() {
        fun ratio(tilt: Double): Float {
            val motion = Ba31kGenieMotion()
            motion.sample(0.0, .07, .15, .84, 1.01, .240, .88, 1.0, true, 1L, tilt)
            val pose = checkNotNull(motion.sample(.34, .07, .15, .84, 1.01,
                .240, .88, 1.0, true, 66_000_001L, tilt))
            return (.83f * pose.topWidth + .17f * pose.bottomWidth) /
                (.17f * pose.topWidth + .83f * pose.bottomWidth)
        }
        val normal = ratio(1.0)
        val maximum = ratio(2.5)
        assertTrue(maximum in 1.22f..1.38f)
        assertTrue(maximum > normal && maximum - normal < .06f)
    }

    @Test fun classicSettingsDoNotReplaceAnExplicitEngineChoice() {
        val keys=Ba31kAnimationSettings
        val old=mapOf("app_tilt_enabled" to true,"app_genie_open_speed" to 135,"app_tilt_close" to false)
        assertEquals(mapOf(keys.ENABLED to true,keys.OPEN_SPEED to 135,keys.CLOSE to false),keys.migrateClassic(old))
        assertEquals(emptyMap<String,Any>(),keys.migrateClassic(old+(keys.ENABLED to true)))
        assertEquals(emptyMap<String,Any>(),keys.migrateClassic(old+(keys.ENABLED to false)))
        assertEquals(mapOf(keys.ENABLED to true,keys.OPEN_SPEED to 135),
            keys.migrateClassic(old+(keys.CLOSE to true)))
    }

    @Test fun blurAndDropletFadeAtBothEnds() {
        for (opening in listOf(false, true)) {
            assertEquals(0.0, Ba31kGenieMotion.backdrop(0.0, opening), 0.0)
            assertEquals(1.0, Ba31kGenieMotion.backdrop(.5, opening), 0.0)
            assertEquals(0.0, Ba31kGenieMotion.backdrop(1.0, opening), 0.0)
            assertEquals(0f, Ba31kGenieMotion.droplet(0.0, opening, 1.0), 0f)
            assertEquals(0f, Ba31kGenieMotion.droplet(1.0, opening, 1.0), 0f)
            assertTrue(Ba31kGenieMotion.droplet(.24, opening, 1.0) in .10f.. .24f)
        }
    }
}
