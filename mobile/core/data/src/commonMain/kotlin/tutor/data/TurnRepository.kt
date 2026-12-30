package tutor.data

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToOneOrNull
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.IOException
import kotlinx.serialization.encodeToString
import tutor.data.local.PracticeDatabase
import tutor.domain.AppError
import tutor.domain.ConversationRepository
import tutor.domain.Outcome
import tutor.domain.valid
import tutor.model.*
import tutor.platform.LocalAudioStore
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class)
private fun newKey() = Uuid.random().toString()

/** Serialize commands for this authenticated session. SQL transitions never span network calls. */
internal class TurnRepository(
    private val api: ConversationApi,
    database: PracticeDatabase,
    private val account: String,
    private val store: LocalAudioStore,
    private val lock: Mutex,
) : ConversationRepository {
    private val queries = database.conversationQueries

    private suspend fun read(): Journal = withContext(Dispatchers.IO) {
        try {
            queries.state(account).executeAsOneOrNull()?.let { conversationJson.decodeFromString<Journal>(it) }
                ?: Journal(newKey())
        } catch (_: Exception) {
            throw CallFailure(AppError.Storage)
        }
    }

    private suspend fun save(state: Journal): Journal = withContext(Dispatchers.IO) {
        try {
            queries.persist(account, conversationJson.encodeToString(state))
            state
        } catch (_: Exception) {
            throw CallFailure(AppError.Storage)
        }
    }

    private suspend fun <T> command(action: suspend () -> T): Outcome<T> = lock.withLock {
        try {
            Outcome.Ok(action())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: CallFailure) {
            Outcome.Err(failure.error)
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            Outcome.Err(AppError.Offline)
        } catch (_: IllegalArgumentException) {
            Outcome.Err(AppError.InvalidResponse)
        }
    }

    override fun observeTurns() = queries.state(account).asFlow()
        .mapToOneOrNull(Dispatchers.IO)
        .map { payload ->
            payload?.let { conversationJson.decodeFromString<Journal>(it).turns.map(Intent::model) }.orEmpty()
        }

    override suspend fun currentConsent() = command { api.consent() }

    override suspend fun acceptConsent(policyVersion: String) = command {
        if (policyVersion.isBlank() || policyVersion.length > 64) reject("VALIDATION_ERROR")
        val journal = read()
        val key = journal.consentKey?.takeIf { journal.consentVersion == policyVersion } ?: newKey()
        save(journal.copy(consentVersion = policyVersion, consentKey = key))
        val status = api.accept(policyVersion, key)
        save(journal.copy(consentVersion = null, consentKey = null))
        status
    }

    override suspend fun enqueueTurn(input: TurnInput, requestTts: Boolean) = command {
        enqueue(read(), input, requestTts).model()
    }

    private suspend fun enqueue(journal: Journal, input: TurnInput, tts: Boolean): Intent {
        if (!input.valid()) reject("VALIDATION_ERROR")
        if (journal.turns.any { it.pending }) reject("TURN_IN_PROGRESS")
        val intent = when (input) {
            is TurnInput.Text -> Intent(newKey(), text = input.text, requestTts = tts)
            is TurnInput.Voice -> {
                val media = input.media
                if (!store.exists(media.id)) reject("VOICE_DRAFT_MISSING")
                Intent(
                    newKey(), requestTts = tts, uploadKey = newKey(),
                    voice = VoiceRef(media.id.value, media.durationMs, media.sizeBytes),
                )
            }
        }
        // Recent context only. Never serialize audio, authorization or destination URLs.
        save(journal.copy(turns = journal.turns.takeLast(19) + intent))
        return intent
    }

    override suspend fun syncPending() = command {
        val journal = read()
        journal.turns.lastOrNull { it.pending }?.let { sync(journal, it) }
        Unit
    }

    override suspend fun retryPending(id: String) = command {
        val journal = read()
        val prior = journal.requireTurn(id)
        val intent = when {
            prior.pending -> prior
            prior.remote?.error?.retryable == true ->
                enqueue(journal, prior.model().input ?: reject("VOICE_DRAFT_MISSING"), prior.requestTts)
            else -> reject("NOT_RETRYABLE")
        }
        sync(read(), intent)
    }

    private fun Journal.requireTurn(id: String): Intent =
        turns.find { it.clientId == id } ?: reject("NOT_FOUND")

    override suspend fun cancel(id: String) = command {
        val journal = read()
        val item = journal.requireTurn(id)
        if (!item.pending) return@command
        val cancelling = item.copy(cancelKey = item.cancelKey ?: newKey())
        sync(save(journal.replace(cancelling)), cancelling)
    }

    private suspend fun sync(initial: Journal, source: Intent) {
        var journal = initial
        var item = source
        try {
            if (item.cancelKey != null) {
                cancelRemote(journal, item)
                return
            }
            item.remote?.let { remote ->
                receive(journal, item, api.status(remote.id))
                return
            }
            // Never reuse a previous opt-in after revocation or a policy change.
            if (!api.consent().accepted) throw CallFailure(AppError.PermissionDenied)
            val session = journal.serverSession ?: api.start(journal.localSession).also {
                journal = save(journal.copy(serverSession = it))
            }
            if (item.voice != null && item.uploadedId == null) {
                val uploadId = upload(item)
                item = item.copy(uploadedId = uploadId)
            }
            if (!item.submitting) {
                item = item.copy(submitting = true)
                journal = save(journal.replace(item))
            }
            val remote = api.submit(session, item)
            receive(journal, item, remote)
        } catch (failure: CallFailure) {
            val error = failure.error
            if (error is AppError.Permanent && item.remote == null && item.cancelKey == null) {
                when (error.code) {
                    "UPLOAD_EXPIRED" -> {
                        val reset = item.copy(uploadKey = newKey(), uploadedId = null, submitting = false)
                        save(journal.replace(reset))
                        throw CallFailure(AppError.Retryable(error.code))
                    }
                    "SESSION_ENDED" -> {
                        save(journal.copy(localSession = newKey(), serverSession = null))
                        throw CallFailure(AppError.Retryable(error.code))
                    }
                    "TURN_IN_PROGRESS" -> throw CallFailure(AppError.Retryable(error.code))
                    else -> save(journal.replace(item.copy(localFailure = error.code)))
                }
            }
            throw failure
        }
    }

    private suspend fun cancelRemote(journal: Journal, draft: Intent) {
        // An unknown POST result must be reconciled, never submitted just to cancel.
        val remote = draft.remote ?: if (draft.submitting) {
            api.recent(checkNotNull(journal.serverSession)).find { it.clientId == draft.clientId }
                ?.checkedFor(draft, journal.serverSession)
        } else null
        if (remote != null) {
            receive(journal, draft, api.cancel(remote.id, checkNotNull(draft.cancelKey)))
        } else {
            save(journal.replace(draft.copy(discarded = true, text = null, voice = null)))
            draft.voice?.let { store.remove(AudioBlobId(it.id)) }
        }
    }

    private suspend fun receive(journal: Journal, item: Intent, response: RemoteTurn) {
        val remote = response.checkedFor(item, checkNotNull(journal.serverSession))
        val next = item.copy(
            remote = remote.withoutLink(),
            text = item.text.takeUnless { remote.status == "cancelled" },
            voice = null,
        )
        save(journal.replace(next))
        item.voice?.let { store.remove(AudioBlobId(it.id)) }
    }

    private suspend fun upload(draft: Intent): String {
        val voice = checkNotNull(draft.voice)
        val blob = AudioBlobId(voice.id)
        if (!store.exists(blob)) reject("VOICE_DRAFT_MISSING")
        val bytes = try {
            store.readBounded(blob, voice.size.toInt())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            reject("VOICE_DRAFT_MISSING")
        }
        if (bytes.size.toLong() != voice.size) reject("INVALID_VOICE_SIZE")
        try {
            repeat(2) { attempt ->
                val target = api.destination(checkNotNull(draft.uploadKey), voice.size)
                try {
                    api.upload(target, bytes)
                    return target.id
                } catch (failure: CallFailure) {
                    // Re-resolve the short-lived URL using the same upload key, once.
                    if (attempt != 0 || failure.error != AppError.Permanent("NOT_FOUND")) throw failure
                }
            }
            error("Unreachable")
        } finally {
            bytes.fill(0)
        }
    }

    override suspend fun replyAudio(id: String) = command {
        val journal = read()
        val item = journal.requireTurn(id)
        val serverId = item.remote?.takeIf { it.status == "completed" }?.id ?: reject("NOT_READY")
        val session = checkNotNull(journal.serverSession)
        suspend fun fresh(): ByteArray {
            val turn = api.status(serverId).checkedFor(item, session)
            val audio = turn.result?.audio
            if (audio?.state != "ready" || audio.url == null) reject("AUDIO_UNAVAILABLE")
            return api.playback(audio.url, serverId)
        }
        try {
            fresh()
        } catch (failure: CallFailure) {
            if (failure.error != AppError.Permanent("NOT_FOUND")) throw failure
            fresh()
        }
    }
}
