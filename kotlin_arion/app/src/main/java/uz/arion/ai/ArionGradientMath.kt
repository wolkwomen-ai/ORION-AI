package uz.arion.ai

import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Exact reverse-mode primitives for the on-device Transformer trainer.
 * These routines are intentionally isolated and finite-difference tested before
 * they are wired into the full model's parameter update path.
 */
internal object ArionGradientMath {
    data class LayerNormCache(
        val normalized: FloatArray,
        val inverseStd: Float,
        val gamma: FloatArray
    )
    data class LayerNormBackward(
        val inputGradient: FloatArray,
        val gammaGradient: FloatArray,
        val betaGradient: FloatArray
    )
    data class LinearBackward(
        val inputGradient: FloatArray,
        val weightGradient: FloatArray,
        val biasGradient: FloatArray
    )
    data class SoftmaxCrossEntropy(
        val loss: Float,
        val logitsGradient: FloatArray
    )

    fun layerNormForward(
        input: FloatArray,
        gamma: FloatArray,
        beta: FloatArray,
        epsilon: Float = 1e-5f
    ): Pair<FloatArray, LayerNormCache> {
        require(input.isNotEmpty() && gamma.size == input.size && beta.size == input.size)
        val mean = input.average().toFloat()
        var variance = 0f
        for (value in input) {
            val delta = value - mean
            variance += delta * delta
        }
        variance /= input.size
        val inverseStd = 1f / sqrt(variance + epsilon)
        val normalized = FloatArray(input.size) { (input[it] - mean) * inverseStd }
        val output = FloatArray(input.size) { normalized[it] * gamma[it] + beta[it] }
        return output to LayerNormCache(normalized, inverseStd, gamma.copyOf())
    }

    fun layerNormBackward(
        outputGradient: FloatArray,
        cache: LayerNormCache
    ): LayerNormBackward {
        require(outputGradient.size == cache.normalized.size)
        val n = outputGradient.size.toFloat()
        val dxHat = FloatArray(outputGradient.size) { outputGradient[it] * cache.gamma[it] }
        var sum = 0f
        var sumNormalized = 0f
        val gammaGradient = FloatArray(outputGradient.size)
        val betaGradient = outputGradient.copyOf()
        for (i in outputGradient.indices) {
            sum += dxHat[i]
            sumNormalized += dxHat[i] * cache.normalized[i]
            gammaGradient[i] = outputGradient[i] * cache.normalized[i]
        }
        val inputGradient = FloatArray(outputGradient.size) { i ->
            (cache.inverseStd / n) *
                (n * dxHat[i] - sum - cache.normalized[i] * sumNormalized)
        }
        return LayerNormBackward(inputGradient, gammaGradient, betaGradient)
    }

    /** Row-major weights: outputSize x inputSize. */
    fun linearForward(
        input: FloatArray,
        weights: FloatArray,
        bias: FloatArray,
        outputSize: Int
    ): FloatArray {
        require(outputSize > 0 && weights.size == outputSize * input.size && bias.size == outputSize)
        return FloatArray(outputSize) { row ->
            var sum = bias[row]
            val offset = row * input.size
            for (column in input.indices) sum += weights[offset + column] * input[column]
            sum
        }
    }

    fun linearBackward(
        input: FloatArray,
        weights: FloatArray,
        outputGradient: FloatArray
    ): LinearBackward {
        val outputSize = outputGradient.size
        require(weights.size == outputSize * input.size)
        val inputGradient = FloatArray(input.size)
        val weightGradient = FloatArray(weights.size)
        val biasGradient = outputGradient.copyOf()
        for (row in 0 until outputSize) {
            val offset = row * input.size
            for (column in input.indices) {
                weightGradient[offset + column] = outputGradient[row] * input[column]
                inputGradient[column] += weights[offset + column] * outputGradient[row]
            }
        }
        return LinearBackward(inputGradient, weightGradient, biasGradient)
    }

    fun softmaxCrossEntropy(logits: FloatArray, targetIndex: Int): SoftmaxCrossEntropy {
        require(logits.isNotEmpty() && targetIndex in logits.indices)
        var maxLogit = -Float.MAX_VALUE
        for (value in logits) if (value > maxLogit) maxLogit = value
        val probabilities = FloatArray(logits.size)
        var denominator = 0.0
        for (i in logits.indices) {
            probabilities[i] = exp((logits[i] - maxLogit).toDouble()).toFloat()
            denominator += probabilities[i]
        }
        val targetProbability = (probabilities[targetIndex].toDouble() / denominator).coerceAtLeast(1e-30)
        for (i in probabilities.indices) {
            probabilities[i] = probabilities[i] / denominator.toFloat() - if (i == targetIndex) 1f else 0f
        }
        return SoftmaxCrossEntropy(-kotlin.math.ln(targetProbability.toDouble()).toFloat(), probabilities)
    }

    fun geluForward(value: Float): Float {
        val inner = 0.7978846f * (value + 0.044715f * value * value * value)
        return 0.5f * value * (1f + tanh(inner))
    }

    fun geluDerivative(value: Float): Float {
        val c = 0.7978846f
        val x2 = value * value
        val inner = c * (value + 0.044715f * value * x2)
        val t = tanh(inner)
        val innerDerivative = c * (1f + 3f * 0.044715f * x2)
        return 0.5f * (1f + t) + 0.5f * value * (1f - t * t) * innerDerivative
    }
}
