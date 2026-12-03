package uz.arion.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class ArionTransformerBlockParameterGradientTest {
    private fun numeric(value: Float, fn: (Float) -> Float): Float {
        val e = 0.001f
        return (fn(value + e) - fn(value - e)) / (2f * e)
    }

    @Test
    fun everyParameterGroupHasCorrectGradient() {
        val x = arrayOf(
            floatArrayOf(0.2f, -0.3f, 0.4f, 0.1f),
            floatArrayOf(-0.1f, 0.5f, 0.3f, -0.2f)
        )
        val g1 = FloatArray(4) { 1f + it * 0.02f }
        val b1 = FloatArray(4) { it * 0.01f }
        val g2 = FloatArray(4) { 1f - it * 0.015f }
        val b2 = FloatArray(4) { -it * 0.008f }
        val wq = FloatArray(16) { (it - 7) * 0.013f }
        val wk = FloatArray(16) { (it - 5) * -0.009f }
        val wv = FloatArray(16) { (it - 8) * 0.011f }
        val wo = FloatArray(16) { (it - 6) * 0.008f }
        val qB = FloatArray(4) { it * 0.01f }
        val kB = FloatArray(4) { -it * 0.008f }
        val vB = FloatArray(4) { it * 0.006f }
        val oB = FloatArray(4) { -it * 0.004f }
        val w1 = FloatArray(32) { (it - 15) * 0.004f }
        val fB1 = FloatArray(8) { it * 0.003f }
        val w2 = FloatArray(32) { (it - 15) * 0.002f }
        val fB2 = FloatArray(4) { -it * 0.002f }
        val upstream = arrayOf(
            floatArrayOf(0.3f, -0.2f, 0.5f, 0.1f),
            floatArrayOf(-0.4f, 0.6f, 0.2f, -0.3f)
        )

        fun objective(
            ng1: FloatArray = g1, nb1: FloatArray = b1,
            qw: FloatArray = wq, qb: FloatArray = qB,
            kw: FloatArray = wk, kb: FloatArray = kB,
            vw: FloatArray = wv, vb: FloatArray = vB,
            ow: FloatArray = wo, ob: FloatArray = oB,
            ng2: FloatArray = g2, nb2: FloatArray = b2,
            fw1: FloatArray = w1, fb1: FloatArray = fB1,
            fw2: FloatArray = w2, fb2: FloatArray = fB2
        ): Float {
            val output = ArionTransformerBlockMath.forward(
                x, ng1, nb1, qw, qb, kw, kb, vw, vb, ow, ob,
                ng2, nb2, fw1, fb1, fw2, fb2, 2
            ).first
            var value = 0f
            for (t in output.indices) for (d in output[t].indices) value += output[t][d] * upstream[t][d]
            return value
        }

        val (_, cache) = ArionTransformerBlockMath.forward(
            x, g1, b1, wq, qB, wk, kB, wv, vB, wo, oB,
            g2, b2, w1, fB1, w2, fB2, 2
        )
        val grad = ArionTransformerBlockMath.backward(upstream, cache)

        data class Group(
            val name: String,
            val values: FloatArray,
            val analytic: FloatArray,
            val evaluate: (FloatArray) -> Float
        )
        val groups = listOf(
            Group("ln1.gamma", g1, grad.norm1GammaGradient) { v -> objective(ng1 = v) },
            Group("ln1.beta", b1, grad.norm1BetaGradient) { v -> objective(nb1 = v) },
            Group("q.weight", wq, grad.queryWeightGradient) { v -> objective(qw = v) },
            Group("q.bias", qB, grad.queryBiasGradient) { v -> objective(qb = v) },
            Group("k.weight", wk, grad.keyWeightGradient) { v -> objective(kw = v) },
            Group("k.bias", kB, grad.keyBiasGradient) { v -> objective(kb = v) },
            Group("v.weight", wv, grad.valueWeightGradient) { v -> objective(vw = v) },
            Group("v.bias", vB, grad.valueBiasGradient) { v -> objective(vb = v) },
            Group("attn.out.weight", wo, grad.attentionOutputWeightGradient) { v -> objective(ow = v) },
            Group("attn.out.bias", oB, grad.attentionOutputBiasGradient) { v -> objective(ob = v) },
            Group("ln2.gamma", g2, grad.norm2GammaGradient) { v -> objective(ng2 = v) },
            Group("ln2.beta", b2, grad.norm2BetaGradient) { v -> objective(nb2 = v) },
            Group("ffn.1.weight", w1, grad.feedForwardFirstWeightGradient) { v -> objective(fw1 = v) },
            Group("ffn.1.bias", fB1, grad.feedForwardFirstBiasGradient) { v -> objective(fb1 = v) },
            Group("ffn.2.weight", w2, grad.feedForwardSecondWeightGradient) { v -> objective(fw2 = v) },
            Group("ffn.2.bias", fB2, grad.feedForwardSecondBiasGradient) { v -> objective(fb2 = v) }
        )
        for (group in groups) {
            val indices = listOf(0, group.values.size / 2, group.values.lastIndex).distinct()
            for (index in indices) {
                val expected = numeric(group.values[index]) { candidate ->
                    group.evaluate(group.values.copyOf().also { it[index] = candidate })
                }
                assertEquals("${group.name}[$index]", expected, group.analytic[index], 0.015f)
            }
        }
    }
}
