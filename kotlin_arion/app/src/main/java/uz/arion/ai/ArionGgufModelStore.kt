package uz.arion.ai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.os.StatFs
import java.io.File
import java.io.FileOutputStream

/** Imports a user-selected GGUF file into app-private storage. The model is never bundled in the APK. */
class ArionGgufModelStore(private val context: Context) {
    val modelFile: File
        get() = File(File(context.filesDir, "models"), "arion-local.gguf")

    fun importModel(uri: Uri): File {
        val resolver = context.contentResolver
        var declaredSize = -1L
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (index >= 0 && !cursor.isNull(index)) declaredSize = cursor.getLong(index)
            }
        }
        require(declaredSize < 0L || declaredSize >= 100L * 1024L * 1024L) {
            "Tanlangan fayl GGUF model uchun juda kichik."
        }
        val parent = modelFile.parentFile ?: error("Model papkasi ochilmadi")
        if (!parent.exists() && !parent.mkdirs()) error("Model papkasini yaratib bo‘lmadi")
        val available = StatFs(parent.absolutePath).availableBytes
        require(declaredSize < 0L || available >= declaredSize + 150L * 1024L * 1024L) {
            "Telefonda modelni nusxalash uchun bo‘sh joy yetarli emas."
        }
        val temp = File(parent, "arion-local.gguf.partial")
        try {
            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > 3L * 1024L * 1024L * 1024L) {
                            error("Model hajmi 3 GB chegarasidan oshdi.")
                        }
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            } ?: error("Tanlangan faylni o‘qib bo‘lmadi.")
            require(temp.length() >= 100L * 1024L * 1024L) { "Fayl GGUF modelga o‘xshamaydi yoki to‘liq ko‘chmadi." }
            val header = ByteArray(4)
            temp.inputStream().use { if (it.read(header) != 4) error("Model fayli buzilgan.") }
            require(header.contentEquals(byteArrayOf(0x47, 0x47, 0x55, 0x46))) {
                "Fayl GGUF formatida emas."
            }
            if (modelFile.exists() && !modelFile.delete()) error("Eski modelni almashtirib bo‘lmadi.")
            if (!temp.renameTo(modelFile)) error("Modelni yakuniy joyga ko‘chirib bo‘lmadi.")
            return modelFile
        } catch (error: Exception) {
            temp.delete()
            throw error
        }
    }
}
