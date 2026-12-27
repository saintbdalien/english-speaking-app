# Backend T002

Python 3.12, uv, Docker Compose v2. Команды запускаются в `backend/`.
Используйте одноразовую БД. Локальный compose работает с trust на loopback и
временным хранилищем в памяти. Остановка контейнера удаляет данные.

```bash
uv sync --locked
docker compose up -d --wait db
export DATABASE_URL=postgresql://postgres@127.0.0.1:55432/english_test
export TEST_DATABASE_URL="$DATABASE_URL"
uv run --locked ruff check src tests contract.py
uv run --locked ruff format --check src tests contract.py
uv run --locked python -m pytest -q
docker compose exec -T db psql -U postgres -d english_test -1 -v ON_ERROR_STOP=1 < migrations/001_jobs.up.sql
uv run --locked uvicorn english_app.main:factory --factory --no-access-log
```

В другом терминале проверьте `curl -fsS localhost:8000/health` (процесс)
и `curl -fsS localhost:8000/ready` (доступ к таблице jobs, 503 до миграции).
Для локального запуска нужен PostgreSQL URL с хостом и именем БД.
Секреты передавайте только через окружение. При остановленном API:

```bash
docker compose exec -T db psql -U postgres -d english_test -1 -v ON_ERROR_STOP=1 < migrations/001_jobs.down.sql
docker compose down
```

Rollback 001 удаляет очередь. Перед откатом вне временной БД остановите
постановку задач, дождитесь обработки и сохраните резервную копию.
Интеграционный тест требует пустую БД без jobs, сам применяет и откатывает
001. Без TEST_DATABASE_URL тест пропускается. CI запускает его обязательно.
Связь jobs.turn_id с таблицей turns требует следующей миграции в T004.

## Контракт и worker

`uv run --locked python contract.py > openapi.json` обновляет снимок для
ревью API с мобильной командой по таблице и 15 JSON-примерам из
[спецификации](../docs/architecture/api-contract.md). Проверяйте diff и тест
снимка после изменения документа, включая порядок примеров. Метка
`x-implemented: false` обозначает будущие операции. Для submit turn
и конверта ошибок есть типизированные схемы. Остальные DTO пока описаны
примерами или только статусами. Runtime `/openapi.json` отражает работающие
пробы. Мобильная команда сверила 23 операции MVP и примеры для моков T010. Схемы авторизации и ответов сессии и реплики требуют уточнения при реализации.

`uv run --locked python -m english_app.worker` запускает отдельную
диагностику STT → dialogue → TTS на заглушках с синтетическим входом.
Потребитель очереди и сохранение результатов входят в T004.
