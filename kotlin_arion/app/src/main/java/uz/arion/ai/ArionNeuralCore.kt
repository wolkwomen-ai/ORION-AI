package uz.arion.ai

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Random
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * ARION Neural Core v0.1
 *
 * A deliberately small byte-level Elman RNN written in Kotlin.
 * It has no model/API dependency. Training data and weights stay in app-private storage.
 * This is an experimental character model, not a general-purpose assistant yet.
 */
class ArionNeuralCore(private val modelFile: File) {
    companion object {
        private const val MAGIC = "ARN1"
        private const val VOCAB = 256
        private const val HIDDEN = 24
        private const val SEQUENCE = 32
        private const val MAX_TRAIN_BYTES = 64 * 1024
    }

    private val random = Random(20261203L)
    private var wx = FloatArray(VOCAB * HIDDEN)
    private var wh = FloatArray(HIDDEN * HIDDEN)
    private var wy = FloatArray(HIDDEN * VOCAB)
    private var bh = FloatArray(HIDDEN)
    private var by = FloatArray(VOCAB)
    @Volatile private var ready = false

    init {
        initialize()
        if (modelFile.isFile) runCatching { load() }
    }

    @Synchronized
    private fun initialize() {
        val sx = sqrt(1.0 / HIDDEN).toFloat()
        val sh = sqrt(1.0 / HIDDEN).toFloat()
        val sy = sqrt(1.0 / HIDDEN).toFloat()
        for (i in wx.indices) wx[i] = ((random.nextFloat() * 2f) - 1f) * sx
        for (i in wh.indices) wh[i] = ((random.nextFloat() * 2f) - 1f) * sh
        for (i in wy.indices) wy[i] = ((random.nextFloat() * 2f) - 1f) * sy
        bh.fill(0f); by.fill(0f)
        ready = false
    }

    @Synchronized
    fun isReady(): Boolean = ready

    @Synchronized
    fun train(text: String, epochs: Int = 2): String {
        val bytes = text.toByteArray(StandardCharsets.UTF_8).take(MAX_TRAIN_BYTES).toByteArray()
        require(bytes.size >= 300) { "O‘qitish matni kamida 300 bayt bo‘lishi kerak. Ko‘proq o‘zbekcha matn kiriting." }
        if (!ready) initialize()
        val passes = epochs.coerceIn(1, 3)
        val gwx = FloatArray(wx.size)
        val gwh = FloatArray(wh.size)
        val gwy = FloatArray(wy.size)
        val gbh = FloatArray(bh.size)
        val gby = FloatArray(by.size)
        var totalLoss = 0.0
        var predictions = 0

        repeat(passes) {
            var start = 0
            while (start < bytes.size - 1) {
                val count = minOf(SEQUENCE, bytes.size - start - 1)
                val hs = Array(count + 1) { FloatArray(HIDDEN) }
                val probs = Array(count) { FloatArray(VOCAB) }
                val xs = IntArray(count)
                for (t in 0 until count) {
                    val x = bytes[start + t].toInt() and 255
                    val target = bytes[start + t + 1].toInt() and 255
                    xs[t] = x
                    val h = hs[t + 1]
                    for (j in 0 until HIDDEN) {
                        var z = bh[j] + wx[x * HIDDEN + j]
                        val row = j * HIDDEN
                        for (k in 0 until HIDDEN) z += wh[row + k] * hs[t][k]
                        h[j] = kotlin.math.tanh(z)
                    }
                    val p = probs[t]
                    var maxLogit = -Float.MAX_VALUE
                    for (v in 0 until VOCAB) {
                        var z = by[v]
                        val row = v
                        for (j in 0 until HIDDEN) z += wy[j * VOCAB + row] * h[j]
                        p[v] = z
                        if (z > maxLogit) maxLogit = z
                    }
                    var sum = 0.0
                    for (v in 0 until VOCAB) { p[v] = exp((p[v] - maxLogit).toDouble()).toFloat(); sum += p[v] }
                    val denom = max(sum, 1e-12)
                    for (v in 0 until VOCAB) p[v] = (p[v] / denom).toFloat()
                    totalLoss -= kotlin.math.ln(max(p[target].toDouble(), 1e-12))
                    predictions++
                }

                gwx.fill(0f); gwh.fill(0f); gwy.fill(0f); gbh.fill(0f); gby.fill(0f)
                var dhNext = FloatArray(HIDDEN)
                for (t in count - 1 downTo 0) {
                    val target = bytes[start + t + 1].toInt() and 255
                    val p = probs[t]
                    val dy = FloatArray(VOCAB)
                    for (v in 0 until VOCAB) {
                        dy[v] = p[v] - if (v == target) 1f else 0f
                        gby[v] += dy[v]
                    }
                    val h = hs[t + 1]
                    for (j in 0 until HIDDEN) for (v in 0 until VOCAB) {
                        gwy[j * VOCAB + v] += h[j] * dy[v]
                    }
                    val dh = FloatArray(HIDDEN)
                    for (j in 0 until HIDDEN) {
                        var value = dhNext[j]
                        for (v in 0 until VOCAB) value += wy[j * VOCAB + v] * dy[v]
                        dh[j] = value * (1f - h[j] * h[j])
                        gbh[j] += dh[j]
                        gwx[xs[t] * HIDDEN + j] += dh[j]
                    }
                    val previous = hs[t]
                    val dhPrevious = FloatArray(HIDDEN)
                    for (j in 0 until HIDDEN) for (k in 0 until HIDDEN) {
                        gwh[j * HIDDEN + k] += dh[j] * previous[k]
                        dhPrevious[k] += wh[j * HIDDEN + k] * dh[j]
                    }
                    dhNext = dhPrevious
                }
                val scale = 0.08f / count.toFloat()
                fun update(weights: FloatArray, grad: FloatArray) {
                    for (i in weights.indices) {
                        val g = grad[i].coerceIn(-5f, 5f)
                        weights[i] -= scale * g
                    }
                }
                update(wx, gwx); update(wh, gwh); update(wy, gwy); update(bh, gbh); update(by, gby)
                start += count
            }
        }
        save()
        ready = true
        val avg = if (predictions == 0) 0.0 else totalLoss / predictions
        return "ARION kichik neyron modeli o‘qitildi. Matn: ${bytes.size} bayt, davr: $passes, o‘rtacha xato: ${"%.3f".format(java.util.Locale.US, avg)}. Model telefonda saqlandi."
    }

    @Synchronized
    fun generate(prompt: String, maxBytes: Int = 320): String {
        check(ready) { "ARION modeli hali o‘qitilmagan. Avval o‘qitish uchun o‘zbekcha matn kiriting." }
        val input = prompt.toByteArray(StandardCharsets.UTF_8)
        val h = FloatArray(HIDDEN)
        val seed = input.takeLast(160)
        for (b in seed) step(b.toInt() and 255, h)
        val out = java.io.ByteArrayOutputStream()
        var current = if (seed.isEmpty()) 32 else (seed.last().toInt() and 255)
        val rng = Random(System.nanoTime())
        repeat(maxBytes.coerceIn(16, 1024)) {
            val logits = FloatArray(VOCAB)
            var maxLogit = -Float.MAX_VALUE
            for (v in 0 until VOCAB) {
                var z = by[v]
                for (j in 0 until HIDDEN) z += wy[j * VOCAB + v] * h[j]
                logits[v] = z / 0.85f
                if (logits[v] > maxLogit) maxLogit = logits[v]
            }
            var sum = 0.0
            for (v in 0 until VOCAB) { logits[v] = exp((logits[v] - maxLogit).toDouble()).toFloat(); sum += logits[v] }
            var pick = rng.nextDouble() * sum
            var next = 32
            for (v in 0 until VOCAB) { pick -= logits[v]; if (pick <= 0) { next = v; break } }
            out.write(next)
            current = next
            step(current, h)
            if (out.size() >= 80 && (next == 10 || next == 46 || next == 63)) {
                if (rng.nextFloat() < 0.18f) return String(out.toByteArray(), StandardCharsets.UTF_8).trim()
            }
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8).trim()
    }

    private fun step(token: Int, h: FloatArray) {
        val next = FloatArray(HIDDEN)
        for (j in 0 until HIDDEN) {
            var z = bh[j] + wx[token * HIDDEN + j]
            for (k in 0 until HIDDEN) z += wh[j * HIDDEN + k] * h[k]
            next[j] = kotlin.math.tanh(z)
        }
        for (j in 0 until HIDDEN) h[j] = next[j]
    }

    @Synchronized
    private fun save() {
        modelFile.parentFile?.mkdirs()
        val temp = File(modelFile.parentFile, modelFile.name + ".part")
        DataOutputStream(BufferedOutputStream(FileOutputStream(temp))).use { out ->
            out.writeUTF(MAGIC); out.writeInt(VOCAB); out.writeInt(HIDDEN)
            listOf(wx, wh, wy, bh, by).forEach { a -> out.writeInt(a.size); a.forEach(out::writeFloat) }
        }
        val backup = File(modelFile.parentFile, modelFile.name + ".bak")
        if (backup.exists() && !backup.delete()) error("ARION model zaxirasini tozalab bo‘lmadi")
        val hadOld = modelFile.exists()
        if (hadOld && !modelFile.renameTo(backup)) error("Eski ARION modelini zaxiralab bo‘lmadi")
        if (!temp.renameTo(modelFile)) {
            if (hadOld) backup.renameTo(modelFile)
            error("ARION modeli diskka saqlanmadi")
        }
        if (backup.exists()) backup.delete()
    }

    @Synchronized
    private fun load() {
        DataInputStream(BufferedInputStream(FileInputStream(modelFile))).use { input ->
            require(input.readUTF() == MAGIC && input.readInt() == VOCAB && input.readInt() == HIDDEN) {
                "ARION model fayli mos emas"
            }
            val arrays = listOf(wx, wh, wy, bh, by)
            arrays.forEach { a ->
                require(input.readInt() == a.size) { "ARION model o‘lchami noto‘g‘ri" }
                for (i in a.indices) a[i] = input.readFloat()
            }
        }
        ready = true
    }
}
