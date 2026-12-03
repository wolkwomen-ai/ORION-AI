package uz.arion.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class ArionMultiHeadSelfAttentionTest {
    private fun numericalGradient(value: Float, epsilon: Float = 1e-3f, fn: (Float) -> Float): Float =
        (fn(value + epsilon) - fn(value - epsilon)) / (2f * epsilon)

    @Test
    fun qkvAndOutputProjectionGradientsMatchFiniteDifferences() {
        val x = arrayOf(floatArrayOf(0.2f, -0.3f, 0.4f, 0.1f), floatArrayOf(-0.1f, 0.5f, 0.3f, -0.2f))
        val wq = FloatArray(16) { (it - 7) * 0.013f }
        val wk = FloatArray(16) { (it - 5) * -0.009f }
        val wv = FloatArray(16) { (it - 8) * 0.011f }
        val wo = FloatArray(16) { (it - 6) * 0.008f }
        val bq = FloatArray(4) { it * 0.01f }
        val bk = FloatArray(4) { -it * 0.008f }
        val bv = FloatArray(4) { it * 0.006f }
        val bo = FloatArray(4) { -it * 0.004f }
        val upstream = arrayOf(floatArrayOf(0.3f, -0.2f, 0.5f, 0.1f), floatArrayOf(-0.4f, 0.6f, 0.2f, -0.3f))

        fun objective(
            input: Array<FloatArray> = x,
            queryW: FloatArray = wq, keyW: FloatArray = wk,
            valueW: FloatArray = wv, outputW: FloatArray = wo
        ): Float {
            val y = ArionMultiHeadSelfAttention.forward(
                input, queryW, bq, keyW, bk, valueW, bv, outputW, bo, 2
            ).first
            var total = 0f
            for (t in y.indices) for (d in y[t].indices) total += y[t][d] * upstream[t][d]
            return total
        }

        val (_, cache) = ArionMultiHeadSelfAttention.forward(x, wq, bq, wk, bk, wv, bv, wo, bo, 2)
        val grad = ArionMultiHeadSelfAttention.backward(upstream, cache)
        for (t in x.indices) for (d in x[t].indices) {
            val numeric = numericalGradient(x[t][d]) { candidate ->
                val changed = Array(x.size) { x[it].copyOf() }; changed[t][d] = candidate
                objective(input = changed)
            }
            assertEquals("attention dInput[$t][$d]", numeric, grad.inputGradient[t][d], 0.006f)
        }
        val projections = listOf(
            Triple(wq, grad.queryWeightGradient, 0),
            Triple(wk, grad.keyWeightGradient, 1),
            Triple(wv, grad.valueWeightGradient, 2),
            Triple(wo, grad.outputWeightGradient, 3)
        )
        for ((weights, analytic, which) in projections) {
            for (i in weights.indices) {
                val numeric = numericalGradient(weights[i]) { candidate ->
                    val changed = weights.copyOf(); changed[i] = candidate
                    when (which) {
                        0 -> objective(queryW = changed)
                        1 -> objective(keyW = changed)
                        2 -> objective(valueW = changed)
                        else -> objective(outputW = changed)
                    }
                }
                assertEquals("attention projection $which dW[$i]", numeric, analytic[i], 0.008f)
            }
        }
    }
}
