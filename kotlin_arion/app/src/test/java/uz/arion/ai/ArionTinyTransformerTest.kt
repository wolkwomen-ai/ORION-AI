package uz.arion.ai

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArionTinyTransformerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun tokenizerFile(name: String = "tokenizer.bpe", bytes: ByteArray = byteArrayOf(1, 2, 3)): File {
        val file = File(temporaryFolder.root, name)
        file.writeBytes(bytes)
        return file
    }

    @Test
    fun trainingProducesFiniteLossAndPersistsIdenticalLogits() {
        val tokenizer = tokenizerFile()
        val modelFile = File(temporaryFolder.root, "model.arn")
        val model = ArionTinyTransformer(modelFile, tokenizer, 300, 16)
        val tokens = intArrayOf(10, 11, 12, 13, 10, 11, 12, 13)

        val report = model.trainOutputHead(tokens, steps = 8, learningRate = 0.001f)
        assertEquals(8, report.steps)
        assertEquals(8L, report.totalTrainedTokens)
        assertTrue(report.averageLoss.isFinite())
        assertTrue(model.isTrained())
        model.save()

        val expected = model.nextTokenLogits(intArrayOf(10, 11, 12))
        val restored = ArionTinyTransformer(modelFile, tokenizer, 300, 16)
        assertTrue(restored.isTrained())
        assertEquals(8L, restored.trainedTokenCount())
        val actual = restored.nextTokenLogits(intArrayOf(10, 11, 12))
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) {
            assertEquals("logit[$i]", expected[i].toDouble(), actual[i].toDouble(), 0.000001)
        }
    }

    @Test
    fun outputHeadTrainingReducesLossOnRepeatedTrainingSequence() {
        val tokenizer = tokenizerFile()
        val model = ArionTinyTransformer(File(temporaryFolder.root, "loss.arn"), tokenizer, 300, 16)
        val tokens = intArrayOf(10, 11, 12, 13, 10, 11, 12, 13, 10, 11, 12, 13)
        val before = model.averageNextTokenLoss(tokens)
        model.trainOutputHead(tokens, steps = 400, learningRate = 0.003f)
        val after = model.averageNextTokenLoss(tokens)
        assertTrue("loss should fall: before=$before after=$after", after < before)
    }

    @Test
    fun causalAttentionDoesNotLetFutureTokensChangeEarlierLogits() {
        val tokenizer = tokenizerFile()
        val model = ArionTinyTransformer(File(temporaryFolder.root, "causal.arn"), tokenizer, 300, 16)
        val prefix = intArrayOf(10, 11, 12)
        val withFuture = intArrayOf(10, 11, 12, 13, 14)
        val expected = model.nextTokenLogits(prefix)
        val actual = model.nextTokenLogitsAt(withFuture, positionIndex = 2)
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) {
            assertEquals("causal[$i]", expected[i].toDouble(), actual[i].toDouble(), 0.000001)
        }
    }

    @Test
    fun tokenizerMismatchRejectsCheckpointAndReportsReason() {
        val tokenizer = tokenizerFile()
        val modelFile = File(temporaryFolder.root, "model.arn")
        val model = ArionTinyTransformer(modelFile, tokenizer, 300, 16)
        model.trainOutputHead(intArrayOf(10, 11, 12, 13), steps = 2)
        model.save()

        val changedTokenizer = tokenizerFile("changed-tokenizer.bpe", byteArrayOf(9, 8, 7))
        val rejected = ArionTinyTransformer(modelFile, changedTokenizer, 300, 16)
        assertFalse(rejected.isTrained())
        assertNotNull(rejected.loadWarning())
    }

    @Test
    fun generationKeepsInputPrefixAndAddsRequestedTokens() {
        val tokenizer = tokenizerFile()
        val model = ArionTinyTransformer(File(temporaryFolder.root, "fresh.arn"), tokenizer, 300, 16)
        val prefix = intArrayOf(10, 11, 12)
        val generated = model.generate(prefix, maxNewTokens = 3)
        assertEquals(6, generated.size)
        assertArrayEquals(prefix, generated.copyOfRange(0, prefix.size))
    }
}
