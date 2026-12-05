package com.mia.ai

import com.mia.ai.ui.avatar.Mat4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI

class Mat4Test {
    private val eps = 1e-4f

    @Test fun inverseTimesMatrixIsIdentity() {
        val m = Mat4.multiply(Mat4.translation(1f, 2f, 3f), Mat4.rotation(0.3f, 1f, 0.2f, 0.7f))
        assertArrayEquals(Mat4.identity(), Mat4.multiply(Mat4.inverse(m), m), eps)
    }

    @Test fun rotationAroundYTurnsForwardToRight() {
        val r = Mat4.rotation(0f, 1f, 0f, (PI / 2).toFloat())
        assertArrayEquals(floatArrayOf(1f, 0f, 0f), Mat4.transformDir(r, floatArrayOf(0f, 0f, 1f)), eps)
    }

    @Test fun rotationBetweenIsLimited() {
        val full = Mat4.rotationBetween(floatArrayOf(0f, 0f, 1f), floatArrayOf(1f, 0f, 0f), 1f, 10f)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f), Mat4.transformDir(full, floatArrayOf(0f, 0f, 1f)), eps)
        val half = Mat4.rotationBetween(floatArrayOf(0f, 0f, 1f), floatArrayOf(1f, 0f, 0f), 0.5f, 10f)
        val d = Mat4.transformDir(half, floatArrayOf(0f, 0f, 1f))
        assertEquals(d[0], d[2], eps)
    }

    @Test fun rotateAroundKeepsPivot() {
        val m = Mat4.translation(0f, 1.6f, 0f)
        val out = Mat4.rotateAround(m, Mat4.rotation(1f, 0f, 0f, 0.4f), floatArrayOf(0f, 1.6f, 0f))
        assertArrayEquals(floatArrayOf(0f, 1.6f, 0f), Mat4.position(out), eps)
    }
}
