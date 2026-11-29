package com.cosmod.launcherglass.xposed

import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import com.cosmod.launcherglass.util.AppGenieTrajectory
import com.cosmod.launcherglass.util.AppWindowDeformation
import com.cosmod.launcherglass.util.ProjectiveIconTransform

/** Apply the app's perspective around the native icon's own center. */
internal class GenieIconProjection {
    val matrix = FloatArray(16)
    private val iconTransform = ProjectiveIconTransform()
    private val iconMatrix = FloatArray(9)
    private val inverse = Matrix()
    private val offset = FloatArray(2)

    fun project(nativeIcon: Matrix, crop: Rect, icon: RectF, window: RectF, openFraction: Double,
                perspective: GenieTransitionLayers.SharedProjection?): Boolean {
        val tilted = perspective != null && share(nativeIcon, perspective, crop)
        val alignment = AppGenieTrajectory.handoffWeight(openFraction, icon.height() / window.height())
        if (alignment == 0f || !nativeIcon.invert(inverse)) return tilted
        offset[0] = window.centerX() - icon.centerX()
        offset[1] = window.centerY() - icon.centerY()
        inverse.mapVectors(offset)
        val x = offset[0].coerceIn(-crop.width() * .6f, crop.width() * .6f) * alignment
        val y = offset[1].coerceIn(-crop.height() * .6f, crop.height() * .6f) * alignment
        if (!x.isFinite() || !y.isFinite() || x == 0f && y == 0f) return tilted
        if (!tilted) {
            matrix.fill(0f)
            matrix[0] = 1f
            matrix[5] = 1f
            matrix[10] = 1f
            matrix[15] = 1f
        }
        // Translate the floating icon in its local space after applying perspective.
        for (i in 0..3) {
            matrix[i] += x * matrix[i + 12]
            matrix[i + 4] += y * matrix[i + 12]
        }
        return true
    }

    private fun center(deformation: AppWindowDeformation, crop: Rect): Boolean {
        if (crop.isEmpty) return false
        val left = crop.left.toFloat()
        val top = crop.top.toFloat()
        val width = crop.width().toFloat()
        val height = crop.height().toFloat()
        return deformation.writeCenteredMatrix(matrix, left, top, width, height) &&
            ProjectiveIconTransform.bounded(matrix, left, top, width, height)
    }

    private fun share(nativeIcon: Matrix, window: GenieTransitionLayers.SharedProjection, crop: Rect): Boolean {
        if (crop.isEmpty) return false
        val perspective = window.perspective ?: return false
        val appMatrix = window.nativeMatrix ?: return false
        nativeIcon.getValues(iconMatrix)
        if (iconTransform.update(iconMatrix, appMatrix, perspective) &&
            ProjectiveIconTransform.center(iconTransform.matrix, crop.exactCenterX(), crop.exactCenterY()) &&
            ProjectiveIconTransform.bounded(iconTransform.matrix, crop.left.toFloat(), crop.top.toFloat(),
                crop.width().toFloat(), crop.height().toFloat())) {
            iconTransform.matrix.copyInto(matrix)
            return true
        }

        // When the window and icon are on different native paths, preserve the icon's
        // center and express the same deformation in the icon's own crop.
        val deformation = window.deformation ?: return false
        return center(deformation.scaled(window.weight), crop)
    }

    fun asMatrix() = Matrix().apply {
        setValues(floatArrayOf(matrix[0], matrix[1], matrix[3], matrix[4], matrix[5], matrix[7],
            matrix[12], matrix[13], matrix[15]))
    }
}
