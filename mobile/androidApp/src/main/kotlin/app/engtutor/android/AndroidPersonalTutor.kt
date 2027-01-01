package app.engtutor.android

import dev.ffmpegkit.llama.Llama
import dev.ffmpegkit.llama.LlamaConfig
import dev.ffmpegkit.llama.LlamaModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tutor.domain.PersonalAnswer
import tutor.domain.PersonalTurn
import tutor.domain.PersonalTutor
import tutor.domain.parsePersonalAnswer
import tutor.domain.parseReview

/** Local GGUF inference behind the shared domain contract. */
internal class AndroidPersonalTutor(private val models: OfflineModels) : PersonalTutor {
    private var model: LlamaModel? = null
    private val inference = Mutex()
    private var closed = false

    private suspend fun <T> infer(block: suspend (LlamaModel) -> T): T = inference.withLock {
        check(!closed)
        try {
            block(checkNotNull(model))
        } finally {
            if (closed) release()
        }
    }

    override suspend fun downloadProgress() = models.progress()

    override suspend fun translate(reply: String) = assist(reply, "Translate the text into natural Russian.")

    override suspend fun lookup(russian: String) =
        assist(russian, "Translate this Russian word or phrase into English. Give just one translation.")

    override suspend fun suggest(reply: String) = assist(reply, "Answer the question as an English learner in one short, natural English sentence.")

    private suspend fun assist(text: String, instruction: String) = infer { loaded ->
        val result = Llama.complete(loaded, prompt = text,
            systemPrompt = "$instruction Return only the result in plain text, without labels or explanations.",
            maxTokens = 96)
        parsePersonalAnswer(text, result.text).reply
    }

    override suspend fun canResumePreparation() = models.canResumePreparation()

    override suspend fun prepare(): Boolean {
        if (model != null) return true
        models.beginDownloads()
        val path = models.ensureLlm()
        models.ensureWhisper()
        // Preserve ownership of the native handle if the activity closes during loading.
        withContext(NonCancellable) {
            val loaded = withContext(Dispatchers.Default) {
                Llama.loadModel(path.absolutePath, LlamaConfig(contextSize = 2048, threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4), temperature = 0f))
            }
            if (closed) Llama.releaseModel(loaded) else model = loaded
        }
        coroutineContext.ensureActive()
        check(!closed)
        models.removePreviousLlm()
        return true
    }

    override suspend fun answer(user: String, history: List<PersonalTurn>): PersonalAnswer {
        require(user.isNotBlank() && user.length <= 500)
        val context = buildString {
            append("You are a friendly conversation partner for English practice. You understand English and Russian. Answer the speaker directly in simple English in one or two short sentences. Stay on topic. Do not edit or repeat their words.")
            if (history.isNotEmpty()) append("\nPrevious conversation:")
            history.takeLast(3).forEach {
                if (it.user.isNotBlank()) append("\nUser: ${it.user.take(150).replace('\n', ' ')}")
                append("\nAssistant: ${it.reply.take(150).replace('\n', ' ')}")
            }
        }
        val queued = android.os.SystemClock.elapsedRealtime()
        val result = infer { loaded ->
            val started = android.os.SystemClock.elapsedRealtime()
            Llama.complete(
                loaded,
                prompt = user,
                systemPrompt = context,
                maxTokens = 80,
            ).also {
                android.util.Log.d("TutorLatency", "queueMs=${started - queued} " +
                    "modelMs=${android.os.SystemClock.elapsedRealtime() - started} " +
                    "promptMs=${it.promptEvalTimeMs} generationMs=${it.generateTimeMs} tokens=${it.tokensGenerated}")
            }
        }
        return parsePersonalAnswer(user, result.text).copy(corrections = emptyList())
    }

    override suspend fun review(user: String) = infer { loaded ->
        val result = Llama.complete(
            loaded,
            prompt = "Transcript: $user\nJSON:",
            systemPrompt = """You are a conservative English proofreader. Ignore punctuation and style. If the sentence is grammatical output {"corrections":[]}. Otherwise identify one clear error or Russian word and give a minimal fix. Output JSON only. Each item in "corrections" must have fields "original" (exact wrong word), "corrected" (the English replacement), "explanation" (short reason in Russian). Do not answer the question.""",
            maxTokens = 96,
        )
        parseReview(user, result.text)
    }

    fun close() {
        closed = true
        if (!inference.isLocked) release()
    }

    private fun release() {
        model?.let(Llama::releaseModel)
        model = null
    }
}
