package app.engtutor.android

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/** Android owns the transfer; verified model files are installed in app-private storage. */
internal class OfflineModels(context: Context) {
    private val app = context.applicationContext
    private val directory = File(app.filesDir, "models").also { it.mkdirs() }
    private val downloads = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val ids = app.getSharedPreferences("offline_model_downloads", Context.MODE_PRIVATE)

    private data class Model(
        val name: String,
        val source: String,
        val bytes: Long,
        val sha256: String,
        val signature: ByteArray? = null,
    )

    private val llm = Model(
        "qwen2.5-1.5b-instruct-q4_k_m.gguf",
        "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/91cad51170dc346986eccefdc2dd33a9da36ead9/qwen2.5-1.5b-instruct-q4_k_m.gguf",
        1_117_320_736L,
        "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e",
        byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte()),
    )
    private val whisper = Model(
        "ggml-base.bin",
        "https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-base.bin",
        147_951_465L,
        "60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe",
    )

    suspend fun canResumePreparation(): Boolean = withContext(Dispatchers.IO) {
        listOf(llm, whisper).all { model ->
            ids.contains("model:${model.name}") || valid(File(directory, model.name), model)
        }
    }

    suspend fun progress(): Float = withContext(Dispatchers.IO) {
        val bytes = listOf(llm, whisper).sumOf { model ->
            if (valid(File(directory, model.name), model)) return@sumOf model.bytes
            val id = ids.getLong("model:${model.name}", -1L)
            if (id < 0) return@sumOf 0L
            downloads.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
                if (!cursor.moveToFirst()) 0L else
                    cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                        .coerceIn(0L, model.bytes)
            }
        }
        bytes.toFloat() / (llm.bytes + whisper.bytes)
    }

    /** Queue both files while the app is visible. Transfers then survive activity/process loss. */
    suspend fun beginDownloads() = withContext(Dispatchers.IO) {
        listOf(llm, whisper).forEach { model ->
            File(directory, "${model.name}.part").delete() // Incomplete transfer from the previous in-app downloader.
            if (!valid(File(directory, model.name), model)) queueIfNeeded(model)
        }
    }

    suspend fun ensureLlm(): File = ensure(llm)

    suspend fun removePreviousLlm() = withContext(Dispatchers.IO) {
        val old = "Qwen3.5-2B_Q4_k_m.gguf"
        val id = ids.getLong("model:$old", -1L)
        if (id >= 0L) {
            downloads.remove(id)
            ids.edit().remove("model:$old").apply()
        }
        File(directory, old).delete()
        File(directory, "$old.install").delete()
    }

    suspend fun ensureWhisper(): File {
        val model = ensure(whisper)
        File(directory, "ggml-base.en.bin").delete()
        return model
    }

    private suspend fun ensure(model: Model): File = withContext(Dispatchers.IO) {
        val target = File(directory, model.name)
        if (valid(target, model)) {
            clearDownload(model)
            return@withContext target
        }
        target.delete()
        val id = queueIfNeeded(model)
        var installed = false
        while (!installed) {
            coroutineContext.ensureActive()
            val state = downloads.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
                if (!cursor.moveToFirst()) null else Pair(
                    cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                    cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)),
                )
            }
            when (state?.first) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    try { install(model, target) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) {
                        clearDownload(model)
                        throw failure
                    }
                    clearDownload(model)
                    installed = true
                }
                DownloadManager.STATUS_FAILED, null -> {
                    clearDownload(model)
                    error("Model download failed (${state?.second ?: -1})")
                }
                else -> delay(750)
            }
        }
        target
    }

    private fun queueIfNeeded(model: Model): Long {
        val key = "model:${model.name}"
        val existing = ids.getLong(key, -1L)
        if (existing >= 0L) return existing
        val staged = stagedFile(model)
        check(staged.parentFile?.mkdirs() == true || staged.parentFile?.isDirectory == true)
        staged.delete()
        val request = DownloadManager.Request(Uri.parse(model.source))
            .setTitle("English Speaking · ${if (model == llm) "Qwen" else "Whisper"}")
            .setDescription("Модель для разговора без интернета")
            .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, "models/${model.name}")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setAllowedOverRoaming(false)
        val id = downloads.enqueue(request)
        if (!ids.edit().putLong(key, id).commit()) {
            downloads.remove(id)
            error("Cannot remember model download")
        }
        return id
    }

    private suspend fun install(model: Model, target: File) {
        val temporary = File(directory, "${model.name}.install")
        temporary.delete()
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            stagedFile(model).inputStream().use { input ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        bytes += count
                    }
                }
            }
            check(bytes == model.bytes) { "Incomplete model download" }
            check(digest.digest().joinToString("") { "%02x".format(it) } == model.sha256) {
                "Model checksum mismatch"
            }
            check(valid(temporary, model)) { "Invalid model file" }
            target.delete()
            check(temporary.renameTo(target)) { "Cannot install local model" }
        } finally { temporary.delete() }
    }

    private fun clearDownload(model: Model) {
        val key = "model:${model.name}"
        val id = ids.getLong(key, -1L)
        if (id < 0L) return
        downloads.remove(id)
        ids.edit().remove(key).apply()
        stagedFile(model).delete()
    }

    private fun stagedFile(model: Model): File {
        val parent = checkNotNull(app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)) {
            "App download storage is unavailable"
        }
        return File(parent, "models/${model.name}")
    }

    private fun valid(file: File, model: Model): Boolean {
        if (!file.isFile || file.length() != model.bytes) return false
        val signature = model.signature ?: return true
        return file.inputStream().use { input ->
            val header = ByteArray(signature.size)
            input.read(header) == header.size && signature.contentEquals(header)
        }
    }
}
