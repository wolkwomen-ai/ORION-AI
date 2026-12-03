package uz.arion.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class ArionSequenceLinearTest {
    private fun numericalGradient(value: Float, epsilon: Float = 1e-3f, fn: (Float) -> Float): Float =
        (fn(value + epsilon) - fn(value - epsilon)) / (2f * epsilon)

    private fun objective(
        inputs: Array<FloatArray>,
        weights: FloatArray,
        bias: FloatArray,
        upstream: Array<FloatArray>
    ): Float {
        val outputs = ArionSequenceLinear.forward(inputs, weights, bias).first
        var total = 0f
        for (t in outputs.indices) {
            for (i in outputs[t].indices) total += outputs[t][i] * upstream[t][i]
        }
        return total
    }

    @Test
    fun sharedProjectionBackwardMatchesFiniteDifferences() {
        val inputs = arrayOf(
            floatArrayOf(0.2f, -0.5f, 0.7f),
            floatArrayOf(-0.3f, 0.8f, 0.1f),
            floatArrayOf(0.6f, 0.4f, -0.2f)
        )
        val weights = floatArrayOf(
            0.1f, -0.2f, 0.3f,
            -0.4f, 0.5f, 0.2f,
            0.7f, -0.1f, 0.6f
        )
        val bias = floatArrayOf(0.05f, -0.08f, 0.12f)
        val upstream = arrayOf(
            floatArrayOf(0.3f, -0.7f, 0.2f),
            floatArrayOf(-0.4f, 0.1f, 0.8f),
            floatArrayOf(0.6f, 0.5f, -0.3f)
        )
        val (_, cache) = ArionSequenceLinear.forward(inputs, weights, bias)
        val analytic = ArionSequenceLinear.backward(upstream, cache)

        for (t in inputs.indices) for (i in inputs[t].indices) {
            val numeric = numericalGradient(inputs[t][i]) { candidate ->
                val changed = Array(inputs.size) { inputs[it].copyOf() }
                changed[t][i] = candidate
                objective(changed, weights, bias, upstream)
            }
            assertEquals("sequence projection dInput[$t][$i]", numeric,
                analytic.inputGradients[t][i], 0.003f)
        }
        for (i in weights.indices) {
            val numeric = numericalGradient(weights[i]) { candidate ->
                objective(inputs, weights.copyOf().also { it[i] = candidate }, bias, upstream)
            }
            assertEquals("sequence projection dWeight[$i]", numeric,
                analytic.weightGradient[i], 0.003f)
        }
        for (i in bias.indices) {
            val numeric = numericalGradient(bias[i]) { candidate ->
                objective(inputs, weights, bias.copyOf().also { it[i] = candidate }, upstream)
            }
            assertEquals("sequence projection dBias[$i]", numeric,
                analytic.biasGradient[i], 0.003f)
        }
    }
}
