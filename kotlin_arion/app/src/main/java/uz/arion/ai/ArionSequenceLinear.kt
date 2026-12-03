package uz.arion.ai

/**
 * Shared affine projection over a token sequence.
 * Weights are row-major [outputSize, inputSize] and are shared at every position.
 * Backward sums parameter gradients across all positions, as required for Q/K/V
 * and attention-output projections in a Transformer.
 */
internal object ArionSequenceLinear {
    data class Cache(
        val inputs: Array<FloatArray>,
        val weights: FloatArray,
        val outputSize: Int
    )

    data class Backward(
        val inputGradients: Array<FloatArray>,
        val weightGradient: FloatArray,
        val biasGradient: FloatArray
    )

    fun forward(
        inputs: Array<FloatArray>,
        weights: FloatArray,
        bias: FloatArray
    ): Pair<Array<FloatArray>, Cache> {
        require(inputs.isNotEmpty())
        val inputSize = inputs[0].size
        val outputSize = bias.size
        require(inputSize > 0 && outputSize > 0)
        require(inputs.all { it.size == inputSize })
        require(weights.size == inputSize * outputSize)
        val outputs = Array(inputs.size) { t ->
            ArionGradientMath.linearForward(inputs[t], weights, bias, outputSize)
        }
        return outputs to Cache(
            Array(inputs.size) { inputs[it].copyOf() },
            weights.copyOf(),
            outputSize
        )
    }

    fun backward(
        outputGradients: Array<FloatArray>,
        cache: Cache
    ): Backward {
        require(outputGradients.size == cache.inputs.size)
        require(outputGradients.all { it.size == cache.outputSize })
        val inputGradients = Array(cache.inputs.size) { FloatArray(cache.inputs[0].size) }
        val weightGradient = FloatArray(cache.weights.size)
        val biasGradient = FloatArray(cache.outputSize)
        for (t in cache.inputs.indices) {
            val local = ArionGradientMath.linearBackward(
                cache.inputs[t], cache.weights, outputGradients[t]
            )
            local.inputGradient.copyInto(inputGradients[t])
            for (i in weightGradient.indices) weightGradient[i] += local.weightGradient[i]
            for (i in biasGradient.indices) biasGradient[i] += local.biasGradient[i]
        }
        return Backward(inputGradients, weightGradient, biasGradient)
    }
}
