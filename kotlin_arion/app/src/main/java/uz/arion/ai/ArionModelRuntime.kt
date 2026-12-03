package uz.arion.ai

import java.io.File

/**
 * ARION local model contract.
 *
 * This is an integration boundary only: it does not pretend that a native
 * inference engine or model weights are already bundled. A concrete llama.cpp
 * JNI implementation will be added and device-tested in a later step.
 */
interface ArionModelRuntime {
    fun state(): ArionModelState
    fun load(modelFile: File, contextTokens: Int = 2048)
    fun generate(prompt: String, maxNewTokens: Int = 256): String
    fun stop()
    fun close()
}

enum class ArionModelStatus {
    NOT_INSTALLED,
    READY_TO_LOAD,
    LOADING,
    LOADED,
    GENERATING,
    ERROR
}

data class ArionModelState(
    val status: ArionModelStatus,
    val modelName: String? = null,
    val detail: String? = null
)

/**
 * Validates a model file in app-private storage before a native runtime loads it.
 * The model is deliberately not bundled into the APK because model weights can
 * be several gigabytes and must be managed independently from app updates.
 */
class ArionModelStore(private val modelDirectory: File) {
    companion object {
        const val DEFAULT_MODEL_FILE = "arion-phone-model.gguf"
        private const val MIN_MODEL_BYTES = 1L * 1024L * 1024L
    }

    fun modelFile(): File = File(modelDirectory, DEFAULT_MODEL_FILE)

    fun status(): ArionModelState {
        val file = modelFile()
        if (!file.exists()) {
            return ArionModelState(
                status = ArionModelStatus.NOT_INSTALLED,
                detail = "ARION modeli hali telefonga joylanmagan"
            )
        }
        if (!file.isFile || file.length() < MIN_MODEL_BYTES) {
            return ArionModelState(
                status = ArionModelStatus.ERROR,
                modelName = file.name,
                detail = "Model fayli noto'g'ri yoki to'liq emas"
            )
        }
        return ArionModelState(
            status = ArionModelStatus.READY_TO_LOAD,
            modelName = file.name,
            detail = "Model fayli topildi; native runtime bilan yuklash hali ulanmagan"
        )
    }
}
