package uz.arion.ai

/** End-to-end causal multi-head self-attention with exact projection gradients. */
internal object ArionMultiHeadSelfAttention {
    data class Cache(
        val input: Array<FloatArray>,
        val queryProjection: ArionSequenceLinear.Cache,
        val keyProjection: ArionSequenceLinear.Cache,
        val valueProjection: ArionSequenceLinear.Cache,
        val attention: ArionGradientMath.CausalSequenceAttentionCache,
        val outputProjection: ArionSequenceLinear.Cache
    )

    data class Backward(
        val inputGradient: Array<FloatArray>,
        val queryWeightGradient: FloatArray,
        val queryBiasGradient: FloatArray,
        val keyWeightGradient: FloatArray,
        val keyBiasGradient: FloatArray,
        val valueWeightGradient: FloatArray,
        val valueBiasGradient: FloatArray,
        val outputWeightGradient: FloatArray,
        val outputBiasGradient: FloatArray
    )

    fun forward(
        inputs: Array<FloatArray>,
        queryWeights: FloatArray, queryBias: FloatArray,
        keyWeights: FloatArray, keyBias: FloatArray,
        valueWeights: FloatArray, valueBias: FloatArray,
        outputWeights: FloatArray, outputBias: FloatArray,
        headCount: Int
    ): Pair<Array<FloatArray>, Cache> {
        require(inputs.isNotEmpty() && headCount > 0)
        val dimension = inputs[0].size
        require(dimension > 0 && dimension % headCount == 0)
        val (q, qCache) = ArionSequenceLinear.forward(inputs, queryWeights, queryBias)
        val (k, kCache) = ArionSequenceLinear.forward(inputs, keyWeights, keyBias)
        val (v, vCache) = ArionSequenceLinear.forward(inputs, valueWeights, valueBias)
        val (attended, attentionCache) = ArionGradientMath.causalSequenceAttentionForward(
            Array(inputs.size) { t ->
                FloatArray(dimension) { d -> q[t][d] + 0f }.also { row ->
                    // Q is supplied as the query; K and V are stored in the attention cache below.
                }
            }, headCount
        )
        // Re-run the primitive with distinct Q/K/V projections. The sequence primitive's
        // self-attention API assumes Q=K=V, so use per-position prefix attention explicitly.
        val outputs = Array(inputs.size) { FloatArray(dimension) }
        val perPosition = Array(inputs.size) { t ->
            val prefixK = Array(t + 1) { k[it] }
            val prefixV = Array(t + 1) { v[it] }
            val (out, localCache) = ArionGradientMath.causalAttentionForward(q[t], prefixK, prefixV, headCount)
            outputs[t] = out
            localCache
        }
        val distinctCache = ArionGradientMath.CausalSequenceAttentionCache(perPosition, inputs.size)
        val (projected, outputCache) = ArionSequenceLinear.forward(outputs, outputWeights, outputBias)
        return projected to Cache(
            Array(inputs.size) { inputs[it].copyOf() },
            qCache, kCache, vCache, distinctCache, outputCache
        )
    }

    fun backward(
        outputGradients: Array<FloatArray>,
        cache: Cache
    ): Backward {
        val output = ArionSequenceLinear.backward(outputGradients, cache.outputProjection)
        val attention = ArionGradientMath.causalSequenceAttentionBackward(
            output.inputGradients, cache.attention
        )
        val query = ArionSequenceLinear.backward(attention.inputQueryGradients, cache.queryProjection)
        val key = ArionSequenceLinear.backward(attention.inputKeyGradients, cache.keyProjection)
        val value = ArionSequenceLinear.backward(attention.inputValueGradients, cache.valueProjection)
        val inputGradient = Array(cache.input.size) { t ->
            FloatArray(cache.input[t].size) { d ->
                query.inputGradients[t][d] + key.inputGradients[t][d] + value.inputGradients[t][d]
            }
        }
        return Backward(
            inputGradient,
            query.weightGradient, query.biasGradient,
            key.weightGradient, key.biasGradient,
            value.weightGradient, value.biasGradient,
            output.weightGradient, output.biasGradient
        )
    }
}
