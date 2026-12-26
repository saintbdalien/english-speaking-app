# Kotlin: контракты классов и ownership

**Статус:** проект API классов (не компилировавшийся production scaffold). Фрагменты иллюстрируют общие типы и зависимости; agents добавляют package/import, реальные реализации, миграции и тесты в соответствующих модулях. Мобильный wire API согласуется с backend-контрактом, не выводится из Kotlin автоматически.

## 1. Принципы ООП

- Immutable value objects и data classes для состояния, поведения через use cases и repositories. Не моделируем приложение огромным singleton AppManager.
- SOLID: один повод для изменения; DI через конструктор; узкие порты; composition вместо наследования. Наследование допустимо для sealed sum types и framework lifecycle.
- Абстракции появляются на границах (remote/local data, время, аудио, permissions), а не вокруг каждого private mapper.
- Названия сценариев выражают действие пользователя: SubmitTurn, ObserveConversation, GradeCard. Скоупы и lifecycle не спрятаны в singleton.
- Без Kotlin `!!` и uncaught framework errors в business code. CancellationException проходит вверх, ошибки I/O преобразуются в domain errors. Ошибка backend не равна пользовательской ошибке.

## 2. core:model

UUID создаётся на клиенте для offline и idempotency; remote ID сохраняется отдельно. Backend принимает JSON snake_case, Kotlin model — camelCase. Идентификаторы для реально разных сущностей нельзя случайно подставить друг вместо друга.

```kotlin
@JvmInline value class ClientSessionId(val value: String)
@JvmInline value class SessionId(val value: String)       // server ID
@JvmInline value class ClientTurnId(val value: String)
@JvmInline value class TurnId(val value: String)          // server ID
@JvmInline value class CardId(val value: String)
@JvmInline value class CorrectionId(val value: String)
@JvmInline value class ReviewAttemptId(val value: String)
@JvmInline value class AudioBlobId(val value: String)

data class PracticeSession(
    val clientId: ClientSessionId,
    val serverId: SessionId?,
    val createdAtEpochMs: Long,
)

data class LocalMediaRef(
    val id: AudioBlobId,
    val mimeType: String,
    val durationMs: Long,
    val sizeBytes: Long,
)

sealed interface TurnInput {
    data class Text(val text: String) : TurnInput
    data class Voice(val media: LocalMediaRef) : TurnInput
}

enum class RemoteTurnStatus {
    QUEUED, PROCESSING, COMPLETED, FAILED, CANCELLED
}
enum class TurnPhase { STT, LLM, TTS, COMMIT }
enum class LocalTurnStage {
    DRAFT, PENDING, UPLOADING, SUBMITTED, POLLING, COMPLETED, BLOCKED
}
enum class ReplyAudioState { READY, UNAVAILABLE, NOT_REQUESTED }
enum class SpeechDurationQuality {
    ESTIMATED_VOICED, RECORDING_LENGTH_PROXY, UNKNOWN, NOT_APPLICABLE
}

data class Correction(
    val id: CorrectionId,
    val original: String,
    val corrected: String,
    val explanation: String,
    val cardId: CardId?,
)

data class TurnResult(
    val userText: String, // typed text or transcript
    val userSpeechSeconds: Double?,
    val speechDurationQuality: SpeechDurationQuality,
    val assistantReply: String,
    val corrections: List<Correction>, // carries server card IDs; card content from review API
    val audioState: ReplyAudioState,
)

data class TurnError(val code: String, val retryable: Boolean, val requestId: String?)

data class Turn(
    val localId: ClientTurnId,
    val localSessionId: ClientSessionId,
    val serverId: TurnId?,
    val input: TurnInput,
    val localStage: LocalTurnStage,
    val remoteStatus: RemoteTurnStatus?,
    val phase: TurnPhase?,
    val result: TurnResult?,
    val error: TurnError?,
)

data class Card(
    val id: CardId,
    val prompt: String,
    val answer: String,
    val explanation: String?,
    val dueAtEpochMs: Long,
    val version: Long, // server authoritative
    val sourceCorrectionId: CorrectionId?,
    val active: Boolean,
)

data class PracticeProgress(
    val localDate: String,
    val timezone: String,
    val confirmedVoiceSeconds: Long,
    val estimatedVoiceSeconds: Long,
    val goalVoiceSeconds: Long,
    val completedTextTurns: Int,
)
enum class Grade { AGAIN, HARD, GOOD, EASY }

data class ReviewAttempt(
    val id: ReviewAttemptId,
    val cardId: CardId,
    val grade: Grade,
    val expectedVersion: Long,
    val answeredAtEpochMs: Long, // local outbox metadata; not submitted in v1
)
```

Эти модели задают клиентскую business semantics, не точную JSON схему backend. Пока не согласован формат timestamp/IDs/DDL, не использовать модели напрямую для serialization.

**Инварианты:**
- Voice input с подтверждённым immutable media ref; файл можно удалить после успешной обработки, сохранив metadata.
- Статусы server и local разделены: например, локальный PENDING ещё не означает, что сервер принял turn.
- Result применяется только к соответствующим IDs; terminal server state не откатывается в processing из-за старого ответа.
- Cards уникальны по server ID. Клиент не угадывает новый dueAt при неизвестном результате синхронизации.

## 3. core:domain — типизированный результат, порты и сценарии

```kotlin
sealed interface AppError {
    data object Offline : AppError
    data object Unauthorized : AppError
    data object PermissionDenied : AppError
    data object InvalidInput : AppError
    data object MediaUnavailable : AppError
    data object EntitlementRequired : AppError
    data class RateLimited(val retryAfterMs: Long?) : AppError
    data class Retryable(val code: String) : AppError
    data class StaleCardVersion(val currentCard: Card) : AppError
    data class Permanent(val code: String) : AppError
}
sealed interface Outcome<out T> {
    data class Ok<T>(val value: T) : Outcome<T>
    data class Err(val error: AppError) : Outcome<Nothing>
}

interface ConversationRepository {
    // openOrCreate also works offline: the remote session can be resolved later.
    suspend fun openOrCreate(id: ClientSessionId): Outcome<PracticeSession>
    fun observeTurns(id: ClientSessionId): Flow<List<Turn>>
    // Atomically persist immutable input and outbox job; never wait for whole AI pipeline.
    suspend fun enqueueTurn(
        session: ClientSessionId,
        turn: ClientTurnId,
        input: TurnInput,
    ): Outcome<Turn>
    suspend fun retryPending(id: ClientTurnId): Outcome<Unit>
    suspend fun syncPending(): Outcome<Unit>
    // Implementation retrieves fresh server link and downloads to a private cache.
    suspend fun prepareReplyAudio(id: TurnId): Outcome<LocalMediaRef>
}

sealed interface ReviewSubmission {
    data class Pending(val attemptId: ReviewAttemptId) : ReviewSubmission
    data class Accepted(val serverCard: Card) : ReviewSubmission
}

interface PracticeProgressRepository {
    fun observeToday(): Flow<PracticeProgress?>
    suspend fun refreshToday(): Outcome<Unit> // GET /v1/practice/today
}

interface ReviewRepository {
    fun observeDueCards(): Flow<List<Card>>
    suspend fun refreshDueCards(): Outcome<Unit>
    suspend fun submit(attempt: ReviewAttempt): Outcome<ReviewSubmission>
    suspend fun fetchCard(id: CardId): Outcome<Card>
}

fun interface ClientTurnIdFactory {
    fun next(): ClientTurnId
}
fun interface ReviewAttemptIdFactory {
    fun next(): ReviewAttemptId
}
fun interface EpochClock {
    fun nowMs(): Long
}
fun interface MonotonicClock {
    fun elapsedMs(): Long
}
```

Порт repository скрывает локальную БД, upload и polling; feature видит очередь и updates в Flow. Клиентский sync job имеет стабильный Idempotency-Key. Новая попытка пользователя создаёт новый ключ; сетевой retry — нет.

```kotlin
class SubmitTurnUseCase(
    private val repository: ConversationRepository,
    private val ids: ClientTurnIdFactory,
    private val policy: TurnInputPolicy,
) {
    suspend operator fun invoke(
        session: ClientSessionId,
        input: TurnInput,
    ): Outcome<Turn> {
        val normalized = when (input) {
            is TurnInput.Text -> TurnInput.Text(input.text.trim())
            is TurnInput.Voice -> input
        }
        if (!policy.accepts(normalized)) {
            return Outcome.Err(AppError.InvalidInput)
        }
        return repository.enqueueTurn(session, ids.next(), normalized)
    }
}

class TurnInputPolicy(
    private val maxTextChars: Int,
    private val maxAudioMs: Long,
    private val maxAudioBytes: Long,
    private val allowedMimeTypes: Set<String>,
) {
    fun accepts(input: TurnInput): Boolean = when (input) {
        is TurnInput.Text -> input.text.isNotBlank() &&
            input.text.length <= maxTextChars
        is TurnInput.Voice -> input.media.durationMs in 1..maxAudioMs &&
            input.media.sizeBytes in 1..maxAudioBytes &&
            input.media.mimeType in allowedMimeTypes
    }
}

class GradeCardUseCase(
    private val repository: ReviewRepository,
    private val ids: ReviewAttemptIdFactory,
    private val clock: EpochClock,
) {
    suspend operator fun invoke(card: Card, grade: Grade): Outcome<ReviewSubmission> {
        return repository.submit(
            ReviewAttempt(ids.next(), card.id, grade, card.version, clock.nowMs())
        )
    }
}
```

Вызов GradeCardUseCase означает **новое** пользовательское действие; retry повторяет уже persisted attempt, а не вызывает use case повторно. При 409 STALE_CARD_VERSION загружаем GET /v1/cards/{id} и показываем свежую версию карты, пользователь подтверждает повторное действие с новым attempt ID. Не меняем payload старого идемпотентного запроса.

```kotlin
class ActivePracticeTimer(private val clock: MonotonicClock) {
    private var startedMs: Long? = null
    private var accumulatedMs: Long = 0

    fun resume() {
        if (startedMs == null) startedMs = clock.elapsedMs()
    }
    fun pause() {
        val start = startedMs ?: return
        accumulatedMs += (clock.elapsedMs() - start).coerceAtLeast(0)
        startedMs = null
    }
    fun elapsedMs(): Long {
        val start = startedMs ?: return accumulatedMs
        return accumulatedMs + (clock.elapsedMs() - start).coerceAtLeast(0)
    }
}
```

Timer — пример class ownership для одного session-scoped owner; сериализовать накопленный агрегат при lifecycle stop, никогда не сохранять monotonic timestamp на рестарт. Служит для локальной длительности активной практики, не voiced seconds. Цель 10 минут — серверные confirmedVoiceSeconds; estimatedVoiceSeconds маркируем отдельно, text/review не прибавляем.

## 4. core:platform — абстракции и native реализации

Native сервисы используют общие типы из model, а не domain ошибки. Feature или data преобразуют ошибки слоя platform в AppError. Все platform classes имеют явный ресурсный lifecycle.

```kotlin
enum class PermissionStatus { UNKNOWN, GRANTED, DENIED, RESTRICTED }
enum class RecorderState { IDLE, RECORDING, INTERRUPTED, ERROR }
enum class PlayerState { IDLE, PLAYING, PAUSED, ERROR }

sealed interface AudioFailure {
    data object PermissionDenied : AudioFailure
    data object LimitReached : AudioFailure
    data object DeviceUnavailable : AudioFailure
    data object FileUnavailable : AudioFailure
}
sealed interface AudioOutcome<out T> {
    data class Ok<T>(val value: T) : AudioOutcome<T>
    data class Err(val reason: AudioFailure) : AudioOutcome<Nothing>
}
interface MicrophonePermission {
    suspend fun current(): PermissionStatus
    suspend fun request(): PermissionStatus
}
interface AudioRecorder {
    val state: StateFlow<RecorderState>
    suspend fun start(maxDurationMs: Long): AudioOutcome<Unit>
    suspend fun stop(): AudioOutcome<LocalMediaRef>
    suspend fun cancel()
    fun close()
}
interface AudioPlayer {
    val state: StateFlow<PlayerState>
    suspend fun play(media: LocalMediaRef): AudioOutcome<Unit>
    fun pause()
    fun stop()
    fun close()
}

interface LocalAudioStore {
    suspend fun exists(id: AudioBlobId): Boolean
    // Bounded first-release reader; reject oversized files before allocation.
    suspend fun readBounded(id: AudioBlobId, maxBytes: Int): ByteArray
    suspend fun remove(id: AudioBlobId)
    suspend fun clearExpired()
}
interface SecureTokenStore {
    suspend fun load(): String?
    suspend fun save(refreshToken: String)
    suspend fun clear()
}
```

При росте объёма файла заменить readBounded на потоковый source и Ktor upload body; domain/feature этого не замечают. Файл передаётся по ID, не URI публичного хранилища. Разрешениями управляет platform adapter, запись завершается корректно при interruption. Device callbacks не удерживают уничтоженный host. Пример concrete classes:

| commonMain | androidMain | iosMain |
|---|---|---|
| AudioRecorder | AndroidAudioRecorder | IosAudioRecorder |
| AudioPlayer | AndroidAudioPlayer | IosAudioPlayer |
| MicrophonePermission | AndroidMicrophonePermission | IosMicrophonePermission |
| SecureTokenStore | AndroidSecureTokenStore | IosSecureTokenStore |
| LocalAudioStore | AndroidLocalAudioStore | IosLocalAudioStore |

## 5. core:data — реализация портов

Публичный на границе composeApp — фабрика/реализация repository. Остальные data components internal, чтобы feature не могла обращаться к HTTP или DAO напрямую.

```kotlin
internal interface ConversationRemoteDataSource {
    // Map JSON schema under /v1 at this boundary, as agreed with backend.
    suspend fun createSession(clientId: ClientSessionId): SessionDto
    suspend fun requestUpload(media: LocalMediaRef): UploadDto
    suspend fun uploadBytes(upload: UploadDto, bytes: ByteArray)
    suspend fun submitTurn(
        sessionId: SessionId,
        clientTurnId: ClientTurnId,
        body: TurnInputDto,
    ): TurnDto
    suspend fun fetchTurn(id: TurnId): TurnDto
}

internal interface ReviewRemoteDataSource {
    suspend fun dueCards(): List<CardDto>
    suspend fun fetchCard(id: CardId): CardDto
    suspend fun submitReview(attempt: ReviewAttemptDto): CardDto
}

internal data class OutboxJob(
    val turnId: ClientTurnId,
    val stage: LocalTurnStage,
    val remoteTurnId: TurnId?,
    val uploadId: String?,
    val attemptCount: Int,
    val notBeforeEpochMs: Long,
)

internal interface OutboxDao {
    suspend fun findNextEligible(nowEpochMs: Long): OutboxJob?
    suspend fun update(job: OutboxJob)
    suspend fun markBlocked(turnId: ClientTurnId, errorCode: String)
}
```

`DefaultConversationRepository` — работа с use case, transactional write turn + outbox, expose local Flow, подготовка TTS. `OutboxProcessor` — согласованный с foreground scope worker, one-in-flight per session, persisted stage, backoff/retry, request correlation. `DefaultReviewRepository` — due list, persisted attempts, optimistic/pending UI, authoritative server version updates.

Data-only types: `SessionDto`, `TurnInputDto`, `TurnDto`, `UploadDto`, `CorrectionDto`, `CardDto`, `ReviewAttemptDto`, `ApiErrorDto`, mappers. Upload DTO не сохраняет signed URL надолго; сохраняем uploadId, URL можно обновить. Миграции БД и unique constraints реализованы в local layer. Transaction обновляет turn result (включая card IDs из corrections), outbox и durable pending card-refresh marker; отдельный review sync подтянет содержимое server-created cards через due/cards API и удалит marker. Восстановление после crash не теряет card refresh, event не синтезируется на клиенте.

### Idempotency state machine

```text
DRAFT -> PENDING -> UPLOADING (voice only) -> SUBMITTED -> POLLING -> COMPLETED
                     |                                     |
                     +--------- transient retry -----------+
                                   |
                                   + permanent -> BLOCKED -> user action
```

- PENDING text bypasses upload; для server acceptance сохраняем remoteTurnId.
- Если POST timeout, тот же clientTurnId и body. Если remote ID известен, GET/poll, а не повтор POST.
- Если запрос ожидает uploadId, persist тело до первого POST; запрещено поменять idempotency body при повторе. Если результат неизвестен, выясняем судьбу первого intent.
- Completed terminal status означает продуктовый outcome; FAILED/CANCELLED — показать явный terminal state; для известного terminal failed + retryable новый turn допустим только после explicit user action с новым ID.
- Retry выбирается по типу ошибки, а не по тому, что экран ушёл в loading.
- Для analytics latency фиксируются stage boundaries в elapsed clock; network request time не прибавляется в активные 10 минут.

## 6. feature:conversation — UDF

```kotlin
data class ConversationUiState(
    val turns: List<Turn> = emptyList(),
    val text: String = "",
    val recording: Boolean = false,
    val voiceDraft: LocalMediaRef? = null,
    val permission: PermissionStatus = PermissionStatus.UNKNOWN,
    val submitting: Boolean = false,
    val canSend: Boolean = false,
    val activeElapsedMs: Long = 0,
    val error: AppError? = null,
)

sealed interface ConversationAction {
    data class TextChanged(val value: String) : ConversationAction
    data object SendText : ConversationAction
    data object StartRecording : ConversationAction
    data object StopRecording : ConversationAction
    data object CancelRecording : ConversationAction
    data object SendVoice : ConversationAction
    data object DeleteVoiceDraft : ConversationAction
    data class Retry(val turn: ClientTurnId) : ConversationAction
    data class PlayReply(val turn: TurnId) : ConversationAction
    data object PausePractice : ConversationAction
    data object ResumePractice : ConversationAction
    data object ErrorDismissed : ConversationAction
}

class ConversationStateHolder(
    private val sessionId: ClientSessionId,
    private val submitTurn: SubmitTurnUseCase,
    private val repository: ConversationRepository,
    private val recorder: AudioRecorder,
    private val player: AudioPlayer,
    private val localAudioStore: LocalAudioStore,
    private val microphone: MicrophonePermission,
    private val timer: ActivePracticeTimer,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(ConversationUiState())
    val state: StateFlow<ConversationUiState> = _state.asStateFlow()

    // Design contract: dispatch updates state; operations run serialized where necessary.
    fun dispatch(action: ConversationAction) { /* implementation task */ }
    fun onScreenStopped() { /* pause timer; cancel/finish recording safely */ }
    fun close() { /* cancel route child jobs and release audio resources */ }
}
```

Scope принадлежит маршруту, StateHolder создаёт собственный child job или lifecycle ViewModel, не отменяет родительский app scope. StateHolder собирает `repository.observeTurns(sessionId)`. Reducer для чистых transitions создаёт копию state; длительные side-effects запускаются отдельно. Navigate/permission settings — ephemeral effect channel или route callback, не stored command с повторным исполнением после rotation.

```kotlin
@Composable
fun ConversationScreen(
    state: ConversationUiState,
    onAction: (ConversationAction) -> Unit,
) {
    // UI components only; previews inject fake state.
    // TextField, messages, mic/send, status, corrections, retry/audio controls.
}
```

Route получает state lifecycle-aware, передаёт actions и закрывает holder в соответствии с host lifecycle. После rotation и app resume — восстанавливаем из БД и outbox, а не запускаем новое API действие.

### Обязательные state transitions

| Event | Реакция |
|---|---|
| TextChanged | Validate draft locally; source state обновлён |
| SendText, duplicate tap | Enqueue ровно один immutable turn, clear draft только после local transaction ok |
| StartRecording, denied | Error/fallback text, без обращения к recorder |
| StartRecording, permission granted | Recorder.recording, max duration |
| StopRecording | File ref → local voiceDraft; не отправляем автоматически |
| SendVoice | Confirm draft → persisted outbox, clear draft only after commit |
| DeleteVoiceDraft | Delete private draft and restore text UI |
| Interrupted, cancel | Закрыть ресурс; draft или delete according to policy; не отправлять без согласия |
| Processing | Show phase and resume status, not blocking whole screen |
| Completed | Render reply/corrections/cards; opt-in audio |
| Failed | Show actionable failure; valid retry only |
| Screen leaves | Stop player, pause timer, close recorder; app-scoped outbox remains |

## 7. feature:review

```kotlin
data class ReviewUiState(
    val cards: List<Card> = emptyList(),
    val activeCardId: CardId? = null,
    val revealed: Boolean = false,
    val pendingAttempts: Set<ReviewAttemptId> = emptySet(),
    val error: AppError? = null,
)
sealed interface ReviewAction {
    data object Reveal : ReviewAction
    data class Rate(val grade: Grade) : ReviewAction
    data object Refresh : ReviewAction
    data object Retry : ReviewAction
}
class ReviewStateHolder(
    private val repository: ReviewRepository,
    private val gradeCard: GradeCardUseCase,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(ReviewUiState())
    val state: StateFlow<ReviewUiState> = _state.asStateFlow()
    fun dispatch(action: ReviewAction) { /* implementation task */ }
}
```

ActiveCardId указывает на stable card ID, а не позицию в списке. Повторный tap grade блокируется до persist. Offline pending grade видим и отличается от committed server response. STALE_CARD_VERSION не перезаписывает тихо оценку пользователя.

## 8. Composition root

Предлагаемый AppGraph живёт на app/session scope (не singleton static), platform APIs передаются отдельным factory из Android/iOS hosts.

```kotlin
class AppGraph(
    val conversationRepository: ConversationRepository,
    val reviewRepository: ReviewRepository,
    val submitTurn: SubmitTurnUseCase,
    val gradeCard: GradeCardUseCase,
    val turnInputPolicy: TurnInputPolicy,
    private val routeFactory: ScreenGraphFactory,
) {
    fun conversation(
        session: ClientSessionId,
        scope: CoroutineScope,
    ): ConversationStateHolder =
        routeFactory.createConversation(session, scope)

    fun review(scope: CoroutineScope): ReviewStateHolder =
        routeFactory.createReview(scope)
}

interface ScreenGraphFactory {
    fun createConversation(
        session: ClientSessionId,
        scope: CoroutineScope,
    ): ConversationStateHolder
    fun createReview(scope: CoroutineScope): ReviewStateHolder
}
```

`DefaultAppGraphFactory` создаёт platform adapters, Ktor Client, database drivers, sync scope, mapper, repositories and use cases; ScreenGraphFactory создаёт screen-scoped timer/audio resources. AppGraph закрывается при logout/смене аккаунта, корректно останавливает все app-scoped jobs и обновляет user storage namespace. Если добавляется DI framework, public repository ports и screen contracts остаются теми же.

## 9. Минимальный тест на use case

```kotlin
// In core:domain/src/commonTest; fake repository records args.
@Test
fun blankInputDoesNotEnqueue() = runTest {
    val repo = FakeConversationRepository()
    val useCase = SubmitTurnUseCase(
        repo,
        ClientTurnIdFactory { ClientTurnId("fake-turn-id") },
        TurnInputPolicy(
            maxTextChars = 1_000,
            maxAudioMs = 60_000,
            maxAudioBytes = 10_000_000,
            allowedMimeTypes = setOf("audio/mp4"),
        ),
    )
    val result = useCase(ClientSessionId("fake-session"), TurnInput.Text("   "))
    assertIs<Outcome.Err>(result)
    assertEquals(0, repo.enqueueCount)
}
```

Значения политики выше — параметры для теста, а не фиксированные продуктовые лимиты. Test harness должен подставить fake repository. Отдельно проверить valid text trimmed; exactly one enqueue on double tap at presentation layer; cancellation; remote protocol, retries и resume (data tests); platform audio native smoke.

**Definition of done для изменения контрактов:** мобильный code компилируется по обязательным targets; соответствующие docs/DTO/OpenAPI и review conflicts синхронизированы; есть test на happy path и failure path; ни одно поле сетевой модели не требуется UI напрямую, нет новых запрещённых межмодульных зависимостей.
