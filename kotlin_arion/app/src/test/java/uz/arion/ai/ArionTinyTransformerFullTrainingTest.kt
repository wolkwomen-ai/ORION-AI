package uz.arion.ai

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArionTinyTransformerFullTrainingTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun fullTrainingUpdatesBackboneReducesLossAndRestoresAdamState() {
        val tokenizer = File(temporary.root, "tokenizer.bpe").apply { writeBytes(byteArrayOf(4, 5, 6, 7)) }
        val modelFile = File(temporary.root, "full-model.arn")
        val model = ArionTinyTransformer(modelFile, tokenizer, 300, 16)
        val tokens = intArrayOf(10, 11, 12, 13, 10, 11, 12, 13, 10, 11, 12, 13)
        val before = model.averageNextTokenLoss(tokens)
        val report = model.trainFullModel(tokens, steps = 12, learningRate = 0.0003f)
        val after = model.averageNextTokenLoss(tokens)

        assertEquals(12, report.steps)
        assertEquals(12L, model.fullTrainingStepCount())
        assertTrue(model.isFullyTrained())
        assertTrue(report.averageLoss.isFinite())
        assertTrue("full model loss should fall: before=$before after=$after", after < before)
        model.save()

        val expected = model.nextTokenLogits(intArrayOf(10, 11, 12))
        val restored = ArionTinyTransformer(modelFile, tokenizer, 300, 16)
        assertTrue(restored.isFullyTrained())
        assertEquals(model.fullTrainingStepCount(), restored.fullTrainingStepCount())
        val actual = restored.nextTokenLogits(intArrayOf(10, 11, 12))
        for (i in expected.indices) assertEquals(expected[i], actual[i], 1e-6f)

        val continued = restored.trainFullModel(tokens, steps = 1, learningRate = 0.0003f)
        assertEquals(13L, continued.optimizerSteps)
    }
}
