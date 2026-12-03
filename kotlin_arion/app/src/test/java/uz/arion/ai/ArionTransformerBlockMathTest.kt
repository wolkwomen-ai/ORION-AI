package uz.arion.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class ArionTransformerBlockMathTest {
    private fun numericalGradient(value: Float, epsilon: Float = 1e-3f, fn: (Float) -> Float): Float =
        (fn(value + epsilon) - fn(value - epsilon)) / (2f * epsilon)

    @Test
    fun integratedBlockInputGradientMatchesFiniteDifferences() {
        val x = arrayOf(floatArrayOf(0.2f, -0.3f, 0.4f, 0.1f), floatArrayOf(-0.1f, 0.5f, 0.3f, -0.2f))
        val wq = FloatArray(16) { (it - 7) * 0.013f }
        val wk = FloatArray(16) { (it - 5) * -0.009f }
        val wv = FloatArray(16) { (it - 8) * 0.011f }
        val wo = FloatArray(16) { (it - 6) * 0.008f }
        val w1 = FloatArray(32) { (it - 15) * 0.004f }
        val w2 = FloatArray(128) { (it - 63) * 0.002f }
        val g1 = FloatArray(4) { 1f + it * 0.02f }
        val b1 = FloatArray(4) { it * 0.01f }
        val g2 = FloatArray(4) { 1f - it * 0.015f }
        val b2 = FloatArray(4) { -it * 0.008f }
        val qBias = FloatArray(4) { it * 0.01f }
        val kBias = FloatArray(4) { -it * 0.008f }
        val vBias = FloatArray(4) { it * 0.006f }
        val oBias = FloatArray(4) { -it * 0.004f }
        val ffB1 = FloatArray(8) { it * 0.003f }
        val ffB2 = FloatArray(4) { -it * 0.002f }
        val upstream = arrayOf(floatArrayOf(0.3f, -0.2f, 0.5f, 0.1f), floatArrayOf(-0.4f, 0.6f, 0.2f, -0.3f))

        fun objective(input: Array<FloatArray>): Float {
            val y = ArionTransformerBlockMath.forward(
                input, g1, b1, wq, qBias, wk, kBias, wv, vBias, wo, oBias,
                g2, b2, w1, ffB1, w2, ffB2, 2
            ).first
            var total = 0f
            for (t in y.indices) for (d in y[t].indices) total += y[t][d] * upstream[t][d]
            return total
        }

        val (_, cache) = ArionTransformerBlockMath.forward(
            x, g1, b1, wq, qBias, wk, kBias, wv, vBias, wo, oBias,
            g2, b2, w1, ffB1, w2, ffB2, 2
        )
        val analytic = ArionTransformerBlockMath.backward(upstream, cache)
        for (t in x.indices) for (d in x[t].indices) {
            val numeric = numericalGradient(x[t][d]) { candidate ->
                val changed = Array(x.size) { x[it].copyOf() }; changed[t][d] = candidate
                objective(changed)
            }
            assertEquals("block dInput[$t][$d]", numeric, analytic.inputGradient[t][d], 0.012f)
        }
    }
}
