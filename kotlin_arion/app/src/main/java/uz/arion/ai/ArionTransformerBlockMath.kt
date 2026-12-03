package uz.arion.ai

/** Pre-norm Transformer block: LayerNorm -> causal attention -> residual -> LayerNorm -> GELU FFN -> residual. */
internal object ArionTransformerBlockMath {
    data class Cache(
        val input: Array<FloatArray>,
        val norm1Caches: Array<ArionGradientMath.LayerNormCache>,
        val attentionCache: ArionMultiHeadSelfAttention.Cache,
        val residual: Array<FloatArray>,
        val norm2Caches: Array<ArionGradientMath.LayerNormCache>,
        val feedForwardCaches: Array<ArionGradientMath.FeedForwardCache>
    )

    data class Backward(
        val inputGradient: Array<FloatArray>,
        val norm1GammaGradient: FloatArray,
        val norm1BetaGradient: FloatArray,
        val queryWeightGradient: FloatArray,
        val queryBiasGradient: FloatArray,
        val keyWeightGradient: FloatArray,
        val keyBiasGradient: FloatArray,
        val valueWeightGradient: FloatArray,
        val valueBiasGradient: FloatArray,
        val attentionOutputWeightGradient: FloatArray,
        val attentionOutputBiasGradient: FloatArray,
        val norm2GammaGradient: FloatArray,
        val norm2BetaGradient: FloatArray,
        val feedForwardFirstWeightGradient: FloatArray,
        val feedForwardFirstBiasGradient: FloatArray,
        val feedForwardSecondWeightGradient: FloatArray,
        val feedForwardSecondBiasGradient: FloatArray
    )

    fun forward(
        inputs: Array<FloatArray>,
        norm1Gamma: FloatArray, norm1Beta: FloatArray,
        queryWeights: FloatArray, queryBias: FloatArray,
        keyWeights: FloatArray, keyBias: FloatArray,
        valueWeights: FloatArray, valueBias: FloatArray,
        attentionOutputWeights: FloatArray, attentionOutputBias: FloatArray,
        norm2Gamma: FloatArray, norm2Beta: FloatArray,
        ffFirstWeights: FloatArray, ffFirstBias: FloatArray,
        ffSecondWeights: FloatArray, ffSecondBias: FloatArray,
        headCount: Int
    ): Pair<Array<FloatArray>, Cache> {
        require(inputs.isNotEmpty())
        val (norm1, norm1Caches) = Array(inputs.size) { t ->
            ArionGradientMath.layerNormForward(inputs[t], norm1Gamma, norm1Beta)
        }.let { pairs ->
            Array(inputs.size) { pairs[it].first } to Array(inputs.size) { pairs[it].second }
        }
        val (attentionOutput, attentionCache) = ArionMultiHeadSelfAttention.forward(
            norm1, queryWeights, queryBias, keyWeights, keyBias, valueWeights, valueBias,
            attentionOutputWeights, attentionOutputBias, headCount
        )
        val residual = Array(inputs.size) { t ->
            FloatArray(inputs[t].size) { d -> inputs[t][d] + attentionOutput[t][d] }
        }
        val (norm2, norm2Caches) = Array(inputs.size) { t ->
            ArionGradientMath.layerNormForward(residual[t], norm2Gamma, norm2Beta)
        }.let { pairs ->
            Array(inputs.size) { pairs[it].first } to Array(inputs.size) { pairs[it].second }
        }
        val ffPairs = Array(inputs.size) { t ->
            ArionGradientMath.feedForwardForward(
                norm2[t], ffFirstWeights, ffFirstBias, ffFirstBias.size,
                ffSecondWeights, ffSecondBias
            )
        }
        val output = Array(inputs.size) { t ->
            FloatArray(inputs[t].size) { d -> residual[t][d] + ffPairs[t].first[d] }
        }
        return output to Cache(
            Array(inputs.size) { inputs[it].copyOf() },
            norm1Caches, attentionCache,
            Array(inputs.size) { residual[it].copyOf() },
            norm2Caches, Array(inputs.size) { ffPairs[it].second }
        )
    }

    fun backward(outputGradients: Array<FloatArray>, cache: Cache): Backward {
        require(outputGradients.size == cache.input.size)
        val length = cache.input.size
        val dimension = cache.input[0].size
        val norm1Gamma = FloatArray(dimension)
        val norm1Beta = FloatArray(dimension)
        val norm2Gamma = FloatArray(dimension)
        val norm2Beta = FloatArray(dimension)
        val ffW1 = FloatArray(cache.feedForwardCaches[0].firstWeights.size)
        val ffB1 = FloatArray(cache.feedForwardCaches[0].preActivation.size)
        val ffW2 = FloatArray(cache.feedForwardCaches[0].secondWeights.size)
        val ffB2 = FloatArray(dimension)
        val residualGradient = Array(length) { outputGradients[it].copyOf() }
        val norm2Gradient = Array(length) { FloatArray(dimension) }

        for (t in 0 until length) {
            val ff = ArionGradientMath.feedForwardBackward(outputGradients[t], cache.feedForwardCaches[t])
            for (d in 0 until dimension) {
                residualGradient[t][d] += 0f // explicit residual identity path
                norm2Gradient[t][d] = ff.inputGradient[d]
            }
            for (i in ffW1.indices) ffW1[i] += ff.firstWeightGradient[i]
            for (i in ffB1.indices) ffB1[i] += ff.firstBiasGradient[i]
            for (i in ffW2.indices) ffW2[i] += ff.secondWeightGradient[i]
            for (i in ffB2.indices) ffB2[i] += ff.secondBiasGradient[i]
        }

        val attentionOutputGradient = Array(length) { FloatArray(dimension) }
        for (t in 0 until length) {
            val ln2 = ArionGradientMath.layerNormBackward(norm2Gradient[t], cache.norm2Caches[t])
            for (d in 0 until dimension) {
                residualGradient[t][d] += ln2.inputGradient[d]
                norm2Gamma[d] += ln2.gammaGradient[d]
                norm2Beta[d] += ln2.betaGradient[d]
            }
            attentionOutputGradient[t] = residualGradient[t].copyOf()
        }

        val attention = ArionMultiHeadSelfAttention.backward(attentionOutputGradient, cache.attentionCache)
        val inputGradient = Array(length) { FloatArray(dimension) }
        for (t in 0 until length) {
            val ln1 = ArionGradientMath.layerNormBackward(attention.inputGradient[t], cache.norm1Caches[t])
            for (d in 0 until dimension) {
                inputGradient[t][d] = outputGradients[t][d] + ln1.inputGradient[d]
                norm1Gamma[d] += ln1.gammaGradient[d]
                norm1Beta[d] += ln1.betaGradient[d]
            }
        }
        return Backward(
            inputGradient, norm1Gamma, norm1Beta,
            attention.queryWeightGradient, attention.queryBiasGradient,
            attention.keyWeightGradient, attention.keyBiasGradient,
            attention.valueWeightGradient, attention.valueBiasGradient,
            attention.outputWeightGradient, attention.outputBiasGradient,
            norm2Gamma, norm2Beta, ffW1, ffB1, ffW2, ffB2
        )
    }
}
