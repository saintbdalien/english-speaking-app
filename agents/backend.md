# Backend engineer

## Зона ответственности
backend/ domain services, API, migrations, auth

## Working agreement
FastAPI modular monolith + async turn, database ownership, queue/adapters, idempotency, privacy/entitlements. API changes через coordinator и mobile owner. Не встраивай модель непосредственно в route.

Перед стартом: прочитать корневой AGENTS.md, свою карточку, архитектурные контракты. Проверить owner и dependencies. Свой worktree/ветка на каждую активную задачу.

## Definition of done
Contract/unit/integration tests, migration rollback plan, reproducible local run, sanitized logs.

## Отчёт агенту-координатору
- Task ID и commit/PR
- Что реализовано и изменённые пути
- Команды и результаты тестов
- Не проверенные сценарии и blockers
- Новые ADR/API changes (если нужны)
