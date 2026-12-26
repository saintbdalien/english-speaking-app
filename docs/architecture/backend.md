# Backend: единое ядро для Telegram и мобильного приложения

**Статус:** проектное решение, не готовая реализация. Python + FastAPI; PostgreSQL; inference на собственном GPU с заменяемыми адаптерами. Конкретные версии библиотек и сильнейшая модель выбираются после spike и фиксируются в lock-файле/ADR.

## Цель и границы

Голосом или текстом пользователь практикует английский. Система отвечает на английском, объясняет ошибки коротко (язык объяснения — настройка), сохраняет полезные исправления в карточки. Telegram-бот на 10 тестировщиках проверяет этот поток до затрат на два нативных приложения. KMP-клиент позднее пользуется теми же use cases через REST API, без дублирования промптов, логики карточек и подписки.

Не проектируем с нуля распределённую систему, Kafka, отдельные сервисы на каждый use case. Стартуем с **modular monolith**: один backend-репозиторий и одна SQL-база; HTTP-процесс и worker могут запускаться раздельно, inference-процесс может быть на GPU-машине. При росте нагрузки масштабируем узкие места независимо.

## Компоненты и зависимости

```mermaid
flowchart TD
    TG[Telegram adapter] --> APP[Application / use cases]
    KMP[Android / iOS KMP] --> HTTP[FastAPI adapter]
    HTTP --> APP
    APP --> DOM[Domain rules]
    APP --> PORTS[Ports]
    INF[Infrastructure adapters] --> PORTS
    INF --> PG[(PostgreSQL)]
    INF --> OBJ[(Private object storage)]
    INF --> JOBS[(Persistent jobs)]
    WORKER[Turn worker] --> APP
    INF --> GPU[Inference gateway / GPU worker]
    GPU --> STT[STT]
    GPU --> LLM[LLM]
    GPU --> TTS[TTS]
```

Импорты: domain не зависит от FastAPI, ORM, Telegram и ML SDK; application зависит от domain и абстракций; adapters и инфраструктура реализуют порты; composition root собирает зависимости. SQLAlchemy модели, Pydantic DTO и domain entities не один и тот же класс. Модуль не импортирует внутренности другого модуля; интеграция через application service/port. Синхронно — прямой вызов; для долгих операций — долговечная job/outbox. Не удаляем согласованность базы в пользу событий без доказанной причины.

### Предлагаемый layout

```text
backend/
  pyproject.toml                 # зависимости и конфигурация
  src/english_app/
    main.py                      # FastAPI composition root
    config.py                    # типизированная конфигурация
    worker.py                    # consumer thread/process entry point
    telegram.py                  # bot/webhook entry point
    shared/                      # Id, Clock, Result, transaction protocol
    modules/
      identity/
      conversation/
      learning/
      media/
      billing/
      telemetry/
    adapters/
      http/                      # API routers / request-response DTO
      telegram/
    infra/
      db/                        # PostgreSQL migrations/unit of work
      jobs/                      # очередь и leases
      media/                     # S3-compatible private storage/local adapter
      inference/
        gateway.py
        faster_whisper.py
        qwen.py
        deepseek.py
        kokoro.py
        piper.py
      security/
  migrations/
  tests/{unit,integration,contract,e2e}/
```

Внутри модуля: `domain.py`, `application.py`, `ports.py`, `persistence.py`; разделять на дополнительные пакеты только при росте. Общие бизнес-типы и технические реализации не смешивать. Нельзя использовать общий `utils.py` как свалку.

| Модуль | Ответственность и ключевые классы / сервисы |
|---|---|
| identity | User, ExternalIdentity, AuthService, TokenService |
| conversation | Session, Turn, TurnStatus, Correction, TurnOrchestrator, SubmitTurn, GetTurn, CancelTurn |
| learning | Flashcard, Review, ReviewScheduler, GradeCard, GetDueCards |
| media | Upload, AudioAsset, MediaService, AudioStore, VoiceActivityDetector |
| billing | Entitlement, PurchaseEvent, UsageReservation, EntitlementService, UsageLimiter |
| telemetry | allowlisted события, агрегаты, без сырых аудио и сообщений |

Use case в разговоре вызывает сервис learning при сохранении проверенных исправлений, а не изменяет его таблицы напрямую. Billing резервирует квоту при приёме turn; завершение/ошибка освобождают или подтверждают резерв. Telegram-бот не содержит когнитивную логику: его адаптер переводит обновление в тот же SubmitTurn command и отображает результат.

## Порты и классы

Иллюстративные сигнатуры Python, а не готовый код:

```python
class SpeechToText(Protocol):
    async def transcribe(self, audio: AudioRef, language_hint: str) -> Transcript: ...

class ConversationModel(Protocol):
    async def respond(self, request: ConversationContext) -> StructuredReply: ...

class TextToSpeech(Protocol):
    async def synthesize(self, text: str, voice: VoiceSpec) -> AudioRef: ...

class ReviewScheduler(Protocol):
    def schedule(self, state: ScheduleState, grade: Grade, now: datetime) -> ScheduleState: ...

class TurnRepository(Protocol):
    async def find(self, user_id: UUID, turn_id: UUID) -> Turn | None: ...
    async def save(self, turn: Turn) -> None: ...

class JobQueue(Protocol):
    async def enqueue(self, job: TurnJob) -> None: ...
    async def claim(self, worker_id: str) -> JobLease | None: ...

class TurnOrchestrator:
    def __init__(self, stt: SpeechToText, model: ConversationModel,
                 tts: TextToSpeech, turns: TurnRepository,
                 card_service: LearningService, clock: Clock,
                 uow: UnitOfWork): ...
    async def process(self, job: TurnJob) -> None: ...
```

Каждый production adapter имеет fake для unit tests. Выбор STT (faster-whisper), LLM (Qwen/DeepSeek), TTS (Kokoro/Piper) задаётся на сервере; провайдер и модель не просачиваются в домен и клиентские DTO. Реализация LLM — локальная или внешний inference API, если в отдельном ADR подтверждены политика передачи данных, лицензия, стоимость и качество. Весь пользовательский ввод, даже текст внутри аудио, считается недоверенным: модель не получает полномочий менять подписки, БД или выполнять команды. Результат LLM валидируется по схеме и ограничениям, карточки создаёт application layer. Повторные запросы содержат стабильный идентификатор turn; автоматический retry внешнего inference не обещает ровно один оплаченный вызов, но гарантирует одну запись результата в нашей системе.

LLM получает ограниченное последние сообщениями окно контекста, норму уровня/языка объяснения и задачу. Результат: `reply_text`, список `corrections[]` с оригинальным фрагментом, исправленным фрагментом, объяснением, типом и пригодностью для карточки. Валидация: фрагмент относится к transcript/text, исправление не пустое, число карточек ограничено, не дублировать идентичные исправления. При неграмматичном ответе модели — один допустимый retry структурированного вывода, затем ошибка turn; не сохранять выдуманные исправления.

## Turn pipeline

1. Создать conversation session; получить необязательный signed upload URL, если вход голосовой.
2. Загрузить аудио в private bucket; проверить ownership, content type, реальный формат/длительность/размер декодированием, а не доверять metadata. Если вход текстовый, upload/STT нет.
3. `SubmitTurn`: проверить сессию, квоты и идемпотентность, зарезервировать usage, вставить Turn(queued) и Job **одной транзакцией**. Для MVP один незавершённый turn на session, чтобы история не нарушала порядок.
4. Worker забирает job с lease/heartbeat. STT → transcript → LLM → validate/normalize. Статусы и временные артефакты каждого этапа сохраняются по мере выполнения, чтобы не повторять удачные этапы. Для временных ошибок ограниченные retries с jitter; после лимита terminal failure.
5. TTS (если включено) — best effort: synthesis после проверки текста, ограниченный deadline; недоступный TTS не отменяет полезный ответ или карточки. Turn завершается с `audio.state=unavailable`. Наличие аудио не является критерием корректности речи. На финальном этапе commit записать reply, corrections, cards, usage и состояние completed атомарно.
6. Клиент получает Turn DTO; polling в MVP, позже SSE как оптимизация. Telegram отправляет одно итоговое сообщение, возможны отдельные voice reply. При потерянном клиентском соединении computation продолжается; клиент восстанавливает status по ID.
7. Явная отмена — best effort до коммита: worker проверяет cancel_requested между этапами, транзакция фиксирует одно терминальное состояние. Если результат уже committed, отмена не откатывает карточки.

Если worker умер, просроченный lease освобождается. Фехтование по lease token/version не позволяет старому worker перезаписать новые данные. Unique constraints на turn key и generation of cards предотвращают дубли. При рестарте потеря in-memory очереди недопустима: SQL job table (проверенная lease реализация) или внешняя durable queue. Для первых пользователей SQL достаточен; Redis/отдельный брокер добавлять при подтверждённой нагрузке. Файлы orphan uploads очищаются job-ом.

### Хранение данных

Все ID — UUID, timestamps — UTC. Ownership проверяется на каждом запросе и в repository, а не только на UI. DB constraints и миграции обязательны.

| Таблица / entity | Поля и связи |
|---|---|
| users | id, timezone, locale, teaching_level, created_at, deleted_at |
| external_identities | user_id, issuer, subject, unique(issuer,subject) |
| consent_receipts | user_id, policy_version, accepted, optional_analytics, accepted_at, request_id; unique(user_id, request_id) |
| sessions | id, user_id, mode, topic, started_at, ended_at |
| turns | id, user_id, session_id, client_turn_id, status, phase, input_kind, input_text/transcript, reply_text, audio_asset_id, error_code, timestamps; unique(user_id, client_turn_id) |
| corrections | id, turn_id, original, corrected, explanation, category |
| flashcards | id, user_id, source_correction_id, front, back, normalized_key, schedule state, due_at, version; unique(user_id, normalized_key) |
| reviews | id, card_id, user_id, grade, reviewed_at, request_id, prev_state, next_state; unique(user_id, request_id) |
| audio_assets/uploads | id, user_id, object_key (не публичный URL), checksum, duration, expires_at |
| entitlements | user_id, status, provider, trial_ends_at, valid_until |
| purchase_events | provider, event_id, payload hash, processed_at; unique(provider,event_id) |
| usage_ledger | user_id, turn_id, reserved/settled minutes/units, billable reason |
| jobs | id, turn_id, stage, attempts, available_at, lease_token, lease_until, status |
| idempotency_requests | user_id, method/path scope, key, payload_hash, result_resource_id, expires_at |

Индексировать `turns(session_id, created_at)`, `flashcards(user_id, due_at)`, `jobs(status, available_at)`, внешние ключи. Для prompt history использовать последние N turns с ограничением токенов. Сырые аудио не хранить в PostgreSQL.

### Review schedule

Создаём карточку только из проверенной correction либо переиспользуем существующую по нормализованному ключу; не сбрасываем расписание карточки при повторе той же ошибки. Новая карточка доступна сразу; пользователь может убрать её из колоды (soft dismiss), не удаляя оригинальную correction из истории. Grade: `again | hard | good | easy`; schedule рассчитывается backend, версия scheduler сохраняется. На MVP детерминированная, конфигурируемая интервальная политика: again 10 мин (переход в relearning), hard 1 день, good 1 / 3 / 7 / 14 / 30 … дней по успешным повторениям, easy — следующий более длинный интервал. Это стартовая гипотеза, не утверждение об уникальном оптимальном алгоритме. Вычисление относительно server review time; timezone только для отображения и привычек. При переходе на FSRS другой scheduler и миграция без изменения API. Один request_id и optimistic card version обеспечивают отсутствие двойного grade (повтор idempotent, stale version → conflict с актуальным state; новое применение оценки после согласия пользователя требует нового attempt_id).

## Authentication, authorization, privacy

- Telegram: верифицированный bot/webhook update, identity namespace Telegram (`issuer=telegram`, subject ID); обработка update idempotent; токен бота только на сервере. Отдельная учётная запись не привязывается к Telegram по совпадающему имени/телефону.
- Mobile: стандартный OIDC login через system browser + PKCE, провайдер выбирается отдельно. Backend создаёт/находит identity, выдаёт короткоживущий access token и refresh token rotation с отзывом. Secure storage — Keychain/Keystore. Не хранить секреты API, GPU или DB в приложении.
- Link identity только после доказанного владения обеими учётками; предотвращать захват/дубли аккаунтов. До согласования политики не реализовывать самовольное merging.
- До upload/turn enforce принятие текущей версии условий (версионированный consent receipt); Telegram и mobile используют один policy gate. Отзыв прекращает дальнейшую обработку; optional analytics выключается отдельно. Не хранить содержимое consent screen как telemetry.
- HTTPS, private bucket, signed URLs с коротким TTL и ограниченным object/key; ограничение объёма загрузки на gateway и фактически принятого файла; rate limit per user/IP (с учетом shared IP), максимальный размер текста/контекста, дедлайны и квоты.
- Не логировать голос, transcript, prompts, token, signed URLs; трассировка по turn_id и обезличенному техническому ID. Аудио по умолчанию временно (предлагаем удалять исходник после завершения обработки, TTL не более 24 ч для зависших загрузок и синтезированных объектов; сроки и согласие согласовать перед пилотом). Пользователь может удалить историю и аккаунт; удаление включает объекты, cards, идентификаторы в inference storage, lifecycle backups документируется. Экспорт и retention policy согласовать с пользователем до production.
- Внешним моделям не отправлять историю без согласованной privacy policy. Для аналитики allowlist событий без содержимого реплик; не использовать записи для обучения по умолчанию.

## Billing

Гипотеза из исходного задания: $8/месяц и 3 дня trial. В пилоте на 10 людях доступ бесплатный по invite; не тратить время на интеграцию магазина до проверки удержания. Ограничить эксплуатационные риски общей квотой минут/GPU time. Mobile store policy, географию и доступного billing provider проверить до запуска оплаты. Не считать ввод цены/квитанции из UI основанием для доступа.

Entitlement service — единая authoritative точка доступа. Состояния: `pilot, trialing, active, expired, none`; trial — один раз по согласованному правилу (антиабуз, hand-off Telegram/mobile), не включать автоматически recurring charge без корректного пользовательского согласия и платформенного flow. После окончания доступ read-only к истории/прошлым карточкам — **предложение**, до продуктового ADR. Premium-функциональность и лимиты конфигурируемы. Verify purchase server-side, расписание/expiry по времени сервера; signed webhooks и idempotent apply. Sandbox покупки и события отмены/restore обязательны до публикации. Финансовые реквизиты backend не хранит.

## Deployment and capacity

| Стадия | Схема |
|---|---|
| Pilot | один app VM (API/Telegram + worker), managed PostgreSQL или локальная БД с backup, private object storage, отдельный GPU inference runtime; Docker Compose dev |
| MVP | контейнерные HTTP replicas + отдельный worker pool, GPU service в private network; одна БД, migrations job, staging/prod |
| Scale | горизонтально API, ограниченные CPU workers, GPU pools независимо по STT/LLM/TTS только при измеренной нагрузке, очередь с backpressure, autoscaling по queue depth/oldest age/GPU memory |

С самого начала web/API process не загружает модель для каждого HTTP request. Model runtime warmed up, ограниченная параллельность по VRAM; batching только после измерения p95. Model weights, prompt template version, schema version и модель логируются без пользовательских данных. Смена модели через config/staging eval, rollout/canary при появлении трафика. Версии weights и лицензии закрепить в ADR. Отдельные SLA на inference overlap с CPU, GPU overload → bounded queue/429/Retry-After; не запускать бесконечные retries.

**Целевые гипотезы для spike**, не измеренный SLA: max 60 секунд voice input, до 10 MB, text ≤ 2 000 знаков, turn accept p95 ≤ 500 ms без upload, полный типовой голосовой turn p95 ≤ 15 s на выбранном hardware. При истечении deadline отдавать контролируемый failure. 5xx/429/timeout retry максимум 2 дополнительных попытки в пределах дедлайна; ошибки валидации/прав доступа/квот не retry. Непригодное аудио (тишина, неразборчивое) — явная ошибка, а не догадки модели. Если подходит VAD, отличать речь и молчание; метрика 10 минут речи не должна брать длину TTS или ожидания.

Метрики: requests/errors/duration, per-stage latency p50/p95, queue_depth/oldest_job, GPU utilization/VRAM, token/audio volume, success rate, TTS unavailable rate, cards per turn, costs per active user/day. Business events: канонический словарь в [validation-plan.md](../product/validation-plan.md), включая `practice_session_started, turn_completed, review_submitted, consent_accepted` (schema version/event ID); дневная цель — вычисляемая метрика, retention D7 по продуктовому определению. Hold данные для аналитики отдельно от логов. Health/readiness (DB + очередь), модельная readiness отдельно. Backups и restore drill, staging smoke, автоматический миграционный тест, runbook rollback/DB restore. Не публиковать live production admin dashboards unauthenticated.

## Definition of done backend пилота

- Один Telegram путь: текст и аудио через shared SubmitTurn, исправление/ответ и карточки; TTS best effort.
- Unit tests orchestration сломан STT/LLM/TTS, idempotency/review algorithms; contract tests JSON; integration DB + concurrency, signed upload ownership, retries/leases; E2E с непродуктивными fake-моделями.
- GPU smoke с разрешённым тестовым аудио отдельно; измерить качество STT, pedagogical correctness корректировок, latency, стоимость. Лицензии runtime/models и budget gates в ADR.
- Удаление тестовой аудиозаписи и аккаунта проверено; каналы логов не содержат transcript/credentials.
- Пилот имеет минимальную метрику 10 минут практики и D7; доступ к billing отложен до продуктового решения.
