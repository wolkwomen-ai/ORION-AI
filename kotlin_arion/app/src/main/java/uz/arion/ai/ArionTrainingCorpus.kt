package uz.arion.ai

import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Persistent, app-private training corpus for ARION.
 *
 * Text is appended atomically enough for a single-process Android app, de-duplicated by
 * SHA-256, and bounded to avoid unbounded storage growth. It stores source text only;
 * it does not claim that the model has learned until a training run consumes it.
 */
class ArionTrainingCorpus(
    private val directory: File,
    private val maxBytes: Long = 2L * 1024L * 1024L
) {
    private val corpusFile = File(directory, "corpus.txt")
    private val indexFile = File(directory, "corpus.sha256")

    data class Status(val documents: Int, val bytes: Long, val maxBytes: Long)

    @Synchronized
    fun add(text: String): Status {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
            .trim()
        require(normalized.length >= 80) { "O‘quv matni juda qisqa: kamida 80 ta belgi kiriting." }
        val payload = (normalized + "\n\n").toByteArray(StandardCharsets.UTF_8)
        require(payload.size.toLong() <= maxBytes) { "Bitta matn ARION o‘quv xotirasi limitidan katta." }

        directory.mkdirs()
        val digest = sha256(payload)
        val known = if (indexFile.isFile) indexFile.readLines().toHashSet() else hashSetOf()
        require(digest !in known) { "Bu matn avval ARION o‘quv xotirasiga qo‘shilgan." }

        val current = if (corpusFile.isFile) corpusFile.length() else 0L
        require(current + payload.size <= maxBytes) {
            "ARION o‘quv xotirasi to‘ldi. Hozirgi hajm: $current bayt / $maxBytes bayt."
        }

        RandomAccessFile(corpusFile, "rw").use { file ->
            file.seek(file.length())
            file.write(payload)
            file.fd.sync()
        }
        indexFile.appendText(digest + "\n", StandardCharsets.UTF_8)
        return status()
    }

    /**
     * BM25 ranks saved passages using term frequency, inverse document frequency,
     * and passage length. This is lexical retrieval, not semantic understanding.
     */
    @Synchronized
    fun searchRelevant(query: String, limit: Int = 3, maxChars: Int = 1600): String {
        val stopWords = setOf(
            "bilan", "uchun", "qanday", "nima", "qayer", "qachon", "nega",
            "men", "sen", "siz", "biz", "ular", "bu", "shu", "o‘sha",
            "ham", "esa", "yoki", "emas", "bor", "yo‘q", "kerak", "mumkin",
            "the", "and", "for", "with", "that", "this", "from"
        )
        val wordPattern = Regex("""[\p{L}\p{N}]{3,}""")
        val queryTerms = wordPattern.findAll(query.lowercase(java.util.Locale.ROOT))
            .map { it.value }.filter { it !in stopWords }.toSet()
        if (queryTerms.isEmpty() || !corpusFile.isFile) return ""

        val chunks = ArrayList<String>()
        readAll().split(Regex("""\n\s*\n""")).forEach { paragraph ->
            var start = 0
            while (start < paragraph.length) {
                val targetEnd = (start + 850).coerceAtMost(paragraph.length)
                var end = targetEnd
                if (targetEnd < paragraph.length) {
                    val boundary = paragraph.lastIndexOf(' ', targetEnd)
                    if (boundary > start + 350) end = boundary
                }
                val part = paragraph.substring(start, end).trim()
                if (part.isNotBlank()) chunks.add(part)
                start = if (end <= start) targetEnd else end
            }
        }
        if (chunks.isEmpty()) return ""

        val tokenized = chunks.map { chunk ->
            wordPattern.findAll(chunk.lowercase(java.util.Locale.ROOT))
                .map { it.value }.toList()
        }
        val documentFrequency = HashMap<String, Int>()
        tokenized.forEach { words ->
            words.toSet().forEach { word ->
                if (word in queryTerms) documentFrequency[word] = (documentFrequency[word] ?: 0) + 1
            }
        }
        val averageLength = tokenized.map { it.size }.average().coerceAtLeast(1.0)
        val totalDocs = chunks.size.toDouble()
        val k1 = 1.2
        val b = 0.75

        val ranked = chunks.indices.mapNotNull { index ->
            val words = tokenized[index]
            val length = words.size.toDouble()
            if (words.isEmpty()) return@mapNotNull null
            val frequencies = words.groupingBy { it }.eachCount()
            var score = 0.0
            for (term in queryTerms) {
                val tf = (frequencies[term] ?: 0).toDouble()
                if (tf == 0.0) continue
                val df = (documentFrequency[term] ?: 0).toDouble()
                val idf = kotlin.math.ln(1.0 + (totalDocs - df + 0.5) / (df + 0.5))
                score += idf * (tf * (k1 + 1.0)) /
                    (tf + k1 * (1.0 - b + b * length / averageLength))
            }
            if (score <= 0.0) null else Triple(score, index, chunks[index])
        }.sortedWith(compareByDescending<Triple<Double, Int, String>> { it.first }.thenBy { it.second })

        if (ranked.isEmpty()) return ""
        return buildString {
            for ((_, _, chunk) in ranked.take(limit.coerceIn(1, 5))) {
                val remaining = maxChars - length
                if (remaining <= 0) break
                append("• ").append(chunk.take(remaining)).append("\n")
            }
        }.trim()
    }

    /**
     * Extracts the most relevant original sentences from the saved corpus.
     * This is evidence retrieval, not generated or verified knowledge.
     */
    @Synchronized
    fun extractAnswer(query: String, limit: Int = 4, maxChars: Int = 1200): String {
        val stopWords = setOf(
            "bilan", "uchun", "qanday", "nima", "qayer", "qachon", "nega",
            "men", "sen", "siz", "biz", "ular", "bu", "shu", "o‘sha",
            "ham", "esa", "yoki", "emas", "bor", "yo‘q", "kerak", "mumkin",
            "the", "and", "for", "with", "that", "this", "from"
        )
        val pattern = Regex("""[\p{L}\p{N}]{3,}""")
        val terms = pattern.findAll(query.lowercase(java.util.Locale.ROOT))
            .map { it.value }.filter { it !in stopWords }.toSet()
        if (terms.isEmpty() || !corpusFile.isFile) return ""

        val sentences = readAll()
            .split(Regex("""(?<=[.!?])\s+|\n+"""))
            .map { it.trim() }
            .filter { it.length >= 25 }
            .distinct()
        if (sentences.isEmpty()) return ""

        val tokenized = sentences.map { sentence ->
            pattern.findAll(sentence.lowercase(java.util.Locale.ROOT)).map { it.value }.toList()
        }
        val df = HashMap<String, Int>()
        tokenized.forEach { words ->
            words.toSet().filter { it in terms }.forEach { term ->
                df[term] = (df[term] ?: 0) + 1
            }
        }
        val total = sentences.size.toDouble()
        val ranked = sentences.indices.mapNotNull { index ->
            val words = tokenized[index]
            if (words.isEmpty()) return@mapNotNull null
            val counts = words.groupingBy { it }.eachCount()
            val matched = terms.filter { (counts[it] ?: 0) > 0 }
            if (matched.isEmpty()) return@mapNotNull null
            var score = 0.0
            matched.forEach { term ->
                val idf = kotlin.math.ln(1.0 + (total - (df[term] ?: 0) + 0.5) /
                    ((df[term] ?: 0) + 0.5))
                score += idf * (1.0 + kotlin.math.ln((counts[term] ?: 1).toDouble()))
            }
            val coverage = matched.size.toDouble() / terms.size.coerceAtLeast(1)
            score *= 0.5 + coverage
            Triple(score, index, sentences[index])
        }.sortedWith(compareByDescending<Triple<Double, Int, String>> { it.first }.thenBy { it.second })

        if (ranked.isEmpty()) return ""
        return buildString {
            for ((_, _, sentence) in ranked.take(limit.coerceIn(1, 6))) {
                val remaining = maxChars - length
                if (remaining <= 0) break
                append("• ").append(sentence.take(remaining)).append("\n")
            }
        }.trim()
    }

    @Synchronized
    fun readAll(): String {
        if (!corpusFile.isFile) return ""
        return corpusFile.readText(StandardCharsets.UTF_8)
    }

    /**
     * Reads the newest UTF-8 text without starting in the middle of a multi-byte character.
     * The returned text is bounded by maxBytes (plus at most three bytes skipped at the edge).
     */
    @Synchronized
    fun readTailUtf8(maxBytes: Int): String {
        require(maxBytes > 0) { "O‘qish hajmi musbat bo‘lishi kerak." }
        if (!corpusFile.isFile) return ""
        val bytes = corpusFile.readBytes()
        var start = (bytes.size - maxBytes).coerceAtLeast(0)
        while (start < bytes.size && (bytes[start].toInt() and 0xC0) == 0x80) {
            start++
        }
        return String(bytes, start, bytes.size - start, StandardCharsets.UTF_8)
    }

    @Synchronized
    fun status(): Status {
        val docs = if (indexFile.isFile) indexFile.readLines().count { it.isNotBlank() } else 0
        return Status(docs, if (corpusFile.isFile) corpusFile.length() else 0L, maxBytes)
    }

    @Synchronized
    fun clear() {
        corpusFile.delete()
        indexFile.delete()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
