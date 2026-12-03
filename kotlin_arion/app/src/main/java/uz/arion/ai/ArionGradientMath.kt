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

    data class CausalAttentionCache(
        val query: FloatArray,
        val keys: Array<FloatArray>,
        val values: Array<FloatArray>,
        val probabilities: Array<FloatArray>,
        val headCount: Int,
        val headDimension: Int
    )
    data class CausalAttentionBackward(
        val queryGradient: FloatArray,
        val keyGradients: Array<FloatArray>,
        val valueGradients: Array<FloatArray>
    )

    /**
     * One causal attention query across its visible key/value prefix.
     * Layout is concatenated heads: [headCount * headDimension].
     * This primitive is suitable for accumulating gradients over query positions.
     */
    fun causalAttentionForward(
        query: FloatArray,
        keys: Array<FloatArray>,
        values: Array<FloatArray>,
        headCount: Int
    ): Pair<FloatArray, CausalAttentionCache> {
        require(keys.isNotEmpty() && keys.size == values.size)
        require(headCount > 0 && query.isNotEmpty() && query.size % headCount == 0)
        val dimension = query.size / headCount
        require(keys.all { it.size == query.size } && values.all { it.size == query.size })
        val probabilities = Array(headCount) { FloatArray(keys.size) }
        val output = FloatArray(query.size)
        val scale = sqrt(dimension.toFloat())
        for (head in 0 until headCount) {
            val offset = head * dimension
            val scores = FloatArray(keys.size)
            var maxScore = -Float.MAX_VALUE
            for (s in keys.indices) {
                var dot = 0f
                for (d in 0 until dimension) dot += query[offset + d] * keys[s][offset + d]
                scores[s] = dot / scale
                if (scores[s] > maxScore) maxScore = scores[s]
            }
            var denominator = 0.0
            for (s in scores.indices) {
                scores[s] = exp((scores[s] - maxScore).toDouble()).toFloat()
                denominator += scores[s].toDouble()
            }
            for (s in scores.indices) {
                val probability = (scores[s].toDouble() / denominator).toFloat()
                probabilities[head][s] = probability
                for (d in 0 until dimension) {
                    output[offset + d] += probability * values[s][offset + d]
                }
            }
        }
        return output to CausalAttentionCache(
            query.copyOf(), Array(keys.size) { keys[it].copyOf() },
            Array(values.size) { values[it].copyOf() }, probabilities, headCount, dimension
        )
    }

    fun causalAttentionBackward(
        outputGradient: FloatArray,
        cache: CausalAttentionCache
    ): CausalAttentionBackward {
        require(outputGradient.size == cache.query.size)
        val queryGradient = FloatArray(cache.query.size)
        val keyGradients = Array(cache.keys.size) { FloatArray(cache.query.size) }
        val valueGradients = Array(cache.values.size) { FloatArray(cache.query.size) }
        val scale = sqrt(cache.headDimension.toFloat())
        for (head in 0 until cache.headCount) {
            val offset = head * cache.headDimension
            val probabilities = cache.probabilities[head]
            val probabilityGradients = FloatArray(cache.keys.size)
            var weightedProbabilityGradient = 0f
            for (s in cache.keys.indices) {
                var dot = 0f
                for (d in 0 until cache.headDimension) {
                    dot += outputGradient[offset + d] * cache.values[s][offset + d]
                    valueGradients[s][offset + d] += probabilities[s] * outputGradient[offset + d]
                }
                probabilityGradients[s] = dot
                weightedProbabilityGradient += probabilities[s] * dot
            }
            for (s in cache.keys.indices) {
                val scoreGradient = probabilities[s] *
                    (probabilityGradients[s] - weightedProbabilityGradient)
                for (d in 0 until cache.headDimension) {
                    queryGradient[offset + d] += scoreGradient * cache.keys[s][offset + d] / scale
                    keyGradients[s][offset + d] += scoreGradient * cache.query[offset + d] / scale
                }
            }
        }
        return CausalAttentionBackward(queryGradient, keyGradients, valueGradients)
    }


    data class CausalSequenceAttentionCache(
        val perPosition: Array<CausalAttentionCache>,
        val sequenceLength: Int
    )
    data class CausalSequenceAttentionBackward(
        val inputQueryGradients: Array<FloatArray>,
        val inputKeyGradients: Array<FloatArray>,
        val inputValueGradients: Array<FloatArray>
    )

    /** Full causal self-attention over a sequence; position t can see positions 0..t only. */
    fun causalSequenceAttentionForward(
        inputs: Array<FloatArray>,
        headCount: Int
    ): Pair<Array<FloatArray>, CausalSequenceAttentionCache> {
        require(inputs.isNotEmpty())
        val dimension = inputs[0].size
        require(dimension > 0 && inputs.all { it.size == dimension })
        val outputs = Array(inputs.size) { FloatArray(dimension) }
        val caches = Array(inputs.size) { t ->
            val prefix = Array(t + 1) { inputs[it] }
            val (output, cache) = causalAttentionForward(inputs[t], prefix, prefix, headCount)
            outputs[t] = output
            cache
        }
        return outputs to CausalSequenceAttentionCache(caches, inputs.size)
    }

    /**
     * Backpropagates through all causal query positions and sums each later query's
     * contributions into the earlier key/value positions it attended to.
     */
    fun causalSequenceAttentionBackward(
        outputGradients: Array<FloatArray>,
        cache: CausalSequenceAttentionCache
    ): CausalSequenceAttentionBackward {
        require(outputGradients.size == cache.sequenceLength)
        val dimension = cache.perPosition.first().query.size
        require(outputGradients.all { it.size == dimension })
        val queryGradients = Array(cache.sequenceLength) { FloatArray(dimension) }
        val keyGradients = Array(cache.sequenceLength) { FloatArray(dimension) }
        val valueGradients = Array(cache.sequenceLength) { FloatArray(dimension) }
        for (t in 0 until cache.sequenceLength) {
            val local = causalAttentionBackward(outputGradients[t], cache.perPosition[t])
            local.queryGradient.copyInto(queryGradients[t])
            for (s in 0..t) {
                for (d in 0 until dimension) {
                    keyGradients[s][d] += local.keyGradients[s][d]
                    valueGradients[s][d] += local.valueGradients[s][d]
                }
            }
        }
        return CausalSequenceAttentionBackward(queryGradients, keyGradients, valueGradients)
    }


    data class FeedForwardCache(
        val input: FloatArray,
        val preActivation: FloatArray,
        val activated: FloatArray,
        val firstWeights: FloatArray,
        val secondWeights: FloatArray
    )
    data class FeedForwardBackward(
        val inputGradient: FloatArray,
        val firstWeightGradient: FloatArray,
        val firstBiasGradient: FloatArray,
        val secondWeightGradient: FloatArray,
        val secondBiasGradient: FloatArray
    )

    /** Two-linear-layer GELU feed-forward network used inside a Transformer block. */
    fun feedForwardForward(
        input: FloatArray,
        firstWeights: FloatArray,
        firstBias: FloatArray,
        hiddenSize: Int,
        secondWeights: FloatArray,
        secondBias: FloatArray
    ): Pair<FloatArray, FeedForwardCache> {
        require(firstWeights.size == hiddenSize * input.size && firstBias.size == hiddenSize)
        require(secondWeights.size == secondBias.size * hiddenSize)
        val preActivation = linearForward(input, firstWeights, firstBias, hiddenSize)
        val activated = FloatArray(hiddenSize) { geluForward(preActivation[it]) }
        val output = linearForward(activated, secondWeights, secondBias, secondBias.size)
        return output to FeedForwardCache(
            input.copyOf(), preActivation, activated,
            firstWeights.copyOf(), secondWeights.copyOf()
        )
    }

    fun feedForwardBackward(
        outputGradient: FloatArray,
        cache: FeedForwardCache
    ): FeedForwardBackward {
        val second = linearBackward(cache.activated, cache.secondWeights, outputGradient)
        val activationGradient = FloatArray(cache.preActivation.size) { i ->
            second.inputGradient[i] * geluDerivative(cache.preActivation[i])
        }
        val first = linearBackward(cache.input, cache.firstWeights, activationGradient)
        return FeedForwardBackward(
            first.inputGradient, first.weightGradient, first.biasGradient,
            second.weightGradient, second.biasGradient
        )
    }

}
