package uz.arion.ai

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Random
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Compact decoder-only Transformer inference engine for ARION.
 *
 * Includes a compact end-to-end teacher-forced trainer for all Transformer parameter groups.
 * The architecture and dataset are deliberately tiny; successful optimization does not imply
 * general-purpose conversational ability.
 */
class ArionTinyTransformer(
    private val modelFile: File,
    private val tokenizerFile: File,
    val vocabularySize: Int,
    private val contextLength: Int = 64
) {
    companion object {
        private const val MAGIC = "ARIONTR1"
        private const val VERSION = 5
        private const val D = 32
        private const val HEADS = 2
        private const val HEAD_DIM = D / HEADS
        private const val FF = 64
        private const val BLOCKS = 2
        private const val MAX_VOCAB = 4096
    }

    private data class Block(
        val wq: FloatArray, val wk: FloatArray, val wv: FloatArray, val wo: FloatArray,
        val w1: FloatArray, val b1: FloatArray, val w2: FloatArray, val b2: FloatArray,
        val ln1g: FloatArray, val ln1b: FloatArray,
        val ln2g: FloatArray, val ln2b: FloatArray
    )

    private val embedding = FloatArray(vocabularySize * D)
    private val outputHead = FloatArray(vocabularySize * D)
    private val position = FloatArray(contextLength * D)
    private val blocks = ArrayList<Block>(BLOCKS)
    private val finalGamma = FloatArray(D) { 1f }
    private val finalBeta = FloatArray(D)
    @Volatile private var loaded = false
    @Volatile private var trainedTokens = 0L
    @Volatile private var optimizerSteps = 0L
    @Volatile private var fullTrainingSteps = 0L
    @Volatile private var checkpointWarning: String? = null
    private val fullOptimizers = LinkedHashMap<String, ArionAdam>()
    private val adamM = FloatArray(vocabularySize * D)
    private val adamV = FloatArray(vocabularySize * D)

    init {
        require(vocabularySize in 256..MAX_VOCAB) { "Transformer lug‘ati hajmi noto‘g‘ri." }
        require(contextLength in 8..256) { "Kontekst uzunligi noto‘g‘ri." }
        initialize()
        if (modelFile.isFile) {
            runCatching { load() }.onFailure { error ->
                // A corrupt or incompatible checkpoint must never leave partially loaded weights.
                initialize()
                checkpointWarning = error.message ?: "Checkpointni yuklab bo‘lmadi."
            }
        }
    }

    @Synchronized fun isReady(): Boolean = loaded
    @Synchronized fun loadWarning(): String? = checkpointWarning
    @Synchronized fun isTrained(): Boolean = trainedTokens > 0
    @Synchronized fun isFullyTrained(): Boolean = fullTrainingSteps > 0
    @Synchronized fun fullTrainingStepCount(): Long = fullTrainingSteps
    @Synchronized fun trainedTokenCount(): Long = trainedTokens
    fun modelDescription(): String =
        "Decoder-only Transformer: $BLOCKS blok, $HEADS bosh, d=$D, FFN=$FF, context=$contextLength. " +
            if (fullTrainingSteps > 0) "To‘liq blok bo‘yicha o‘qitish bajarilgan: $fullTrainingSteps qadam, $trainedTokens token."
            else if (trainedTokens > 0) "Faqat chiqish qatlami o‘qitilgan: $trainedTokens token; Transformer asosiy vaznlari muzlatilgan."
            else "Hali o‘qitilmagan."

    private fun tokenizerHash(): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(tokenizerFile.readBytes())

    private fun initialize() {
        val random = Random(20261203L + vocabularySize * 31L + contextLength)
        fun weights(size: Int, fanIn: Int): FloatArray {
            val scale = sqrt(2.0 / fanIn).toFloat()
            return FloatArray(size) { (random.nextFloat() * 2f - 1f) * scale }
        }
        for (i in embedding.indices) embedding[i] = (random.nextFloat() * 2f - 1f) * 0.02f
        embedding.copyInto(outputHead)
        for (i in position.indices) position[i] = (random.nextFloat() * 2f - 1f) * 0.02f
        blocks.clear()
        repeat(BLOCKS) {
            blocks.add(Block(
                weights(D * D, D), weights(D * D, D), weights(D * D, D), weights(D * D, D),
                weights(FF * D, D), FloatArray(FF), weights(D * FF, FF), FloatArray(D),
                FloatArray(D) { 1f }, FloatArray(D),
                FloatArray(D) { 1f }, FloatArray(D)
            ))
        }
        adamM.fill(0f)
        adamV.fill(0f)
        trainedTokens = 0L
        optimizerSteps = 0L
        fullTrainingSteps = 0L
        fullOptimizers.clear()
        loaded = false
    }

    private fun layerNorm(x: FloatArray, gamma: FloatArray, beta: FloatArray): FloatArray {
        val mean = x.average().toFloat()
        var variance = 0f
        for (v in x) { val d = v - mean; variance += d * d }
        variance /= D
        val inv = 1f / sqrt(variance + 1e-5f)
        return FloatArray(D) { (x[it] - mean) * inv * gamma[it] + beta[it] }
    }

    private fun linear(x: FloatArray, w: FloatArray, out: Int): FloatArray {
        val result = FloatArray(out)
        for (o in 0 until out) {
            var sum = 0f
            val base = o * x.size
            for (i in x.indices) sum += w[base + i] * x[i]
            result[o] = sum
        }
        return result
    }

    private fun gelu(x: Float): Float {
        val c = 0.7978846f
        val inner = c * (x + 0.044715f * x * x * x)
        return 0.5f * x * (1f + kotlin.math.tanh(inner))
    }

    /** Returns the hidden state at one position; causal attention excludes all later positions. */
    private fun forwardHiddenAt(tokenIds: IntArray, requestedPosition: Int): FloatArray {
        require(tokenIds.isNotEmpty()) { "Kirish tokenlari bo‘sh." }
        require(tokenIds.all { it in 0 until vocabularySize }) { "Token ID lug‘atdan tashqarida." }
        val ids = tokenIds.takeLast(contextLength)
        val localPosition = requestedPosition - (tokenIds.size - ids.size)
        require(localPosition in ids.indices) { "So‘ralgan pozitsiya kontekstdan tashqarida." }
        val states = Array(ids.size) { i ->
            FloatArray(D) { d -> embedding[ids[i] * D + d] + position[i * D + d] }
        }

        for (block in blocks) {
            val normalized = Array(states.size) { i -> layerNorm(states[i], block.ln1g, block.ln1b) }
            val q = Array(states.size) { i -> linear(normalized[i], block.wq, D) }
            val k = Array(states.size) { i -> linear(normalized[i], block.wk, D) }
            val v = Array(states.size) { i -> linear(normalized[i], block.wv, D) }
            val attended = Array(states.size) { FloatArray(D) }

            for (t in states.indices) {
                for (head in 0 until HEADS) {
                    val offset = head * HEAD_DIM
                    val scores = FloatArray(t + 1)
                    var maxScore = -Float.MAX_VALUE
                    for (s in 0..t) {
                        var dot = 0f
                        for (d in 0 until HEAD_DIM) dot += q[t][offset + d] * k[s][offset + d]
                        scores[s] = dot / sqrt(HEAD_DIM.toFloat())
                        if (scores[s] > maxScore) maxScore = scores[s]
                    }
                    var denom = 0.0
                    for (s in scores.indices) { scores[s] = exp((scores[s] - maxScore).toDouble()).toFloat(); denom += scores[s] }
                    for (s in scores.indices) {
                        val probability = (scores[s] / denom).toFloat()
                        for (d in 0 until HEAD_DIM) attended[t][offset + d] += probability * v[s][offset + d]
                    }
                }
            }

            for (t in states.indices) {
                val projected = linear(attended[t], block.wo, D)
                val residual = FloatArray(D) { states[t][it] + projected[it] }
                val ffInput = layerNorm(residual, block.ln2g, block.ln2b)
                val hidden = linear(ffInput, block.w1, FF)
                for (i in hidden.indices) hidden[i] = gelu(hidden[i] + block.b1[i])
                val ffOutput = linear(hidden, block.w2, D)
                states[t] = FloatArray(D) { residual[it] + ffOutput[it] + block.b2[it] }
            }
        }

        return layerNorm(states[localPosition], finalGamma, finalBeta)
    }

    private fun forwardLastHidden(tokenIds: IntArray): FloatArray =
        forwardHiddenAt(tokenIds, tokenIds.lastIndex)

    private fun logitsFromHidden(hidden: FloatArray): FloatArray =
        FloatArray(vocabularySize) { token ->
            var score = 0f
            val base = token * D
            for (d in 0 until D) score += outputHead[base + d] * hidden[d]
            score
        }

    /** Returns next-token logits at the final input position. */
    @Synchronized fun nextTokenLogits(tokenIds: IntArray): FloatArray =
        logitsFromHidden(forwardLastHidden(tokenIds))

    /** Test/diagnostic seam: later tokens must not affect logits at an earlier position. */
    @Synchronized fun nextTokenLogitsAt(tokenIds: IntArray, positionIndex: Int): FloatArray =
        logitsFromHidden(forwardHiddenAt(tokenIds, positionIndex))

    /** Measures mean next-token cross-entropy on a fixed sequence without changing model weights. */
    @Synchronized fun averageNextTokenLoss(tokenIds: IntArray): Float {
        require(tokenIds.size >= 3) { "Baholash uchun kamida 3 ta token kerak." }
        require(tokenIds.all { it in 0 until vocabularySize }) { "Korpusda noma’lum token bor." }
        var total = 0.0
        var count = 0
        for (targetIndex in 1 until tokenIds.size) {
            val start = maxOf(0, targetIndex - contextLength)
            val context = tokenIds.copyOfRange(start, targetIndex)
            val target = tokenIds[targetIndex]
            val logits = logitsFromHidden(forwardLastHidden(context))
            var maxLogit = -Float.MAX_VALUE
            for (value in logits) if (value > maxLogit) maxLogit = value
            var denominator = 0.0
            for (value in logits) denominator += exp((value - maxLogit).toDouble())
            total += kotlin.math.ln(denominator) - (logits[target] - maxLogit).toDouble()
            count++
        }
        return (total / count).toFloat()
    }

    /**
     * Trains a separate linear output projection with exact next-token cross-entropy gradients.
     * The Transformer backbone (token embeddings, attention, FFN and normalization) is frozen.
     * This is a trainable output head, NOT full end-to-end Transformer backpropagation.
     */
    @Synchronized fun trainOutputHead(
        tokenIds: IntArray,
        steps: Int = 100,
        learningRate: Float = 0.003f
    ): TrainingReport {
        require(tokenIds.size >= 3) { "O‘qitish uchun kamida 3 ta token kerak." }
        require(tokenIds.all { it in 0 until vocabularySize }) { "Korpusda noma’lum token bor." }
        val count = steps.coerceIn(1, 2000)
        val lr = learningRate.coerceIn(0.00001f, 0.02f)
        val beta1 = 0.9f
        val beta2 = 0.999f
        val epsilon = 1e-8f
        var lossTotal = 0.0
        var used = 0
        for (step in 0 until count) {
            val targetIndex = 1 + (step % (tokenIds.size - 1))
            val start = maxOf(0, targetIndex - contextLength)
            val context = tokenIds.copyOfRange(start, targetIndex)
            val target = tokenIds[targetIndex]
            val hidden = forwardLastHidden(context)
            val logits = logitsFromHidden(hidden)
            var maxLogit = -Float.MAX_VALUE
            for (value in logits) if (value > maxLogit) maxLogit = value
            val probabilities = FloatArray(vocabularySize)
            var denominator = 0.0
            for (i in logits.indices) {
                probabilities[i] = exp((logits[i] - maxLogit).toDouble()).toFloat()
                denominator += probabilities[i]
            }
            val targetProbability = (probabilities[target] / denominator).coerceAtLeast(1e-12)
            lossTotal += -kotlin.math.ln(targetProbability.toDouble())
            val stepNumber = optimizerSteps + 1
            val correction1 = 1.0 - Math.pow(beta1.toDouble(), stepNumber.toDouble())
            val correction2 = 1.0 - Math.pow(beta2.toDouble(), stepNumber.toDouble())
            for (token in 0 until vocabularySize) {
                val probability = (probabilities[token] / denominator).toFloat()
                val error = probability - if (token == target) 1f else 0f
                val base = token * D
                for (d in 0 until D) {
                    val index = base + d
                    val gradient = (error * hidden[d]).coerceIn(-1f, 1f)
                    adamM[index] = beta1 * adamM[index] + (1f - beta1) * gradient
                    adamV[index] = beta2 * adamV[index] + (1f - beta2) * gradient * gradient
                    val mHat = (adamM[index] / correction1).toFloat()
                    val vHat = (adamV[index] / correction2).toFloat()
                    outputHead[index] -= lr * mHat / (sqrt(vHat) + epsilon)
                }
            }
            optimizerSteps++
            trainedTokens++
            used++
        }
        loaded = true
        return TrainingReport(used, trainedTokens, optimizerSteps, (lossTotal / used).toFloat())
    }


    private fun updateFullParameter(name: String, parameters: FloatArray, gradients: FloatArray, learningRate: Float) {
        val optimizer = fullOptimizers.getOrPut(name) { ArionAdam(parameters.size) }
        optimizer.update(parameters, gradients, learningRate)
    }

    data class FullTrainingReport(
        val steps: Int,
        val totalTrainedTokens: Long,
        val optimizerSteps: Long,
        val averageLoss: Float
    )

    /**
     * End-to-end teacher-forced training. Gradients pass through output head, final
     * LayerNorm, every causal-attention/FFN block, token embeddings and positions.
     * This updates every trainable parameter group with persistent Adam state.
     */
    @Synchronized fun trainFullModel(
        tokenIds: IntArray,
        steps: Int = 1,
        learningRate: Float = 0.0003f
    ): FullTrainingReport {
        require(tokenIds.size >= 3) { "To‘liq o‘qitish uchun kamida 3 token kerak." }
        require(tokenIds.all { it in 0 until vocabularySize }) { "Korpusda noma’lum token bor." }
        val count = steps.coerceIn(1, 100)
        val lr = learningRate.coerceIn(0.000001f, 0.003f)
        var totalLoss = 0.0
        var usedSteps = 0

        repeat(count) { step ->
            val windowLength = minOf(contextLength + 1, tokenIds.size)
            val maxStart = maxOf(0, tokenIds.size - windowLength)
            // Spread a small number of training windows across the entire corpus instead
            // of repeatedly learning only from the first few adjacent windows.
            val start = when {
                maxStart == 0 -> 0
                count == 1 -> maxStart / 2
                else -> ((step.toLong() * maxStart) / (count - 1)).toInt()
            }
            val window = tokenIds.copyOfRange(start, start + windowLength)
            val inputIds = window.copyOfRange(0, window.lastIndex)
            val targetIds = window.copyOfRange(1, window.size)
            val sequenceLength = inputIds.size
            val targetCount = targetIds.size.toFloat()

            var states = Array(sequenceLength) { t ->
                FloatArray(D) { d ->
                    embedding[inputIds[t] * D + d] + position[t * D + d]
                }
            }
            val blockCaches = ArrayList<ArionTransformerBlockMath.Cache>(blocks.size)
            for ((blockIndex, block) in blocks.withIndex()) {
                val (output, cache) = ArionTransformerBlockMath.forward(
                    states,
                    block.ln1g, block.ln1b,
                    block.wq, FloatArray(D), block.wk, FloatArray(D),
                    block.wv, FloatArray(D), block.wo, FloatArray(D),
                    block.ln2g, block.ln2b,
                    block.w1, block.b1, block.w2, block.b2, HEADS
                )
                blockCaches.add(cache)
                states = output
            }

            val hidden = Array(sequenceLength) { t ->
                ArionGradientMath.layerNormForward(states[t], finalGamma, finalBeta)
            }
            val outputHeadGradient = FloatArray(outputHead.size)
            val hiddenGradient = Array(sequenceLength) { FloatArray(D) }
            var loss = 0.0
            for (t in 0 until sequenceLength) {
                val logits = logitsFromHidden(hidden[t].first)
                val ce = ArionGradientMath.softmaxCrossEntropy(logits, targetIds[t])
                loss += ce.loss.toDouble()
                for (token in 0 until vocabularySize) {
                    val error = ce.logitsGradient[token] / targetCount
                    val base = token * D
                    for (d in 0 until D) {
                        outputHeadGradient[base + d] += error * hidden[t].first[d]
                        hiddenGradient[t][d] += outputHead[base + d] * error
                    }
                }
            }
            totalLoss += loss / targetCount

            val finalGammaGradient = FloatArray(D)
            val finalBetaGradient = FloatArray(D)
            val stateGradient = Array(sequenceLength) { FloatArray(D) }
            for (t in 0 until sequenceLength) {
                val ln = ArionGradientMath.layerNormBackward(hiddenGradient[t], hidden[t].second)
                for (d in 0 until D) {
                    // The output-head gradient was already averaged over target positions.
                    stateGradient[t][d] = ln.inputGradient[d]
                    finalGammaGradient[d] += ln.gammaGradient[d]
                    finalBetaGradient[d] += ln.betaGradient[d]
                }
            }

            var gradientThroughBlocks = stateGradient
            val blockGradients = arrayOfNulls<ArionTransformerBlockMath.Backward>(blocks.size)
            for (blockIndex in blocks.indices.reversed()) {
                val grad = ArionTransformerBlockMath.backward(
                    gradientThroughBlocks, blockCaches[blockIndex]
                )
                blockGradients[blockIndex] = grad
                gradientThroughBlocks = grad.inputGradient
            }

            val embeddingGradient = FloatArray(embedding.size)
            val positionGradient = FloatArray(position.size)
            for (t in 0 until sequenceLength) {
                val tokenBase = inputIds[t] * D
                val positionBase = t * D
                for (d in 0 until D) {
                    embeddingGradient[tokenBase + d] += gradientThroughBlocks[t][d]
                    positionGradient[positionBase + d] += gradientThroughBlocks[t][d]
                }
            }

            updateFullParameter("embedding", embedding, embeddingGradient, lr)
            updateFullParameter("position", position, positionGradient, lr)
            updateFullParameter("outputHead", outputHead, outputHeadGradient, lr)
            updateFullParameter("finalGamma", finalGamma, finalGammaGradient, lr)
            updateFullParameter("finalBeta", finalBeta, finalBetaGradient, lr)

            for (i in blocks.indices) {
                val b = blocks[i]
                val g = blockGradients[i] ?: error("Transformer gradient cache missing.")
                val prefix = "block.$i."
                updateFullParameter(prefix + "ln1g", b.ln1g, g.norm1GammaGradient, lr)
                updateFullParameter(prefix + "ln1b", b.ln1b, g.norm1BetaGradient, lr)
                updateFullParameter(prefix + "wq", b.wq, g.queryWeightGradient, lr)
                updateFullParameter(prefix + "wk", b.wk, g.keyWeightGradient, lr)
                updateFullParameter(prefix + "wv", b.wv, g.valueWeightGradient, lr)
                updateFullParameter(prefix + "wo", b.wo, g.attentionOutputWeightGradient, lr)
                updateFullParameter(prefix + "ln2g", b.ln2g, g.norm2GammaGradient, lr)
                updateFullParameter(prefix + "ln2b", b.ln2b, g.norm2BetaGradient, lr)
                updateFullParameter(prefix + "w1", b.w1, g.feedForwardFirstWeightGradient, lr)
                updateFullParameter(prefix + "b1", b.b1, g.feedForwardFirstBiasGradient, lr)
                updateFullParameter(prefix + "w2", b.w2, g.feedForwardSecondWeightGradient, lr)
                updateFullParameter(prefix + "b2", b.b2, g.feedForwardSecondBiasGradient, lr)
            }
            optimizerSteps++
            fullTrainingSteps++
            trainedTokens += targetIds.size
            usedSteps++
        }
        loaded = true
        return FullTrainingReport(usedSteps, trainedTokens, optimizerSteps, (totalLoss / usedSteps).toFloat())
    }

    data class TrainingReport(
        val steps: Int,
        val totalTrainedTokens: Long,
        val optimizerSteps: Long,
        val averageLoss: Float
    )

    /**
     * Greedy decoding with repetition controls. Tiny byte-BPE models trained on short
     * corpora can otherwise fall into a one- or two-token loop (for example "gagaga").
     * This improves decoding stability; it does not add knowledge the model was never taught.
     */
    @Synchronized fun generate(tokenIds: IntArray, maxNewTokens: Int = 32, temperature: Float = 0.8f): IntArray {
        val result = tokenIds.toMutableList()
        val temp = temperature.coerceIn(0.1f, 2f)
        for (step in 0 until maxNewTokens.coerceIn(1, 128)) {
            val logits = nextTokenLogits(result.toIntArray())
            val recentStart = maxOf(0, result.size - 32)
            val recentCounts = HashMap<Int, Int>()
            for (p in recentStart until result.size) {
                val id = result[p]
                recentCounts[id] = (recentCounts[id] ?: 0) + 1
            }

            // Suppress a token that would repeat a previously seen trigram.
            val blocked = HashSet<Int>()
            if (result.size >= 2) {
                val a = result[result.lastIndex - 1]
                val b = result.last()
                for (p in 0 until result.size - 2) {
                    if (result[p] == a && result[p + 1] == b) blocked.add(result[p + 2])
                }
            }

            var best = -1
            var bestScore = -Float.MAX_VALUE
            for (i in logits.indices) {
                if (i in blocked) continue
                val raw = logits[i]
                if (!raw.isFinite()) continue
                // Apply a modest presence/frequency penalty only to recent history.
                val count = recentCounts[i] ?: 0
                val adjusted = when {
                    count == 0 -> raw
                    raw > 0f -> raw / (1.12f + 0.04f * (count - 1))
                    else -> raw * (1.12f + 0.04f * (count - 1))
                } - 0.035f * count
                val score = adjusted / temp
                if (score > bestScore) {
                    bestScore = score
                    best = i
                }
            }
            // If all candidates were blocked/non-finite, fall back to the best finite logit.
            if (best < 0) {
                for (i in logits.indices) {
                    if (logits[i].isFinite() && logits[i] > bestScore) {
                        bestScore = logits[i]
                        best = i
                    }
                }
            }
            if (best < 0) break
            result.add(best)

            // Stop if the generated tail has entered a short exact token cycle.
            var cycleDetected = false
            for (period in 1..4) {
                if (result.size >= period * 3) {
                    val end = result.size
                    var same = true
                    for (offset in 0 until period) {
                        if (result[end - 1 - offset] != result[end - 1 - period - offset] ||
                            result[end - 1 - offset] != result[end - 1 - 2 * period - offset]) {
                            same = false
                            break
                        }
                    }
                    if (same) { cycleDetected = true; break }
                }
            }
            if (cycleDetected) break
        }
        return result.toIntArray()
    }

    @Synchronized fun save() {
        require(tokenizerFile.isFile) { "Tokenizer fayli topilmadi." }
        modelFile.parentFile?.mkdirs()
        val temp = File(modelFile.parentFile, modelFile.name + ".tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(temp))).use { out ->
            out.writeUTF(MAGIC); out.writeInt(VERSION); out.writeInt(vocabularySize)
            out.writeInt(contextLength); out.writeInt(D); out.writeInt(HEADS); out.writeInt(BLOCKS); out.writeInt(FF)
            val hash = tokenizerHash(); out.writeInt(hash.size); out.write(hash)
            fun writeArray(a: FloatArray) { out.writeInt(a.size); a.forEach(out::writeFloat) }
            writeArray(embedding); writeArray(outputHead); writeArray(position)
            blocks.forEach { b ->
                listOf(b.wq,b.wk,b.wv,b.wo,b.w1,b.b1,b.w2,b.b2,b.ln1g,b.ln1b,b.ln2g,b.ln2b).forEach(::writeArray)
            }
            writeArray(finalGamma); writeArray(finalBeta)
            writeArray(adamM); writeArray(adamV)
            out.writeLong(trainedTokens); out.writeLong(optimizerSteps); out.writeLong(fullTrainingSteps)
            out.writeInt(fullOptimizers.size)
            fullOptimizers.toSortedMap().forEach { (name, optimizer) ->
                val state = optimizer.snapshot()
                out.writeUTF(name); out.writeLong(state.stepCount)
                writeArray(state.firstMoment); writeArray(state.secondMoment)
            }
            out.flush()
        }
        try {
            try {
                java.nio.file.Files.move(
                    temp.toPath(), modelFile.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                java.nio.file.Files.move(
                    temp.toPath(), modelFile.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING
                )
            }
        } catch (error: Exception) {
            temp.delete()
            throw IllegalStateException("Transformer checkpointini xavfsiz saqlab bo‘lmadi: ${error.message}", error)
        }
        checkpointWarning = null
        loaded = true
    }

    private fun readArrayForOptimizer(input: DataInputStream): FloatArray {
        val size = input.readInt()
        require(size in 1..(vocabularySize * D + contextLength * D + 100_000)) {
            "Adam momentlari hajmi noto‘g‘ri."
        }
        return FloatArray(size) { input.readFloat() }
    }

    @Synchronized fun load() {
        require(tokenizerFile.isFile) { "Tokenizer fayli topilmadi." }
        DataInputStream(BufferedInputStream(FileInputStream(modelFile))).use { input ->
            require(input.readUTF() == MAGIC) { "Transformer checkpoint formati mos emas." }
            val checkpointVersion = input.readInt()
            require(checkpointVersion in 4..VERSION) { "Transformer checkpoint versiyasi mos emas." }
            require(input.readInt() == vocabularySize && input.readInt() == contextLength &&
                input.readInt() == D && input.readInt() == HEADS && input.readInt() == BLOCKS &&
                input.readInt() == FF) { "Transformer konfiguratsiyasi mos emas." }
            val hashSize = input.readInt()
            require(hashSize == 32) { "Tokenizer hash hajmi noto‘g‘ri." }
            val savedHash = ByteArray(hashSize); input.readFully(savedHash)
            require(savedHash.contentEquals(tokenizerHash())) { "Tokenizer o‘zgargan: eski Transformer checkpoint rad etildi." }
            fun readArray(expected: Int): FloatArray {
                val size = input.readInt()
                require(size == expected) { "Checkpoint vaznlar hajmi noto‘g‘ri." }
                return FloatArray(size) { input.readFloat() }
            }
            readArray(embedding.size).copyInto(embedding)
            readArray(outputHead.size).copyInto(outputHead)
            readArray(position.size).copyInto(position)
            blocks.forEach { b ->
                val arrays = listOf(b.wq,b.wk,b.wv,b.wo,b.w1,b.b1,b.w2,b.b2,b.ln1g,b.ln1b,b.ln2g,b.ln2b)
                arrays.forEach { readArray(it.size).copyInto(it) }
            }
            readArray(D).copyInto(finalGamma); readArray(D).copyInto(finalBeta)
            readArray(adamM.size).copyInto(adamM); readArray(adamV.size).copyInto(adamV)
            trainedTokens = input.readLong()
            optimizerSteps = input.readLong()
            fullOptimizers.clear()
            if (checkpointVersion >= 5) {
                fullTrainingSteps = input.readLong()
                val optimizerCount = input.readInt()
                require(optimizerCount in 0..(BLOCKS * 16 + 8)) { "Optimizer holatlari soni noto‘g‘ri." }
                repeat(optimizerCount) {
                    val name = input.readUTF()
                    val stepCount = input.readLong()
                    val first = readArrayForOptimizer(input)
                    val second = readArrayForOptimizer(input)
                    require(first.size == second.size) { "Adam momentlari hajmi mos emas." }
                    val optimizer = ArionAdam(first.size)
                    optimizer.restore(ArionAdam.State(stepCount, first, second))
                    require(fullOptimizers.put(name, optimizer) == null) { "Checkpointda takroriy optimizer nomi bor." }
                }
            } else {
                // Version 4 stored only the output-head optimizer; preserve its weights
                // and counters while initializing the new end-to-end Adam states lazily.
                fullTrainingSteps = 0L
            }
            require(trainedTokens >= 0 && optimizerSteps >= 0 && fullTrainingSteps >= 0) {
                "O‘qitish hisoblagichlari noto‘g‘ri."
            }
            require(input.read() == -1) { "Checkpoint oxirida ortiqcha ma’lumot bor." }
            checkpointWarning = null
            loaded = true
        }
    }
}
