package uz.arion.ai

/**
 * JNI bridge to the llama.cpp CPU runtime. The GGUF model remains in app-private storage.
 * Calls must run off the Android main thread. A single model context is kept in memory.
 */
object ArionLlamaEngine {
    @Volatile private var handle: Long = 0L
    @Volatile private var loadedPath: String? = null

    init {
        System.loadLibrary("arion-engine")
    }

    private external fun nativeLoadModel(path: String, threads: Int, contextSize: Int): Long
    private external fun nativeGenerate(handle: Long, prompt: String, maxTokens: Int): String
    private external fun nativeFreeModel(handle: Long)

    @Synchronized
    fun load(path: String, threads: Int = 3, contextSize: Int = 2048) {
        if (handle != 0L && loadedPath == path) return
        close()
        val loaded = nativeLoadModel(path, threads.coerceIn(1, 4), contextSize.coerceIn(512, 4096))
        check(loaded != 0L) { "llama.cpp modelni xotiraga yuklay olmadi." }
        handle = loaded
        loadedPath = path
    }

    fun isReady(): Boolean = handle != 0L

    @Synchronized
    fun generate(prompt: String, maxTokens: Int = 256): String {
        check(handle != 0L) { "Avval GGUF modelini yuklang." }
        require(prompt.isNotBlank()) { "Savol bo‘sh." }
        return nativeGenerate(handle, prompt, maxTokens.coerceIn(16, 512))
    }

    @Synchronized
    fun close() {
        val old = handle
        handle = 0L
        loadedPath = null
        if (old != 0L) nativeFreeModel(old)
    }
}
