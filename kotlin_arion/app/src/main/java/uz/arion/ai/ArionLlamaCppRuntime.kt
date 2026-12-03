package uz.arion.ai

import java.io.File

/**
 * JNI bridge to the pinned llama.cpp native runtime.
 * All calls that load/generate should be made off the Android main thread.
 */
internal object ArionLlamaNative {
    init {
        System.loadLibrary("arion_llama_jni")
    }

    external fun nativeLoadModel(path: String, contextTokens: Int): String
    external fun nativeGenerate(prompt: String, maxNewTokens: Int): String
    external fun nativeRelease()
}

/** On-device GGUF inference. No network or third-party AI API is used here. */
class ArionLlamaCppRuntime : ArionModelRuntime {
    @Volatile private var currentState = ArionModelState(
        ArionModelStatus.NOT_INSTALLED,
        detail = "ARION lokal modeli hali yuklanmagan"
    )
    private var loaded = false

    @Synchronized
    override fun state(): ArionModelState = currentState

    @Synchronized
    override fun load(modelFile: File, contextTokens: Int) {
        currentState = ArionModelState(ArionModelStatus.LOADING, modelFile.name)
        try {
            require(modelFile.isFile && modelFile.length() >= 1024L * 1024L) {
                "GGUF model fayli topilmadi yoki juda kichik"
            }
            val result = ArionLlamaNative.nativeLoadModel(
                modelFile.absolutePath,
                contextTokens.coerceIn(512, 4096)
            )
            check(result == "READY") { "Native AI dvigateli modelni tayyorlay olmadi" }
            loaded = true
            currentState = ArionModelState(
                ArionModelStatus.LOADED,
                modelFile.name,
                "Model telefon xotirasiga yuklandi"
            )
        } catch (e: Exception) {
            loaded = false
            currentState = ArionModelState(
                ArionModelStatus.ERROR,
                modelFile.name,
                e.message ?: e.javaClass.simpleName
            )
            throw e
        }
    }

    @Synchronized
    override fun generate(prompt: String, maxNewTokens: Int): String {
        check(loaded) { "Avval ARION lokal modelini yuklang" }
        require(prompt.isNotBlank()) { "Savol bo'sh bo'lmasligi kerak" }
        currentState = currentState.copy(status = ArionModelStatus.GENERATING)
        return try {
            ArionLlamaNative.nativeGenerate(prompt, maxNewTokens.coerceIn(1, 512))
                .also {
                    currentState = currentState.copy(status = ArionModelStatus.LOADED)
                }
        } catch (e: Exception) {
            currentState = ArionModelState(
                ArionModelStatus.ERROR,
                currentState.modelName,
                e.message ?: e.javaClass.simpleName
            )
            throw e
        }
    }

    @Synchronized
    override fun stop() {
        // Current JNI generation is synchronous; cooperative cancellation will be
        // added with token callbacks when the chat UI is wired to this runtime.
    }

    @Synchronized
    override fun close() {
        if (loaded) ArionLlamaNative.nativeRelease()
        loaded = false
        currentState = ArionModelState(
            ArionModelStatus.NOT_INSTALLED,
            detail = "Model xotiradan bo'shatildi"
        )
    }
}
