# English Speaking App

**Рабочее название.** Приложение для ежедневной разговорной практики: 10 минут речи, диалог с ИИ, короткая обратная связь, повторение собственных ошибок.

Текущая версия: **v0.0.1 — architecture baseline**. Baseline v0.0.1 был документационным. Сейчас реализованы FastAPI bootstrap, AI ports и KMP foundation; рабочий мобильный диалог ещё в разработке.

В ветке `task/T024-universal-ondevice` готовится бесплатная Android-сборка без входа, подписки и backend: Qwen и Whisper работают на телефоне после однократной загрузки моделей, ответ озвучивает локальный Android TTS. Производительность и качество требуют проверки на Android-устройствах с 4–6 ГБ RAM; это пока не публичный релиз.

Первый релиз — только **Android через RuStore**. Техническую альфу проверяем внутри команды. Разработка и CI для iOS приостановлены, Google Play и App Store отложены. Общие модули KMP и Compose Multiplatform сохраняем. Бесплатная версия работает без входа и платежей. См. [план выпуска](docs/releases.md).

## Как читать проект

1. [Исходный бриф](docs/product/source-brief.md) — сохранён без правок; Flutter в исходнике заменён архитектурным решением [ADR-001](docs/decisions/001-technology.md).
2. [Продукт и критерии успеха](docs/product/) — пользователь, мобильный пилот, MVP, сценарии и метрики.
3. [Архитектура KMP](docs/architecture/mobile-kmp.md) и [контракты Kotlin](docs/architecture/class-contracts.md).
4. [Бэкенд](docs/architecture/backend.md) и [API v1](docs/architecture/api-contract.md).
5. [Контроль качества](docs/quality/).
6. [План задач](backlog/README.md) и [роли агентов](agents/README.md).
7. [Релизы и GitHub](docs/releases.md), [правила для Codex-агентов](AGENTS.md).

## Стек и границы

| Слой | Решение |
|---|---|
| Мобильный клиент | Kotlin Multiplatform, Compose Multiplatform (Android), Ktor Client, coroutines/Flow |
| Локальное хранение | SQLDelight как кандидат; подтвердить на spike |
| Платформенные функции | Native Android: запись/воспроизведение, пермишены, secure storage, billing |
| API | Python/FastAPI, версионированный REST + async turn, опциональный SSE |
| Состояние | PostgreSQL, хранилище аудио, фоновые worker-процессы |
| Speech-to-text | faster-whisper на своём GPU как кандидат |
| Dialogue/corrections | Qwen или DeepSeek через сменный adapter |
| Text-to-speech | Kokoro или Piper через сменный adapter |
| Валидация | Закрытый Android-пилот на 10 тестировщиках |
| Цена | Гипотеза $8/месяц, 3 дня trial; платформенные правила и экономика проверяются до запуска платежей |

```mermaid
flowchart LR
    C["Android / shared KMP UI"] --> B["FastAPI / conversation service"]
    B --> D["Postgres + audio store"]
    B --> E["Background turn worker"]
    E --> F["STT adapter"]
    E --> G["LLM adapter"]
    E --> H["TTS adapter"]
    C --> I["Local cache / pending actions"]
```

Домен и UI клиенты используют общие Kotlin-модули. В серверном сценарии inference остаётся на backend; бесплатная Android-сборка проверяет локальные Qwen и Whisper через платформенные адаптеры. Платформенные адаптеры Android отделены от общего кода.

## Приступить к разработке

```bash
python3 scripts/check_plan.py
```

Сначала открыть `backlog/T001.md`, `backlog/T002.md` и `backlog/T009.md`, после выполнения их критериев брать только задачи с закрытыми зависимостями. Одна задача — одна ветка и один PR, без одновременного изменения общих контрактов. Базовые модули ещё не сгенерированы: Gradle wrapper, FastAPI окружение и тесты появятся в задачах bootstrap.
