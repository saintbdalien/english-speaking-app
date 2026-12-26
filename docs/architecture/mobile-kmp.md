# Mobile: архитектура Kotlin Multiplatform

**Статус:** проектное решение, перед реализацией проверяем совместимость версий Kotlin, Compose, Gradle, Android SDK и Xcode. Это не готовый к сборке код.

## 1. Цель и границы

Один продукт для Android и iOS: разговор на английском (текст и голос), понятное исправление ошибок, повторение карточек. Текстовая сессия — первый сквозной сценарий; голос добавляется через адаптеры, без переписывания UI и бизнес-логики.

**Общий код:** Kotlin Multiplatform, Compose Multiplatform, модели, сценарии, UI, маршруты, сетевой и локальный data layer. Используем Compose-совместимые AndroidX/Jetpack компоненты только после проверки поддержки обеих платформ выбранными версиями.

**Платформенный код:** доступ к микрофону, системный аудиорежим, файловая система/ключи, push-уведомления, магазин приложений, интеграция с lifecycle OS; Android — Kotlin/Android SDK, iOS — Kotlin/Native и минимальный Swift host. API-ключи AI-провайдеров, LLM prompts, вычисление entitlement и транскрибация — только backend.

Будущее: desktop/web — отдельные targets, когда продукт подтверждён; ни в domain, ни в shared screens не импортируем Android SDK или UIKit. Не обещаем одинаковую долю общего кода в процентах: это результат реализации.

## 2. Монорепозиторий: модули и владение

```text
mobile/
  settings.gradle.kts
  build.gradle.kts
  gradle/libs.versions.toml
  androidApp/                  :androidApp         Android host + Manifest
  iosApp/                                          Xcode project + Swift host
  composeApp/                  :composeApp         root Compose, DI, router, iOS framework
  core/
    model/                     :core:model
    domain/                    :core:domain
    data/                      :core:data
    platform/                  :core:platform
    ui/                        :core:ui
  feature/
    conversation/              :feature:conversation
    review/                    :feature:review
    profile/                   :feature:profile   после первого slice
```

Все модули, кроме Android host, — KMP. iOS-приложение линкует один общий framework из composeApp. Каждый модуль находится в собственном Gradle project, с явными dependencies. В первом PR создаём только необходимые модули для первого сквозного сценария; пустые feature:profile и интеграцию реальных покупок не заводим.

| Модуль | Ответственность / публичная граница |
|---|---|
| core:model | IDs, immutable модели, статусы, value objects; без сетевых DTO/SQL/Compose |
| core:domain | repository ports, use cases, бизнес-инварианты, ошибки; чистый Kotlin |
| core:data | Ktor HTTP, JSON, DTO↔model, БД, outbox, реализации repository ports, sync |
| core:platform | интерфейсы платформенных сервисов и реализации в source sets: запись/воспроизведение, local media, secure storage, системные разрешения |
| core:ui | тема, tokens, типографика, компоненты, локализуемые ресурсы, состояния загрузки/ошибки — без знания фич |
| feature:conversation | screen, state holder, reducer, presentation models, текст/голос |
| feature:review | карточки, повторение, state holder, optimistic UI |
| feature:profile | настройки, прогресс и подписка — позднее |
| composeApp | composition root, навигация, выбор реализаций, общий framework |
| androidApp / iosApp | системный вход, permissions metadata, lifecycle и native hooks |

### Граф допустимых зависимостей

Стрелка означает «может импортировать». Циклов нет. Используем implementation по умолчанию, api только для типов, намеренно экспортируемых наружу.

```mermaid
flowchart TD
    AH[androidApp] --> APP[composeApp]
    IH[iosApp / Swift] --> APP
    APP --> C[feature:conversation]
    APP --> R[feature:review]
    APP --> P[feature:profile]
    APP --> DATA[core:data]
    APP --> PLATFORM[core:platform]
    APP --> UI[core:ui]
    APP --> D[core:domain]
    APP --> M[core:model]
    C --> D
    C --> UI
    C --> PLATFORM
    C --> M
    R --> D
    R --> UI
    R --> M
    P --> D
    P --> UI
    P --> PLATFORM
    P --> M
    DATA --> D
    DATA --> M
    DATA --> PLATFORM
    D --> M
    PLATFORM --> M
```

- Feature не импортирует другую feature. Переход на карточки — callback/route, который связывает composeApp; общий контракт — в domain/model.
- Domain не зависит от data, platform, Android, Compose, Ktor, БД. Data реализует порты domain (Dependency Inversion).
- core:ui не хранит экранный state, не выполняет запросы и не навигирует.
- Схемы SQL, DTO и HTTP status codes не просачиваются в UI/domain. Публичный API repository возвращает модели, состояние загрузки и типизированные domain errors.
- Не делаем один Gradle-модуль на каждый use case, класс или слой каждой фичи. Разделяем только при реальной необходимости (независимая команда, время сборки, другая зависимость).

## 3. Source sets и классы

В примере root namespace — `com.englishspeaking.app`; окончательный package/application ID выбрать до публикации и не менять после неё без причины.

```text
core/domain/src/commonMain/kotlin/com/englishspeaking/app/domain/
  conversation/     ConversationRepository.kt, SubmitTurnUseCase.kt
  review/           ReviewRepository.kt, GradeCardUseCase.kt
  session/          ActivePracticeTimer.kt
  error/            AppError.kt
core/model/src/commonMain/kotlin/com/englishspeaking/app/model/
  conversation/     Session.kt, Turn.kt, TurnInput.kt, Correction.kt
  review/           Card.kt, Grade.kt
  identity/         UserId.kt, SessionId.kt, TurnId.kt
core/data/src/commonMain/kotlin/com/englishspeaking/app/data/
  conversation/     DefaultConversationRepository.kt
  review/           DefaultReviewRepository.kt
  remote/           ApiClient.kt, TurnDto.kt, UploadDto.kt
  local/            ConversationDao.kt, OutboxDao.kt
  sync/             OutboxProcessor.kt
  mapping/          TurnMapper.kt
core/data/src/androidMain/  # HTTP engine, Android DB driver factory
core/data/src/iosMain/      # HTTP engine, native DB driver factory
core/platform/src/commonMain/kotlin/.../platform/
  audio/            AudioRecorder.kt, AudioPlayer.kt
  permissions/      MicrophonePermission.kt
  storage/          LocalAudioStore.kt, SecureTokenStore.kt
core/platform/src/androidMain/kotlin/.../platform/
  audio/            AndroidAudioRecorder.kt, AndroidAudioPlayer.kt
  permissions/      AndroidMicrophonePermission.kt
  storage/          AndroidSecureTokenStore.kt
core/platform/src/iosMain/kotlin/.../platform/
  audio/            IosAudioRecorder.kt, IosAudioPlayer.kt
  permissions/      IosMicrophonePermission.kt
  storage/          IosSecureTokenStore.kt
feature/conversation/src/commonMain/kotlin/.../conversation/
  ConversationScreen.kt
  ConversationStateHolder.kt
  ConversationUiState.kt
  ConversationAction.kt
feature/review/src/commonMain/kotlin/.../review/
  ReviewScreen.kt
  ReviewStateHolder.kt
  ReviewUiState.kt
composeApp/src/commonMain/kotlin/.../app/
  App.kt, AppGraph.kt, AppRouter.kt
composeApp/src/iosMain/kotlin/.../app/
  MainViewController.kt
```

Каждый production source set имеет соответствующий test source set, когда нужны platform tests; чистый Kotlin в commonTest. Структура в Gradle должна отражать фактические targets и toolchain, а не просто эту схему. Для iOS simulation и device используются один iosMain и иерархические source sets.

## 4. Технический стек mobile

| Зона | Предложение |
|---|---|
| UI | Compose Multiplatform, Material 3, accessibility/semantics, локализуемые ресурсы |
| Lifecycle | общий StateHolder; при совместимой toolchain — multiplatform ViewModel + lifecycle-aware collect |
| Concurrency | kotlinx.coroutines, StateFlow, Flow; структурированная конкуррентность |
| Serialization | kotlinx.serialization; DTO в data |
| Сеть | Ktor Client, platform engines, единая обработка auth/retry/timeouts |
| БД | SQLDelight для сессий, карточек, очереди, миграций; выбор подтвердить spike |
| Настройки/токены | лёгкое key-value для некритичных settings; Keychain/Android Keystore-backed storage для refresh/access token |
| DI | ручной AppGraph + constructor injection; Koin только при росте graph и измеримой выгоде |
| Routing | общий typed router; выбрать совместимую CMP navigation библиотеку при bootstrap |
| Dependency versions | один libs.versions.toml, Gradle Wrapper, pinned версии после smoke-build на Android и iOS |
| Tests | kotlin.test, coroutine-test, fakes, Ktor MockEngine, SQL driver tests, Android/iOS device smoke |

Миграция на более тяжёлый DI/многомодульность после боли, а не заранее.

## 5. Поток данных и состояния

```mermaid
flowchart LR
    UI[Compose Screen] -->|Action| VM[StateHolder / reducer]
    VM -->|run| UC[Use case]
    UC --> PORT[Repository port]
    PORT --> IMPL[Repository impl]
    IMPL --> DB[(Local DB + outbox)]
    IMPL --> HTTP[Backend API v1]
    HTTP --> IMPL
    DB -->|Flow| VM
    VM -->|UiState| UI
```

- UI — pure render immutable state + intent; не хранит бизнес-состояние в remember. Input focus/animation — локальное UI-состояние.
- Один источник истины для persisted data — БД. Repository сначала пишет результат в БД, Flow обновляет state.
- Side effects (upload, poll, play, permission) запускаются StateHolder/UseCase, не reducer; lifecycle управляет подписками и отменой.
- Каждая async операция привязана к стабильному ID. При смене сессии старый результат не применяется к новой.
- Никаких глобальных mutable singletons и GlobalScope. Controls отключаются или показывают текущий статус; двойной tap не создаёт дубликаты.

## 6. Текстовый и голосовой turn

1. Пользователь открывает practice session; сервер создаёт sessionId, локальная запись сохраняет clientSessionId и serverSessionId. При offline — сохраняем draft, не симулируем AI.
2. Запрашиваем микрофон только при tap записи. Permission denied — текст остаётся доступен, объясняем где включить системное разрешение.
3. AudioRecorder пишет в приватный файл; LocalAudioStore выдаёт opaque blob ID, duration и MIME. Совместимый формат и лимиты согласуем с backend: bitrate, sample rate, codec, размер и длительность; 60 секунд — предлагаемый стартовый максимум одной реплики, не 10 минут непрерывного файла.
4. После stop показываем готовый локальный audio draft; пользователь нажимает «Отправить» или удаляет его. Только при подтверждении создаём local outbox job с постоянным clientTurnId и защищённым audio ref. Текстовый режим использует тот же job без upload.
5. Audio: `POST /v1/uploads`, загрузка байтов по signed URL, затем `POST /v1/sessions/{id}/turns` с audio_upload_id; text: тот же endpoint с text. Идемпотентность: при неопределённом результате повторяем **точно тот же intent** с тем же clientTurnId / Idempotency-Key. После ответа сохраняем remoteTurnId.
6. Backend принимает job асинхронно. Клиент отображает статус queued/processing и необязательную фазу stt/llm/tts/commit, наблюдает `GET /v1/turns/{id}` с адаптивным poll. SSE — оптимизация, не требование. Respect Retry-After, backoff+jitter, stop polling на terminal state.
7. Completed: сохраняем user_text, reply, corrections, server card IDs, server-measured speech duration и audio state. Данные карточек синхронизируются из GET /v1/reviews/due или GET /v1/cards/{id}; не синтезируем карточки из correction на клиенте. TTS failure не ломает текстовый результат. Expired URL — запросить свежие данные у API; не логировать URL.
8. Failed: показываем тип ошибки и сохраняем исходный draft, пока это разрешено политикой хранения. Если terminal error retryable, только по нажатию пользователя создаём новый turn с новым ID. При timeout/неопределённом исходе не пересоздаём turn.
9. В foreground resume после завершения приложения: читаем outbox и незаконченные turn из БД, продолжаем upload/poll по сохранённому состоянию. Дубликат карточки исключается уникальным serverCardId. Voice retry использует сохранившийся blob.

В MVP допускаем только одну незавершённую серверную реплику на сессию — сохраняется порядок conversation context. Мультитёрновая параллельность возможна только после явного контракта контекста и порядка.

## 7. Offline, storage, privacy

- Offline: ранее полученные сессии/карточки доступны; запись/текст сохраняются как pending draft. AI, STT и TTS не обещаем без сети. Синхронизация создаёт серверную сессию прежде, чем отправлять очередь реплик.
- SQLite хранит sessions, turns, corrections, cards, review_attempts, outbox_jobs. Первичный ключ локальных объектов — client UUID, серверные IDs и idempotency key имеют unique constraints.
- У turn job есть persisted stage: pending/uploading/submitted/polling/completed/blocked и retry metadata. Если upload ещё не привязан к accepted turn, данные signed upload можно обновлять по согласованному API; после принятия immutable intent.
- Карточки/расписание повторений принадлежат серверу. Offline review сохраняем с attemptId, cardId, grade, card revision и локальным answeredAt для очереди; по wire v1 отправляем attempt_id, grade, expected_version, reviewed_at определяет сервер. После reconnect отправляем попытки по порядку, применяем актуальный server snapshot. UI не выдаёт локальное прогнозное расписание как authoritative.
- Backoff для transient network/429/5xx, permanent 4xx блокирует job; 401 — refresh по согласованному auth, затем sign-in если нужно. Нет бесконечной retry петли и параллельных refresh storms.
- Sync запускается foreground app + ручной retry. Background WorkManager/BGTask integration — позже, с учётом системных ограничений, без гарантии немедленной фоновой отправки.
- Аудио хранится в app-private cache/secure directory и удаляется после автозагрузки/успешной обработки, отмены или retention TTL (например, до 24 ч для recoverable drafts, затем подтверждение повторной записи); политика согласуется продуктом. Не сохраняем легаси записи без цели. В crash/analytics — IDs/длительность/коды ошибок, не transcript, auth token или необработанные записи.
- Logout удаляет token и user-scoped кэш/черновики согласно подтверждённой политике; разные аккаунты не делят local DB.
- API entitlement server-authoritative, клиент только отображает состояние. Блокировки подписки и usage limits нельзя защищать лишь UI. 600 секунд — цель практики, а не техническая quota.

## 8. Платформенные адаптеры и DI

Интерфейсы + constructor injection — default; expect/actual только для небольших фабрик, где действительно нужно выбрать платформу без лишнего внедрения (например, создание DB driver). Не используем expect class для каждой domain модели.

- Android: Android manifest permission, runtime permission result; запись через native audio APIs, корректный audio focus и interruption; инициализация из Android host.
- iOS: usage description в Info.plist, permission request и AVAudioSession/запись/воспроизведение через системные API; interruption/phone call handling и освобождение session; wiring из iOS host.
- Платформенная запись/проигрывание fake-able и не импортируется напрямую из feature. Сценарий работает при text-only fallback.
- AppGraph создаёт platform adapters, API, repositories, use cases. StateHolder создаётся на scope маршрута, не на всё приложение. Использование API без привязки к Activity/UIViewController, живущим после screen.
- Сетевой клиент имеет единственный auth mechanism, refresh lock и per-request timeout. Миграции БД применяются при startup и проверяются на сохранение данных.

## 9. Daily practice, review и billing

Цель «10 минут речи» — 600 секунд подтверждённой/оценённой voiced speech в день по GET /v1/practice/today: confirmed_voice_seconds отделены от estimated_voice_seconds (proxy помечаем как приблизительные), text/review не считаем речью. Не засчитываем тишину, TTS, очередь backend или background. Daily practice timer может отдельно показывать активное время сессии, использует монотонное время (elapsed duration), pause/resume и сохранение агрегата; это не подтверждение spoken duration и не защитная billing проверка. Дневной total и timezone берём из серверной метрики.

Review — независимая feature, подписывается на repository и получает due cards, отображает вопрос/ответ, отправляет grade (и attempt ID), обновляет состояние. Алгоритм расписания и итоговый dueAt на backend.

Profile/billing — позже: native store adapter, restore purchases, purchase state processing, server verification, cross-device entitlement. Никаких секретных ключей в app. Цена $8 и 3 дня trial — продуктовая гипотеза из исходного MD, не обещание обхода store rules; согласовать тариф/пробный период по каждой платформе.

## 10. Диагностика, качество и рост

- Shared unit tests: reducer transitions, use case validation, timer pause, failures, duplicate tap, retries, terminal status.
- Repository contracts: fake remote success/failure/expired upload, polling resume, idempotency, SQL migrations, duplicate cards, review sync, stale token, auth isolation.
- Platform device tests: permission denied/granted, stop/cancel, interruptions, speaker playback, app background during recording, malformed/audio-too-long, low disk, cleanup.
- UI tests (минимум на Android, iOS smoke on macOS): text → pending → completed → correction/card → grade; voice fallback; rotation/reopen; accessibility semantics, keyboard, large text.
- CI: общие тесты + Android debug build обязательно, iOS simulator framework/app и device smoke позже на macOS. Нельзя считать iOS проверенным только по android build.
- Crash/error metrics: request/turn correlation ID, latency и stage, app/build version, queue age, rate of failed upload, microphone permission fallback. Без raw content.
- Разрезаем data/feature дальше по domains только когда это сокращает coupling, build time или даёт независимую ownership. Добавление новой feature не требует изменения existing repositories, кроме осознанного расширения общего контракта.

## 11. Первый vertical slice (порядок реализации)

1. Bootstrap mobile Gradle + Android/iOS hosts + theme + тест на commonMain; первый build на обеих платформах.
2. Immutable models, state reducer, fake repository; общая Compose conversation screen, текстовый ввод.
3. Реальный backend v1: session, submit text, poll, correction, persistent turn; мок-контракт и smoke.
4. Cards + review first grade; серверный due state; восстановление после перезапуска.
5. Native microphone permissions/recording/playback + audio upload + retry/resume.
6. Hardening: outbox, offline dashboard/draft, migration, privacy, integration tests; затем profile/billing.

Таким образом, первое полезное приложение проходит весь путь без речи (текст), а голос добавляется по существующим портам. Это позволяет проверять качество AI и retention до сложной аудиоинтеграции.

Сигнатуры, инварианты и примеры реализаций — [class-contracts.md](class-contracts.md).
