package app.engtutor.android

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/** Model files stay in app-private storage; interrupted downloads are discarded. */
internal class OfflineModels(context: Context) {
    private val directory = File(context.filesDir, "models").also { it.mkdirs() }

    suspend fun ensureLlm(): File = ensure(
        "Qwen3.5-2B_Q4_k_m.gguf",
        "https://huggingface.co/SandLogicTechnologies/Qwen3.5-2B-GGUF/resolve/1ec6fa077665fd6b86584c81fa05cd4f1b3f2b17/Qwen3.5-2B_Q4_k_m.gguf",
        1_270_808_448L,
        byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte()),
        "516a5ce4d26131c7e8278b57fa3ee877ca85c98a8a2bbe8ff0fd52aa8cc4322b",
    )

    suspend fun ensureWhisper(): File {
        val model = ensure(
            "ggml-base.bin",
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-base.bin",
            147_951_465L,
            null,
            "60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe",
        )
        File(directory, "ggml-base.en.bin").delete()
        return model
    }

    private suspend fun ensure(name: String, source: String, expectedBytes: Long, signature: ByteArray?, sha256: String): File =
        withContext(Dispatchers.IO) {
            val target = File(directory, name)
            if (valid(target, expectedBytes, signature)) return@withContext target
            target.delete()
            val pending = File(directory, "$name.part")
            pending.delete()
            try {
                val connection = (URL(source).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                }
                try {
                    check(connection.responseCode == HttpURLConnection.HTTP_OK) { "Model download failed" }
                    val digest = MessageDigest.getInstance("SHA-256")
                    connection.inputStream.use { input ->
                        pending.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                digest.update(buffer, 0, count)
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    check(digest.digest().joinToString("") { "%02x".format(it) } == sha256) {
                        "Model checksum mismatch"
                    }
                } finally { connection.disconnect() }
                check(valid(pending, expectedBytes, signature)) { "Incomplete model download" }
                check(pending.renameTo(target)) { "Cannot install local model" }
                target
            } finally { pending.delete() }
        }

    private fun valid(file: File, expectedBytes: Long, signature: ByteArray?): Boolean {
        if (!file.isFile || file.length() != expectedBytes) return false
        if (signature == null) return true
        return file.inputStream().use { input ->
            val header = ByteArray(signature.size)
            input.read(header) == header.size && signature.contentEquals(header)
        }
    }
}
