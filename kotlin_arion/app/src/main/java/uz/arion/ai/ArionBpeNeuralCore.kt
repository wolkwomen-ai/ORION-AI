package uz.arion.ai

import java.io.*
import java.security.MessageDigest
import java.util.Locale
import java.util.Random
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/** Small BPE-token Elman RNN. Checkpoint is bound to its exact tokenizer file. */
class ArionBpeNeuralCore(private val modelFile: File, private val tokenizerFile: File) {
    companion object {
        private const val MAGIC = "ARNBPE1"
        private const val H = 24
        private const val SEQ = 16
        private const val MAX_TOKENS = 1200
    }
    private var tokenizer: ArionBpeTokenizer? = null
    private var vocab = 0
    private var wx = FloatArray(0)
    private var wh = FloatArray(H * H)
    private var wy = FloatArray(0)
    private var bh = FloatArray(H)
    private var by = FloatArray(0)
    @Volatile private var ready = false

    init {
        if (tokenizerFile.isFile) runCatching {
            tokenizer = ArionBpeTokenizer.load(tokenizerFile)
            vocab = tokenizer!!.vocabularySize
            initialize()
            if (modelFile.isFile) runCatching { load() }
        }
    }

    @Synchronized fun isReady() = ready

    private fun hashTokenizer(): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(tokenizerFile.readBytes())
        return bytes.joinToString("") { "%02x".format(Locale.US, it) }
    }

    private fun initialize() {
        require(vocab in 256..1024) { "BPE lug‘ati hajmi noto‘g‘ri: $vocab" }
        wx = FloatArray(vocab * H)
        wy = FloatArray(H * vocab)
        by = FloatArray(vocab)
        val r = Random(20261203L + vocab)
        val scale = sqrt(1.0 / H).toFloat()
        for (i in wx.indices) wx[i] = (r.nextFloat() * 2f - 1f) * scale
        for (i in wh.indices) wh[i] = (r.nextFloat() * 2f - 1f) * scale
        for (i in wy.indices) wy[i] = (r.nextFloat() * 2f - 1f) * scale
        bh.fill(0f); by.fill(0f); ready = false
    }

    @Synchronized fun train(text: String, epochs: Int = 1): String {
        val tok = tokenizer ?: ArionBpeTokenizer.load(tokenizerFile).also {
            tokenizer = it; vocab = it.vocabularySize; initialize()
        }
        val ids = tok.encode(text).take(MAX_TOKENS).toIntArray()
        require(ids.size >= 100) { "O‘qitish uchun kamida 100 BPE token kerak." }
        if (wx.isEmpty()) initialize()
        if (!ready && modelFile.isFile) {\n            val loaded = runCatching { load() }.isSuccess\n            if (!loaded) initialize()\n        }

        val gx = FloatArray(wx.size); val gh = FloatArray(wh.size)
        val gy = FloatArray(wy.size); val gbh = FloatArray(bh.size); val gby = FloatArray(by.size)
        var totalLoss = 0.0; var seen = 0
        repeat(epochs.coerceIn(1, 2)) {
            var start = 0
            while (start < ids.size - 1) {
                val n = minOf(SEQ, ids.size - start - 1)
                val states = Array(n + 1) { FloatArray(H) }
                val probs = Array(n) { FloatArray(vocab) }
                val inputs = IntArray(n)
                for (t in 0 until n) {
                    val x = ids[start + t]; val target = ids[start + t + 1]; inputs[t] = x
                    val h = states[t + 1]
                    for (j in 0 until H) {
                        var z = bh[j] + wx[x * H + j]
                        for (k in 0 until H) z += wh[j * H + k] * states[t][k]
                        h[j] = kotlin.math.tanh(z)
                    }
                    val p = probs[t]; var mx = -Float.MAX_VALUE
                    for (v in 0 until vocab) {
                        var z = by[v]
                        for (j in 0 until H) z += wy[j * vocab + v] * h[j]
                        p[v] = z; if (z > mx) mx = z
                    }
                    var sum = 0.0
                    for (v in 0 until vocab) { p[v] = exp((p[v] - mx).toDouble()).toFloat(); sum += p[v] }
                    for (v in 0 until vocab) p[v] = (p[v] / max(sum, 1e-12)).toFloat()
                    totalLoss -= kotlin.math.ln(max(p[target].toDouble(), 1e-12)); seen++
                }
                gx.fill(0f); gh.fill(0f); gy.fill(0f); gbh.fill(0f); gby.fill(0f)
                var dhNext = FloatArray(H)
                for (t in n - 1 downTo 0) {
                    val target = ids[start + t + 1]; val p = probs[t]; val dy = FloatArray(vocab)
                    for (v in 0 until vocab) { dy[v] = p[v] - if (v == target) 1f else 0f; gby[v] += dy[v] }
                    val h = states[t + 1]
                    for (j in 0 until H) for (v in 0 until vocab) gy[j * vocab + v] += h[j] * dy[v]
                    val dh = FloatArray(H)
                    for (j in 0 until H) {
                        var z = dhNext[j]
                        for (v in 0 until vocab) z += wy[j * vocab + v] * dy[v]
                        dh[j] = z * (1f - h[j] * h[j]); gbh[j] += dh[j]
                        gx[inputs[t] * H + j] += dh[j]
                    }
                    val prev = states[t]; val back = FloatArray(H)
                    for (j in 0 until H) for (k in 0 until H) {
                        gh[j * H + k] += dh[j] * prev[k]
                        back[k] += wh[j * H + k] * dh[j]
                    }
                    dhNext = back
                }
                val rate = 0.04f / n
                fun apply(w: FloatArray, g: FloatArray) {
                    for (i in w.indices) w[i] -= rate * g[i].coerceIn(-5f, 5f)
                }
                apply(wx, gx); apply(wh, gh); apply(wy, gy); apply(bh, gbh); apply(by, gby)
                start += n
            }
        }
        save(); ready = true
        val avg = if (seen == 0) 0.0 else totalLoss / seen
        return "BPE neyron modeli o‘qitildi: $vocab lug‘at, ${ids.size} token, xato ${"%.3f".format(Locale.US, avg)}. Telefonga saqlandi."
    }

    @Synchronized fun generate(prompt: String, maxTokens: Int = 120): String {
        check(ready) { "BPE modeli hali o‘qitilmagan." }
        val tok = tokenizer ?: ArionBpeTokenizer.load(tokenizerFile).also { tokenizer = it }
        val seed = tok.encode(prompt).takeLast(96)
        val h = FloatArray(H)
        seed.forEach { step(it, h) }
        val out = ArrayList<Int>(); val rng = Random(System.nanoTime())
        repeat(maxTokens.coerceIn(8, 160)) {
            val logits = FloatArray(vocab); var mx = -Float.MAX_VALUE
            for (v in 0 until vocab) {
                var z = by[v]
                for (j in 0 until H) z += wy[j * vocab + v] * h[j]
                val scaled = z / 0.9f\n                logits[v] = scaled\n                if (scaled > mx) mx = scaled
            }
            var sum = 0.0
            for (v in 0 until vocab) { logits[v] = exp((logits[v] - mx).toDouble()).toFloat(); sum += logits[v] }
            var pick = rng.nextDouble() * sum; var next = 0
            for (v in 0 until vocab) { pick -= logits[v]; if (pick <= 0) { next = v; break } }
            out.add(next); step(next, h)
        }
        return tok.decode(out.toIntArray()).trim()
    }

    private fun step(id: Int, h: FloatArray) {
        if (id !in 0 until vocab) return
        val next = FloatArray(H)
        for (j in 0 until H) {
            var z = bh[j] + wx[id * H + j]
            for (k in 0 until H) z += wh[j * H + k] * h[k]
            next[j] = kotlin.math.tanh(z)
        }
        for (j in 0 until H) h[j] = next[j]
    }

    private fun save() {
        modelFile.parentFile?.mkdirs()
        val tmp = File(modelFile.parentFile, modelFile.name + ".tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(tmp))).use { o ->
            o.writeUTF(MAGIC); o.writeInt(vocab); o.writeUTF(hashTokenizer())
            listOf(wx, wh, wy, bh, by).forEach { a -> o.writeInt(a.size); a.forEach(o::writeFloat) }
        }
        val bak = File(modelFile.parentFile, modelFile.name + ".bak")
        if (bak.exists() && !bak.delete()) error("Zaxira faylini tozalab bo‘lmadi.")
        val had = modelFile.exists()
        if (had && !modelFile.renameTo(bak)) error("Eski modelni zaxiralab bo‘lmadi.")
        if (!tmp.renameTo(modelFile)) { if (had) bak.renameTo(modelFile); error("Modelni saqlab bo‘lmadi.") }
        if (bak.exists()) bak.delete()
    }

    private fun load() {
        DataInputStream(BufferedInputStream(FileInputStream(modelFile))).use { i ->
            require(i.readUTF() == MAGIC && i.readInt() == vocab) { "BPE model formati mos emas." }
            require(i.readUTF() == hashTokenizer()) { "Tokenizer almashgan; modelni qayta o‘qitish kerak." }
            listOf(wx, wh, wy, bh, by).forEach { a ->
                require(i.readInt() == a.size) { "Model o‘lchami noto‘g‘ri." }
                for (n in a.indices) a[n] = i.readFloat()
            }
        }
        ready = true
    }
}
