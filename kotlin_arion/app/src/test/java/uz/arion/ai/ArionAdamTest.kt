package uz.arion.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArionAdamTest {
    @Test
    fun adamMovesParameterTowardQuadraticMinimum() {
        val parameters = floatArrayOf(4f, -3f)
        val optimizer = ArionAdam(parameters.size)
        repeat(1000) {
            val gradients = FloatArray(parameters.size) { 2f * parameters[it] }
            optimizer.update(parameters, gradients, 0.01f)
        }
        assertTrue(kotlin.math.abs(parameters[0]) < 0.015f)
        assertTrue(kotlin.math.abs(parameters[1]) < 0.015f)
        assertEquals(1000L, optimizer.stepCount)
    }

    @Test
    fun optimizerSnapshotRestoresMomentsAndStep() {
        val p1 = floatArrayOf(1f, -2f)
        val first = ArionAdam(2)
        first.update(p1, floatArrayOf(0.5f, -0.7f), 0.01f)
        val state = first.snapshot()

        val p2 = p1.copyOf()
        val second = ArionAdam(2)
        second.restore(state)
        val gradient = floatArrayOf(-0.2f, 0.4f)
        first.update(p1, gradient, 0.01f)
        second.update(p2, gradient, 0.01f)

        assertEquals(p1[0], p2[0], 1e-7f)
        assertEquals(p1[1], p2[1], 1e-7f)
        assertEquals(first.stepCount, second.stepCount)
    }
}
