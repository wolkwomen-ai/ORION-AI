package uz.arion.ai

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.Random
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Compact decoder-only Transformer inference engine for ARION.
 *
 * This first implementation deliberately provides architecture-correct inference and
 * checkpoint integrity only. It is NOT trainable yet: weights are deterministic random
 * initialization until the separate back-propagation trainer is implemented.
 */
class ArionTinyTransformer(
    private val modelFile: File,
    private val tokenizerFile: File,
    val vocabularySize: Int,
    private val contextLength: Int = 64
) {
    companion object {
        private const val MAGIC = "ARIONTR1"
        private const val VERSION = 1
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
    private val position = FloatArray(contextLength * D)
    private val blocks = ArrayList<Block>(BLOCKS)
    private val finalGamma = FloatArray(D) { 1f }
    private val finalBeta = FloatArray(D)
    @Volatile private var loaded = false

    init {
        require(vocabularySize in 256..MAX_VOCAB) { "Transformer lug‘ati hajmi noto‘g‘ri." }
        require(contextLength in 8..256) { "Kontekst uzunligi noto‘g‘ri." }
        initialize()
        if (modelFile.isFile) runCatching { load() }
    }

    @Synchronized fun isReady(): Boolean = loaded
    fun modelDescription(): String =
        "Decoder-only Transformer: $BLOCKS blok, $HEADS bosh, d=$D, FFN=$FF, context=$contextLength. " +
            if (loaded) "Checkpoint yuklangan." else "Faqat boshlang‘ich vaznlar; hali o‘qitilmagan."

    private fun tokenizerHash(): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(tokenizerFile.readBytes())

    private fun initialize() {
        val random = Random(20261203L + vocabularySize * 31L + contextLength)
        fun weights(size: Int, fanIn: Int): FloatArray {
            val scale = sqrt(2.0 / fanIn).toFloat()
            return FloatArray(size) { (random.nextFloat() * 2f - 1f) * scale }
        }
        for (i in embedding.indices) embedding[i] = (random.nextFloat() * 2f - 1f) * 0.02f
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

    /** Returns next-token logits. Future positions are excluded by the causal attention loop. */
    @Synchronized fun nextTokenLogits(tokenIds: IntArray): FloatArray {
        require(tokenIds.isNotEmpty()) { "Kirish tokenlari bo‘sh." }
        require(tokenIds.all { it in 0 until vocabularySize }) { "Token ID lug‘atdan tashqarida." }
        val ids = tokenIds.takeLast(contextLength)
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

        val last = layerNorm(states.last(), finalGamma, finalBeta)
        return FloatArray(vocabularySize) { token ->
            var score = 0f
            val base = token * D
            for (d in 0 until D) score += embedding[base + d] * last[d]
            score
        }
    }

    @Synchronized fun generate(tokenIds: IntArray, maxNewTokens: Int = 32, temperature: Float = 0.8f): IntArray {
        val result = tokenIds.toMutableList()
        repeat(maxNewTokens.coerceIn(1, 128)) {
            val logits = nextTokenLogits(result.toIntArray())
            val temp = temperature.coerceIn(0.1f, 2f)
            var best = 0
            var bestScore = -Float.MAX_VALUE
            for (i in logits.indices) {
                val score = logits[i] / temp
                if (score > bestScore) { bestScore = score; best = i }
            }
            result.add(best)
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
            writeArray(embedding); writeArray(position)
            blocks.forEach { b ->
                listOf(b.wq,b.wk,b.wv,b.wo,b.w1,b.b1,b.w2,b.b2,b.ln1g,b.ln1b,b.ln2g,b.ln2b).forEach(::writeArray)
            }
            writeArray(finalGamma); writeArray(finalBeta); out.flush()
        }
        if (!temp.renameTo(modelFile)) {
            temp.delete()
            error("Transformer checkpointini saqlab bo‘lmadi.")
        }
        loaded = true
    }

    @Synchronized fun load() {
        require(tokenizerFile.isFile) { "Tokenizer fayli topilmadi." }
        DataInputStream(BufferedInputStream(FileInputStream(modelFile))).use { input ->
            require(input.readUTF() == MAGIC && input.readInt() == VERSION) { "Transformer checkpoint versiyasi mos emas." }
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
            readArray(position.size).copyInto(position)
            blocks.forEach { b ->
                val arrays = listOf(b.wq,b.wk,b.wv,b.wo,b.w1,b.b1,b.w2,b.b2,b.ln1g,b.ln1b,b.ln2g,b.ln2b)
                arrays.forEach { readArray(it.size).copyInto(it) }
            }
            readArray(D).copyInto(finalGamma); readArray(D).copyInto(finalBeta)
            require(input.read() == -1) { "Checkpoint oxirida ortiqcha ma’lumot bor." }
            loaded = true
        }
    }
}
