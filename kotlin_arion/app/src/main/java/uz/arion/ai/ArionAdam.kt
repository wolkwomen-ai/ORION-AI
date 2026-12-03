package uz.arion.ai

import kotlin.math.sqrt

/** Small stateful Adam optimizer for a single flattened parameter tensor. */
internal class ArionAdam(
    parameterCount: Int,
    private val beta1: Float = 0.9f,
    private val beta2: Float = 0.999f,
    private val epsilon: Float = 1e-8f
) {
    init {
        require(parameterCount > 0)
        require(beta1 >= 0f && beta1 < 1f && beta2 >= 0f && beta2 < 1f && epsilon > 0f)
    }

    private val firstMoment = FloatArray(parameterCount)
    private val secondMoment = FloatArray(parameterCount)
    var stepCount: Long = 0
        private set

    data class State(
        val stepCount: Long,
        val firstMoment: FloatArray,
        val secondMoment: FloatArray
    )

    @Synchronized fun update(parameters: FloatArray, gradients: FloatArray, learningRate: Float) {
        require(parameters.size == firstMoment.size && gradients.size == parameters.size)
        require(learningRate > 0f && learningRate.isFinite())
        require(gradients.all { it.isFinite() }) { "Gradient ichida NaN yoki Infinity bor." }
        stepCount++
        val correction1 = (1.0 - Math.pow(beta1.toDouble(), stepCount.toDouble())).toFloat()
        val correction2 = (1.0 - Math.pow(beta2.toDouble(), stepCount.toDouble())).toFloat()
        for (i in parameters.indices) {
            firstMoment[i] = beta1 * firstMoment[i] + (1f - beta1) * gradients[i]
            secondMoment[i] = beta2 * secondMoment[i] + (1f - beta2) * gradients[i] * gradients[i]
            val mHat = firstMoment[i] / correction1
            val vHat = secondMoment[i] / correction2
            parameters[i] -= learningRate * mHat / (sqrt(vHat) + epsilon)
            require(parameters[i].isFinite()) { "Adam vazni son jihatdan beqaror bo‘ldi." }
        }
    }

    @Synchronized fun snapshot(): State = State(
        stepCount, firstMoment.copyOf(), secondMoment.copyOf()
    )

    @Synchronized fun restore(state: State) {
        require(state.stepCount >= 0)
        require(state.firstMoment.size == firstMoment.size && state.secondMoment.size == secondMoment.size)
        require(state.firstMoment.all { it.isFinite() } && state.secondMoment.all { it.isFinite() && it >= 0f })
        state.firstMoment.copyInto(firstMoment)
        state.secondMoment.copyInto(secondMoment)
        stepCount = state.stepCount
    }
}
