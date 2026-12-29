# Changelog

## Unreleased
- T011: Android/iOS audio adapters с разрешением, отменой, временными WAV и playback; платформенные тесты и CI прошли.
- T005: карточки из исправлений, дедупликация, due/review/dismiss API и серверное расписание; 57 тестов прошли.
- T012: общий Compose shell, тема, адаптивные состояния и локализованные строки; Android emulator и iOS simulator smoke прошли.
- T004: FastAPI разговоры с consent, приватной загрузкой WAV, durable worker, результатом и прогрессом; 40 тестов и локальный реальный голосовой smoke прошли.
- T003: STT/LLM/TTS ports, детерминированные fake adapters, offline benchmark и локальная сквозная проверка. Модель коррекции для пилота требует доработки; 30 backend и 4 benchmark теста прошли.
- T010: модели, доменные контракты, Ktor и SQLDelight для прогресса, защищённое хранение токенов на Android/iOS. Обе платформы собраны в CI, 12 тестов прошли.
- [T002](backlog/T002.md) — FastAPI, PostgreSQL jobs, миграция 001, отдельный worker и проект OpenAPI. В [CI](https://github.com/saintbdalien/english-speaking-app/actions/runs/51954807752) прошли 8 тестов. При сверке с мобильной командой согласованы пути и коды успеха 23 операций для прототипа. Схемы сессий и авторизации предстоит дополнить перед интеграцией.
- [T009](backlog/T009.md) — общий экран Compose Multiplatform, адаптеры Android/iOS и нативные хосты. Пройдены [сборки и общие тесты](https://github.com/saintbdalien/english-speaking-app/actions/runs/51955552682). На Android 16 AVD и iPhone Simulator подтверждены запуск и название платформы. Команды приведены в [mobile/README.md](mobile/README.md).

## v0.0.1 — 2026-12-24
- Исходные требования, продуктовые сценарии и этапы валидации.
- Модульная KMP/Compose и Python/FastAPI архитектура, начальные контракты.
- Роли агентов, DAG задач, QA, правила GitHub и проверка структуры проекта.
- Приложение, модели и деплой пока не реализованы.
