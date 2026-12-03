package uz.arion.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class ArionGradientMathTest {
    private fun numericalGradient(value: Float, epsilon: Float = 1e-3f, fn: (Float) -> Float): Float =
        (fn(value + epsilon) - fn(value - epsilon)) / (2f * epsilon)

    @Test
    fun layerNormBackwardMatchesFiniteDifferences() {
        val x = floatArrayOf(-0.7f, 0.2f, 1.1f, 0.4f)
        val gamma = floatArrayOf(0.8f, 1.2f, -0.5f, 0.9f)
        val beta = floatArrayOf(0.1f, -0.2f, 0.3f, 0.05f)
        val upstream = floatArrayOf(0.3f, -0.8f, 0.4f, 0.7f)
        val (_, cache) = ArionGradientMath.layerNormForward(x, gamma, beta)
        val analytic = ArionGradientMath.layerNormBackward(upstream, cache)

        for (i in x.indices) {
            val numeric = numericalGradient(x[i]) { candidate ->
                val changed = x.copyOf().also { it[i] = candidate }
                val output = ArionGradientMath.layerNormForward(changed, gamma, beta).first
                output.indices.sumOf { (output[it] * upstream[it]).toDouble() }.toFloat()
            }
            assertEquals("layernorm dx[$i]", numeric, analytic.inputGradient[i], 0.003f)
        }
        for (i in gamma.indices) {
            val numericGamma = numericalGradient(gamma[i]) { candidate ->
                val changed = gamma.copyOf().also { it[i] = candidate }
                val output = ArionGradientMath.layerNormForward(x, changed, beta).first
                output.indices.sumOf { (output[it] * upstream[it]).toDouble() }.toFloat()
            }
            assertEquals("layernorm dGamma[$i]", numericGamma, analytic.gammaGradient[i], 0.003f)

            val numericBeta = numericalGradient(beta[i]) { candidate ->
                val changed = beta.copyOf().also { it[i] = candidate }
                val output = ArionGradientMath.layerNormForward(x, gamma, changed).first
                output.indices.sumOf { (output[it] * upstream[it]).toDouble() }.toFloat()
            }
            assertEquals("layernorm dBeta[$i]", numericBeta, analytic.betaGradient[i], 0.003f)
        }
    }

    @Test
    fun linearBackwardMatchesFiniteDifferences() {
        val x = floatArrayOf(0.4f, -0.6f, 1.2f)
        val weights = floatArrayOf(0.2f, -0.3f, 0.7f, -0.5f, 0.9f, 0.1f)
        val bias = floatArrayOf(0.1f, -0.2f)
        val upstream = floatArrayOf(0.8f, -0.4f)
        val analytic = ArionGradientMath.linearBackward(x, weights, upstream)

        for (i in x.indices) {
            val numeric = numericalGradient(x[i]) { candidate ->
                val changed = x.copyOf().also { it[i] = candidate }
                val y = ArionGradientMath.linearForward(changed, weights, bias, 2)
                y.indices.sumOf { (y[it] * upstream[it]).toDouble() }.toFloat()
            }
            assertEquals("linear dx[$i]", numeric, analytic.inputGradient[i], 0.002f)
        }
        for (i in weights.indices) {
            val numeric = numericalGradient(weights[i]) { candidate ->
                val changed = weights.copyOf().also { it[i] = candidate }
                val y = ArionGradientMath.linearForward(x, changed, bias, 2)
                y.indices.sumOf { (y[it] * upstream[it]).toDouble() }.toFloat()
            }
            assertEquals("linear dW[$i]", numeric, analytic.weightGradient[i], 0.002f)
        }
    }

    @Test
    fun softmaxCrossEntropyGradientMatchesFiniteDifferences() {
        val logits = floatArrayOf(0.3f, -0.4f, 1.2f, 0.1f)
        val target = 2
        val analytic = ArionGradientMath.softmaxCrossEntropy(logits, target)
        for (i in logits.indices) {
            val numeric = numericalGradient(logits[i]) { candidate ->
                val changed = logits.copyOf().also { it[i] = candidate }
                ArionGradientMath.softmaxCrossEntropy(changed, target).loss
            }
            assertEquals("softmax dLogit[$i]", numeric, analytic.logitsGradient[i], 0.002f)
        }
    }

    @Test
    fun geluDerivativeMatchesFiniteDifferences() {
        for (x in floatArrayOf(-2f, -0.7f, 0f, 0.8f, 2f)) {
            val numeric = numericalGradient(x) { ArionGradientMath.geluForward(it) }
            assertEquals("GELU derivative at $x", numeric, ArionGradientMath.geluDerivative(x), 0.002f)
        }
    }

    @Test
    fun causalMultiHeadAttentionBackwardMatchesFiniteDifferences() {
        val query = floatArrayOf(0.2f, -0.4f, 0.7f, 0.1f)
        val keys = arrayOf(
            floatArrayOf(0.1f, 0.3f, -0.2f, 0.8f),
            floatArrayOf(-0.5f, 0.4f, 0.6f, -0.1f),
            floatArrayOf(0.7f, -0.2f, 0.1f, 0.5f)
        )
        val values = arrayOf(
            floatArrayOf(0.4f, -0.1f, 0.2f, 0.6f),
            floatArrayOf(-0.3f, 0.8f, 0.5f, -0.2f),
            floatArrayOf(0.9f, 0.2f, -0.4f, 0.1f)
        )
        val upstream = floatArrayOf(0.3f, -0.7f, 0.2f, 0.6f)
        val (_, cache) = ArionGradientMath.causalAttentionForward(query, keys, values, 2)
        val analytic = ArionGradientMath.causalAttentionBackward(upstream, cache)

        fun objective(q: FloatArray, k: Array<FloatArray>, v: Array<FloatArray>): Float {
            val output = ArionGradientMath.causalAttentionForward(q, k, v, 2).first
            return output.indices.sumOf { (output[it] * upstream[it]).toDouble() }.toFloat()
        }
        for (i in query.indices) {
            val numeric = numericalGradient(query[i]) { candidate ->
                objective(query.copyOf().also { it[i] = candidate }, keys, values)
            }
            assertEquals("attention dQuery[$i]", numeric, analytic.queryGradient[i], 0.003f)
        }
        for (s in keys.indices) {
            for (i in query.indices) {
                val numericKey = numericalGradient(keys[s][i]) { candidate ->
                    val changed = Array(keys.size) { keys[it].copyOf() }
                    changed[s][i] = candidate
                    objective(query, changed, values)
                }
                assertEquals("attention dKey[$s][$i]", numericKey, analytic.keyGradients[s][i], 0.003f)

                val numericValue = numericalGradient(values[s][i]) { candidate ->
                    val changed = Array(values.size) { values[it].copyOf() }
                    changed[s][i] = candidate
                    objective(query, keys, changed)
                }
                assertEquals("attention dValue[$s][$i]", numericValue, analytic.valueGradients[s][i], 0.003f)
            }
        }
    }


    @Test
    fun causalSequenceAttentionBackwardAccumulatesEarlierKeyValueGradients() {
        val inputs = arrayOf(
            floatArrayOf(0.2f, -0.4f, 0.7f, 0.1f),
            floatArrayOf(-0.3f, 0.5f, 0.2f, -0.6f),
            floatArrayOf(0.8f, 0.1f, -0.5f, 0.4f)
        )
        val upstream = arrayOf(
            floatArrayOf(0.3f, -0.7f, 0.2f, 0.6f),
            floatArrayOf(-0.2f, 0.4f, 0.5f, -0.1f),
            floatArrayOf(0.6f, 0.2f, -0.3f, 0.7f)
        )
        val (_, cache) = ArionGradientMath.causalSequenceAttentionForward(inputs, 2)
        val analytic = ArionGradientMath.causalSequenceAttentionBackward(upstream, cache)
        fun objective(sequence: Array<FloatArray>): Float {
            val output = ArionGradientMath.causalSequenceAttentionForward(sequence, 2).first
            var total = 0.0
            for (t in output.indices) for (d in output[t].indices) {
                total += output[t][d].toDouble() * upstream[t][d]
            }
            return total.toFloat()
        }
        for (t in inputs.indices) {
            for (d in inputs[t].indices) {
                val numeric = numericalGradient(inputs[t][d]) { candidate ->
                    val changed = Array(inputs.size) { inputs[it].copyOf() }
                    changed[t][d] = candidate
                    objective(changed)
                }
                val combined = analytic.inputQueryGradients[t][d] +
                    analytic.inputKeyGradients[t][d] + analytic.inputValueGradients[t][d]
                assertEquals("causal sequence total input gradient[$t][$d]", numeric, combined, 0.004f)
            }
        }
        // The first position participates as a key/value in every later query;
        // its accumulated gradient must include those future-query contributions.
        assertEquals(inputs[0].size, analytic.inputKeyGradients[0].size)
        assertEquals(inputs[0].size, analytic.inputValueGradients[0].size)
    }


    @Test
    fun feedForwardBackwardMatchesFiniteDifferencesForInputsAndWeights() {
        val input = floatArrayOf(0.2f, -0.5f, 0.8f)
        val w1 = floatArrayOf(
            0.2f, -0.1f, 0.4f,
            -0.3f, 0.5f, 0.1f,
            0.7f, -0.2f, 0.3f,
            0.1f, 0.6f, -0.4f
        )
        val b1 = floatArrayOf(0.05f, -0.1f, 0.2f, 0.03f)
        val w2 = floatArrayOf(
            0.3f, -0.2f, 0.1f, 0.4f,
            -0.5f, 0.7f, 0.2f, -0.1f
        )
        val b2 = floatArrayOf(0.02f, -0.04f)
        val upstream = floatArrayOf(0.6f, -0.3f)
        val (_, cache) = ArionGradientMath.feedForwardForward(input, w1, b1, 4, w2, b2)
        val analytic = ArionGradientMath.feedForwardBackward(upstream, cache)
        fun objective(x: FloatArray, first: FloatArray, firstBias: FloatArray,
                      second: FloatArray, secondBias: FloatArray): Float {
            val output = ArionGradientMath.feedForwardForward(
                x, first, firstBias, 4, second, secondBias
            ).first
            return output.indices.sumOf { (output[it] * upstream[it]).toDouble() }.toFloat()
        }
        for (i in input.indices) {
            val numeric = numericalGradient(input[i]) { candidate ->
                objective(input.copyOf().also { it[i] = candidate }, w1, b1, w2, b2)
            }
            assertEquals("FFN dInput[$i]", numeric, analytic.inputGradient[i], 0.004f)
        }
        for (i in w1.indices) {
            val numeric = numericalGradient(w1[i]) { candidate ->
                objective(input, w1.copyOf().also { it[i] = candidate }, b1, w2, b2)
            }
            assertEquals("FFN dW1[$i]", numeric, analytic.firstWeightGradient[i], 0.004f)
        }
        for (i in w2.indices) {
            val numeric = numericalGradient(w2[i]) { candidate ->
                objective(input, w1, b1, w2.copyOf().also { it[i] = candidate }, b2)
            }
            assertEquals("FFN dW2[$i]", numeric, analytic.secondWeightGradient[i], 0.004f)
        }
    }

}
