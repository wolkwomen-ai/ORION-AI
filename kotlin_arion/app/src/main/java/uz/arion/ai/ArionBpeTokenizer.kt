package uz.arion.ai

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

/**
 * ARION byte-level BPE tokenizer.
 *
 * IDs 0..255 are raw UTF-8 bytes. Learned merges receive IDs 256+.
 * Training is deterministic: ties are resolved by unsigned pair order.
 * This is a tokenizer component only; it does not make the language model intelligent.
 */
class ArionBpeTokenizer private constructor(
    private val merges: List<Pair<Int, Int>>
) {
    companion object {
        private const val MAGIC = "ARIONBPE"
        private const val VERSION = 1
        private const val BASE_VOCAB = 256
        private const val MAX_MERGES = 3840

        fun train(corpus: String, targetVocabulary: Int = 4096): ArionBpeTokenizer {
            val bytes = corpus.toByteArray(StandardCharsets.UTF_8).map { it.toInt() and 0xff }
            require(bytes.size >= 512) { "Tokenizer uchun kamida 512 bayt matn kerak." }
            val target = targetVocabulary.coerceIn(BASE_VOCAB, BASE_VOCAB + MAX_MERGES)
            var sequence = bytes
            val learned = ArrayList<Pair<Int, Int>>(target - BASE_VOCAB)

            while (BASE_VOCAB + learned.size < target && sequence.size > 1) {
                val counts = HashMap<Long, Int>()
                for (i in 0 until sequence.size - 1) {
                    val key = pairKey(sequence[i], sequence[i + 1])
                    counts[key] = (counts[key] ?: 0) + 1
                }
                val best = counts.entries
                    .asSequence()
                    .filter { it.value >= 2 }
                    .sortedWith(compareByDescending<Map.Entry<Long, Int>> { it.value }.thenBy { it.key })
                    .firstOrNull() ?: break
                val left = (best.key ushr 32).toInt()
                val right = best.key.toInt()
                val newId = BASE_VOCAB + learned.size
                learned.add(left to right)

                val next = ArrayList<Int>(sequence.size)
                var i = 0
                while (i < sequence.size) {
                    if (i + 1 < sequence.size && sequence[i] == left && sequence[i + 1] == right) {
                        next.add(newId)
                        i += 2
                    } else {
                        next.add(sequence[i])
                        i++
                    }
                }
                sequence = next
            }
            return ArionBpeTokenizer(learned)
        }

        private fun pairKey(left: Int, right: Int): Long =
            (left.toLong() shl 32) or (right.toLong() and 0xffffffffL)

        fun load(file: File): ArionBpeTokenizer {
            DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                require(input.readUTF() == MAGIC) { "Tokenizer fayli noto‘g‘ri." }
                require(input.readInt() == VERSION) { "Tokenizer versiyasi mos emas." }
                val count = input.readInt()
                require(count in 0..MAX_MERGES) { "Tokenizer lug‘ati hajmi noto‘g‘ri." }
                val merges = ArrayList<Pair<Int, Int>>(count)
                repeat(count) {
                    val left = input.readInt()
                    val right = input.readInt()
                    require(left in 0 until BASE_VOCAB + it && right in 0 until BASE_VOCAB + it) {
                        "Tokenizer merge ketma-ketligi buzilgan."
                    }
                    merges.add(left to right)
                }
                return ArionBpeTokenizer(merges)
            }
        }
    }

    val vocabularySize: Int get() = BASE_VOCAB + merges.size

    fun encode(text: String): IntArray {
        val tokens = text.toByteArray(StandardCharsets.UTF_8).map { it.toInt() and 0xff }.toMutableList()
        for ((index, merge) in merges.withIndex()) {
            val newId = BASE_VOCAB + index
            var i = 0
            while (i + 1 < tokens.size) {
                if (tokens[i] == merge.first && tokens[i + 1] == merge.second) {
                    tokens[i] = newId
                    tokens.removeAt(i + 1)
                } else {
                    i++
                }
            }
        }
        return tokens.toIntArray()
    }

    fun decode(tokenIds: IntArray): String {
        val expanded = ArrayList<Int>()
        val stack = ArrayDeque<Int>()
        for (token in tokenIds) {
            stack.addLast(token)
            while (stack.isNotEmpty()) {
                val id = stack.removeLast()
                if (id < BASE_VOCAB) {
                    require(id >= 0) { "Token ID manfiy bo‘lishi mumkin emas." }
                    expanded.add(id)
                } else {
                    val mergeIndex = id - BASE_VOCAB
                    require(mergeIndex in merges.indices) { "Noma’lum token ID: $id" }
                    val pair = merges[mergeIndex]
                    // LIFO: push right first so the left byte sequence is emitted first.
                    stack.addLast(pair.second)
                    stack.addLast(pair.first)
                }
            }
        }
        val bytes = ByteArray(expanded.size) { expanded[it].toByte() }
        return String(bytes, StandardCharsets.UTF_8)
    }

    fun save(file: File) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(temp))).use { output ->
            output.writeUTF(MAGIC)
            output.writeInt(VERSION)
            output.writeInt(merges.size)
            merges.forEach { (left, right) ->
                output.writeInt(left)
                output.writeInt(right)
            }
            output.flush()
        }
        val backup = File(file.parentFile, file.name + ".bak")
        if (backup.exists() && !backup.delete()) error("Tokenizer zaxira faylini tozalab bo‘lmadi.")
        val hadOld = file.exists()
        if (hadOld && !file.renameTo(backup)) error("Eski tokenizer faylini zaxiralab bo‘lmadi.")
        if (!temp.renameTo(file)) {
            if (hadOld) backup.renameTo(file)
            error("Tokenizer faylini saqlab bo‘lmadi.")
        }
        if (backup.exists()) backup.delete()
    }

}
