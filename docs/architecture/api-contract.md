# HTTP API — контракт клиента KMP и backend

**Статус:** проект API v1 до реализации, open for review. После согласования source of truth становится автоматически генерируемая OpenAPI schema в backend, contract tests и client DTO mapping. Этот документ задаёт семантику, которую нельзя менять несовместимо после релиза v1.

- Base URL: `https://<api-host>/v1`. JSON UTF-8, поля snake_case. UUID строками, timestamps ISO-8601 UTC. Cursor pagination для списков. Все запросы пользователя по HTTPS с `Authorization: Bearer <access_token>`, кроме endpoint получения сессии/auth refresh.
- Для мутаций, которые повторяются после сетевого сбоя: `Idempotency-Key: <client-generated UUID>`; в body UUID сохраняется как client_session_id / client_turn_id / attempt_id, если применимо. Тот же ключ + **тот же payload** возвращает тот же идентификатор ресурса и актуальное его состояние; изменённый payload → 409 IDEMPOTENCY_CONFLICT. Ключ и payload привязываются атомарно при успешном приёме мутации; pre-accept validation error сам по себе не резервирует ключ. Namespace key по user + operation. Durable unique keys на сессии, turns, reviews защищают даже после TTL записи idempotency; retention >= максимальный reconnect/retry interval, согласованный до релиза.
- 4xx при некорректном вводе/доступе, 5xx при инфраструктурной ошибке. UI реагирует на машинный error code, human message необязателен. 401 обновляет access token один раз (single-flight refresh), затем auth required; 403 не retry. Мобильное приложение не обращается напрямую к моделям.
- В MVP batch/полный ответ, voice message upload + polling; SSE/streaming — совместимое расширение, не обязательная зависимость клиента.

## Endpoint inventory

| HTTP | Endpoint | Назначение | Успех |
|---|---|---|---|
| POST | /auth/session | exchange подтверждённого identity provider proof/code | 200 |
| POST | /auth/refresh | rotation refresh token | 200 |
| POST | /auth/logout | revoke refresh | 204 |
| GET | /me | профиль и настройки | 200 |
| GET | /consents/current | опубликованная версия условий и статус пользователя | 200 |
| POST | /consents | подтверждение текущей версии; опциональная аналитика отдельно | 201 |
| PATCH | /me | обновить язык объяснения, уровень, timezone | 200 |
| DELETE | /me | аутентифицированное удаление аккаунта, async cleanup | 202 |
| GET | /entitlements | статус доступа, trial/expiry, доступные возможности | 200 |
| GET | /practice/today | прогресс речи за локальный день | 200 |
| POST | /sessions | создать сессию | 201 |
| GET | /sessions?cursor=... | история сессий | 200 |
| GET | /sessions/{id} | текущая сессия | 200 |
| GET | /sessions/{id}/turns?cursor=... | история turn | 200 |
| POST | /sessions/{id}/end | завершить сессию | 200 |
| POST | /uploads | получить private upload destination | 201 |
| POST | /sessions/{id}/turns | принять пользовательскую реплику | 202 |
| GET | /turns/{id} | статус и результаты обработки | 200 |
| POST | /turns/{id}/cancel | запросить отмену | 200/202 |
| GET | /turns/{id}/events | **после MVP, опционально** SSE по состоянию turn | 200 |
| GET | /reviews/due?limit=20&cursor=... | карточки к повторению | 200 |
| GET | /cards/{id} | актуальное состояние карточки (для sync/rebase) | 200 |
| POST | /cards/{id}/reviews | запись grade, расчёт интервала | 201 |
| POST | /cards/{id}/dismiss | скрыть карточку | 200 |

Auth provider и redirect URI выбираются отдельно. Нельзя реализовать собственный password/OTP flow из этой таблицы без отдельного design. Purchase validation/webhooks — отдельный private contract после выбора billing provider; client не получает права по присланному полю `paid: true`.

## 0. Consent

Перед processing текста/голоса сервер проверяет подтверждение актуальной версии условий обработки данных. Клиент отображает объяснение и собирает явное действие пользователя. Возвращаем `403 CONSENT_REQUIRED` до принятия turn/upload; без согласия не запускаем inference. Мобильное системное разрешение микрофона не заменяет consent. Минимальный контракт `POST /v1/consents` (Idempotency-Key UUID):

```json
{
  "policy_version": "pilot-1",
  "accepted": true,
  "optional_analytics": false
}
```

Ответ 201: server-stamped receipt с policy_version, accepted_at, optional_analytics; текущий статус читается через GET /consents/current. Повтор того же key/payload не создаёт лишний receipt. Смена optional analytics или отзыв согласия — отдельное явное действие с новым key, backend закрывает дальнейшую обработку при `accepted=false` и прекращает необязательную аналитику; delete account — отдельный endpoint. Опубликованный policy текст/версия, retention и правовые требования — gate перед пилотом. Мобильный клиент не отправляет voice до подтверждения.

## 1. Session

```http
POST /v1/sessions
Idempotency-Key: 00000000-0000-4000-8000-000000000001
Content-Type: application/json
```
```json
{
  "client_session_id": "00000000-0000-4000-8000-000000000001",
  "mode": "free_conversation",
  "topic": "daily_routine"
}
```
Ответ 201:
```json
{
  "id": "00000000-0000-4000-8000-000000000011",
  "client_session_id": "00000000-0000-4000-8000-000000000001",
  "mode": "free_conversation",
  "topic": "daily_routine",
  "status": "active",
  "started_at": "2026-01-15T10:00:00Z",
  "ended_at": null
}
```
Client session UUID позволяет создать offline черновик; turn можно отправить только после получения настоящего server session ID. Server session status `active|ended`. Завершить сессию можно, когда обработка turn окончена; при закрытом экране необязательно заканчивать session (resume/timeout — политика). Сессия не заменяет глобальный user auth session.

## 2. Upload (только для voice)

```http
POST /v1/uploads
Idempotency-Key: 00000000-0000-4000-8000-000000000002
```
```json
{
  "content_type": "audio/wav",
  "size_bytes": 125000,
  "purpose": "user_voice"
}
```
Ответ 201:
```json
{
  "id": "00000000-0000-4000-8000-000000000021",
  "upload_url": "https://<private-storage-host>/<short-lived-upload>",
  "method": "PUT",
  "headers": {"Content-Type": "audio/wav"},
  "expires_at": "2026-01-15T10:05:00Z",
  "max_bytes": 1920044
}
```
Client выполняет PUT строго с headers из ответа, без backend bearer token на storage domain. Для T004/T011 принимаем audio/wav, RIFF WAVE mono PCM signed 16-bit little-endian 16 kHz, заголовок 44 байта, длительность 1–60 000 мс, максимум 1 920 044 байта. Проверяем формат, размер и длительность на сервере. Object TTL и URL expiry — разные. Пока turn не принят, просроченный upload требует renewed destination/новый upload; не подменять upload_id в уже принятом turn idem request. Если ответ на POST /uploads потерялся, повторить эту мутацию с тем же ключом и body: API вернёт тот же upload ID и обновлённый URL, пока запись upload действительна. При неопределённом результате PUT повторить PUT по действительному URL. Если запись upload уже истекла, создать новый upload с новым upload key. После подтверждённого pre-accept UPLOAD_EXPIRED можно отправить тот же client_turn_id с новым upload_id: запрос не был принят и ключ не был зарезервирован. При неопределённом результате SubmitTurn сперва повторяем первоначальный запрос без изменений; менять payload можно только после достоверного подтверждения, что turn не принят.

## 3. Submit turn: voice/text, unified contract

```http
POST /v1/sessions/00000000-0000-4000-8000-000000000011/turns
Idempotency-Key: 00000000-0000-4000-8000-000000000003
```
```json
{
  "client_turn_id": "00000000-0000-4000-8000-000000000003",
  "input": {
    "kind": "voice",
    "audio_upload_id": "00000000-0000-4000-8000-000000000021"
  },
  "request_tts": true
}
```
Для текста — идентичный endpoint, другой tagged union:
```json
{
  "client_turn_id": "00000000-0000-4000-8000-000000000004",
  "input": {"kind": "text", "text": "I went to work yesterday."},
  "request_tts": false
}
```
Ответ 202, `Location: /v1/turns/{id}`:
```json
{
  "id": "00000000-0000-4000-8000-000000000031",
  "session_id": "00000000-0000-4000-8000-000000000011",
  "client_turn_id": "00000000-0000-4000-8000-000000000003",
  "status": "queued",
  "phase": null,
  "created_at": "2026-01-15T10:01:00Z",
  "updated_at": "2026-01-15T10:01:00Z",
  "result": null,
  "error": null
}
```

Turn state machine:

| status | phase | Семантика |
|---|---|---|
| queued | null | durable приём запроса, ещё нет worker |
| processing | stt / llm / tts / commit | текущий этап; stt только для voice, tts только по запросу |
| completed | null | reply + corrections + cards persisted, TTS best effort |
| failed | null | terminal fail с error payload; retryable описывает возможность нового turn |
| cancelled | null | terminal cancellation до коммита, без результата |

Переходы между этапами возможны при внутренних retries; нельзя воспринимать `phase` как точный прогресс в %. Один незавершённый turn per session, остальные → 409 TURN_IN_PROGRESS. UI при timeout не повторяет заявку с новым client_turn_id, пока не выяснен статус исходной. GET turn или безопасный повтор того же POST восстанавливает состояние. Новый turn с новым ID создаётся после explicit retry failed turn, если `retryable`, с уже известным статусом исходного.

## 4. Turn result

```http
GET /v1/turns/00000000-0000-4000-8000-000000000031
```
```json
{
  "id": "00000000-0000-4000-8000-000000000031",
  "session_id": "00000000-0000-4000-8000-000000000011",
  "client_turn_id": "00000000-0000-4000-8000-000000000003",
  "status": "completed",
  "phase": null,
  "created_at": "2026-01-15T10:01:00Z",
  "updated_at": "2026-01-15T10:01:09Z",
  "result": {
    "user_text": "Yesterday I go to work.",
    "user_speech_seconds": 2.4,
    "speech_duration_quality": "estimated_voiced",
    "reply_text": "What did you do after work?",
    "corrections": [
      {
        "id": "00000000-0000-4000-8000-000000000041",
        "original": "I go to work",
        "corrected": "I went to work",
        "explanation": "После yesterday используй Past Simple: went.",
        "category": "grammar",
        "card_id": "00000000-0000-4000-8000-000000000051"
      }
    ],
    "audio": {
      "state": "ready",
      "url": "https://<private-storage-host>/<short-lived-playback>",
      "expires_at": "2026-01-15T10:05:09Z"
    }
  },
  "error": null
}
```

Audio `state`: `ready | unavailable | not_requested`. Для `unavailable / not_requested` поля url/expires_at — null. После истечения signed URL клиент повторяет GET turn (при существующем audio object выдаётся новый URL); если object уже очищен — `unavailable`. Результат текста и карточки остаются. Не делать обязательной регенерацию TTS при каждом GET.

`user_speech_seconds` — server-measured/estimated voiced speech, не whole recording/TTS/playback. Для text 0 и `speech_duration_quality=not_applicable`; при отсутствии VAD только явно помеченное `recording_length_proxy` (не засчитывать молчание как подтверждённую речь); недостоверные данные — null/`unknown`. `corrections` может быть пустым, card_id nullable, если исправление не требует карточки; оценки педагогического качества отделены от UI формата.

Poll с 1–2 секунд при активном screen, экспоненциальное увеличение до 5 секунд/backoff с jitter, соблюдать Retry-After; после долгого фона stop polling и on resume GET актуального статуса. UI может показывать фазу и локальный sending state. Для более низкой latency позже добавить SSE (`event: turn.updated`, `id: <sequence>`, `data: <current TurnDTO>`), reconnect использует `Last-Event-ID` если поддерживается, иначе GET; SSE не единственный источник истины. Незавершённые токены не коммитят карточки и не считаются результатом.

## 5. Flashcards, review

```http
GET /v1/reviews/due?limit=20
```
```json
{
  "items": [
    {
      "id": "00000000-0000-4000-8000-000000000051",
      "front": "Yesterday I go to work.",
      "back": "Yesterday I went to work.",
      "explanation": "После yesterday используй Past Simple: went.",
      "source_correction_id": "00000000-0000-4000-8000-000000000041",
      "due_at": "2026-01-15T10:01:09Z",
      "version": 1,
      "state": "active"
    }
  ],
  "next_cursor": null
}
```
```http
POST /v1/cards/00000000-0000-4000-8000-000000000051/reviews
Idempotency-Key: 00000000-0000-4000-8000-000000000005
```
```json
{
  "attempt_id": "00000000-0000-4000-8000-000000000005",
  "grade": "good",
  "expected_version": 1
}
```
Ответ 201:
```json
{
  "review_id": "00000000-0000-4000-8000-000000000061",
  "attempt_id": "00000000-0000-4000-8000-000000000005",
  "grade": "good",
  "reviewed_at": "2026-01-15T10:03:00Z",
  "card": {
    "id": "00000000-0000-4000-8000-000000000051",
    "front": "Yesterday I go to work.",
    "back": "Yesterday I went to work.",
    "explanation": "После yesterday используй Past Simple: went.",
    "source_correction_id": "00000000-0000-4000-8000-000000000041",
    "due_at": "2026-01-16T10:03:00Z",
    "version": 2,
    "state": "active"
  }
}
```

Grade: `again | hard | good | easy`. Card state: `active | dismissed`. Повтор той же оценки с тем же attempt_id **не** меняет due_at/version повторно. При stale expected_version и новом attempt_id — 409 STALE_CARD_VERSION, `details.current_version` и GET /cards/{id}; пользователь может согласиться оценить заново с актуальной version и новым attempt_id. Нельзя незаметно повторно записать grade с новым ID. Offline — хранить локальный pending attempt и не показывать серверный due_at как подтверждённый до sync. Dismiss (idempotent) исключает card из due и не уничтожает correction history.

**Правила синхронизации T005.** Операции требуют действующего согласия.
Новая активная карточка появляется сразу при фиксации реплики. Принимаются только
проверенные по схеме исправления с `card_eligible=true` и различимыми исходным
и исправленным фрагментами. Для сопоставления внутри аккаунта сервер применяет
NFKC, Unicode case folding и сворачивает пробелы в паре original / corrected.
Дубликат ссылается на прежнюю карточку, включая скрытую, без сброса расписания.

- `GET /v1/reviews/due` возвращает до `limit` активных карточек, срок которых наступил. Диапазон 1–100, по умолчанию 20. Порядок по `due_at`, затем UUID. Передавайте непрозрачный `next_cursor` без изменений как query-параметр cursor. Значение null завершает обход.
- Для grade UUID заголовка `Idempotency-Key` совпадает с `attempt_id`. Повтор возвращает 201 с первоначальными полями оценки и **текущей** карточкой. Подмена карты, оценки или ожидаемой версии с тем же ключом возвращает 409 IDEMPOTENCY_CONFLICT. Новый запрос с актуальной версией скрытой карточки возвращает 409 CARD_DISMISSED.
- `POST /v1/cards/{id}/dismiss` принимает `Idempotency-Key` без тела и возвращает 200 с Card в состоянии dismissed. Версия меняется только при первом скрытии. История исправлений доступна владельцу через исходную реплику.
- Начальная политика v1 отсчитывает интервалы от времени приёма сервером в UTC. Again сбрасывает шаг и назначает повтор через 10 минут. Hard оставляет шаг и назначает повтор через 24 часа. Good продвигает на один шаг по ряду 1, 3, 7, 14, 30 суток, easy на два шага. Последний шаг ограничивает интервал 30 сутками. Часовой пояс влияет только на отображение.

## 6. Progress и entitlement

```http
GET /v1/practice/today
```
```json
{
  "local_date": "2026-01-15",
  "timezone": "Europe/Moscow",
  "confirmed_voice_seconds": 120,
  "estimated_voice_seconds": 58,
  "goal_voice_seconds": 600,
  "completed_text_turns": 3
}
```
Чётко отделять серверный voiced duration от приблизительного recording-length proxy (estimated_voice_seconds); UI не суммирует proxy как подтверждённую речь без ясной отметки. Text и review — самостоятельная польза, но не речь.

```http
GET /v1/entitlements
```
```json
{
  "status": "pilot",
  "trial_ends_at": null,
  "valid_until": null,
  "features": {"conversation": true, "reviews": true},
  "usage": {"daily_voice_seconds_limit": 1200, "daily_voice_seconds_used": 120}
}
```
Значение quota только пример конфигурации пилота; 600 секунд — цель практики, не обязательно лимит подписки. Status `pilot|trialing|active|expired|none`, сервер определяет capabilities, а не мобильный UI.

## 7. Ошибки

Единый формат на HTTP и terminal turn (`error`):
```json
{
  "error": {
    "code": "UPLOAD_EXPIRED",
    "message": "Audio upload expired.",
    "retryable": false,
    "request_id": "01example",
    "details": {}
  }
}
```
Для turn failed поле `result=null`; status HTTP 200, потому что GET turn успешен. Error status у HTTP запросов:

| HTTP | code | действия |
|---|---|---|
| 400 / 422 | VALIDATION_ERROR, UNSUPPORTED_AUDIO | исправить input |
| 401 | AUTH_REQUIRED / TOKEN_EXPIRED | refresh once, потом sign-in |
| 403 | ENTITLEMENT_REQUIRED / FORBIDDEN / CONSENT_REQUIRED | не retry; предложить доступ или показать условия |
| 404 | NOT_FOUND | ресурс отсутствует/чужой, не раскрывать ownership |
| 409 | IDEMPOTENCY_CONFLICT, TURN_IN_PROGRESS, SESSION_ENDED, STALE_CARD_VERSION, CARD_DISMISSED | сверить state, новый input только осознанно |
| 410 | UPLOAD_EXPIRED | renewed upload до приёма turn |
| 413 | AUDIO_TOO_LARGE | сократить запись |
| 429 | RATE_LIMITED / USAGE_LIMITED | respect Retry-After при transient rate limit; usage limit — сообщение о доступе |
| 503 | SERVICE_BUSY | bounded retries idem; Retry-After |
| 5xx | INTERNAL_ERROR | idem retry с backoff, затем контролируемый error |

В terminal result дополнительные `NO_SPEECH`, `STT_FAILED`, `LLM_FAILED`, `TURN_TIMEOUT`; TTS не вызывает failed, только audio.state. `retryable` — разрешение UI показать повторение обработки, не бесконечно повторять неизменный невалидный запрос. Для чужого ресурса безопасный 404. Ошибки логируются без пользовательского контента.

## Совместимость и проверки

- Добавление необязательного поля — совместимо; удаление/переименование, иная семантика перечисления или обязательное новое поле — breaking. Клиенту нужны fallback неизвестных status/error codes; неизвестное терминальное состояние не скрывает turn, UI предлагает обновление.
- API contract tests из OpenAPI проверяют request/response, unauthorized, stale versions, offline duplicate submits, ownership, 409 conflicts, cancellation race, expiration URL, TTS failure.
- Для KMP общий HTTP fake с этими fixtures позволяет строить UI независимо от GPU. В release pipeline проверять diff OpenAPI, integration tests с fake inference и реальные inference smoke отдельно.
