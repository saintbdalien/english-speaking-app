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

### T003. Локальные адаптеры

Диагностика без аргументов использует `Fake` и печатает `ok`. Для отдельной
среды на macOS arm64 нужны Python 3.12 и uv. Нативные зависимости
изолированы от FastAPI и CI. В каталоге `backend/`:

```bash
export BENCH=/private/tmp/eng-bench-env
mkdir -p "$BENCH"
uv venv --python 3.12 "$BENCH/.venv"
uv pip install --python "$BENCH/.venv/bin/python" --extra-index-url https://abetlen.github.io/llama-cpp-python/whl/metal -r requirements-local.txt
curl -fL https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.en.bin -o "$BENCH/whisper-base.en.bin"
curl -fL https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_0.gguf -o "$BENCH/qwen2.5-0.5b-instruct-q4_0.gguf"
shasum -a 256 "$BENCH"/*.gguf "$BENCH"/*.bin
```

Сверьте SHA-256 с LFS в карточках файлов
[Whisper base.en, MIT](https://huggingface.co/ggerganov/whisper.cpp/blob/main/ggml-base.en.bin)
и [Qwen 2.5 0.5B Instruct Q4_0, Apache 2.0](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/blob/main/qwen2.5-0.5b-instruct-q4_0.gguf).
Для синтеза используется [eSpeak NG](https://github.com/espeak-ng/espeak-ng)
(GPL-3.0). Локальный smoke c синтетическим текстом:
`uv run --locked python -m english_app.worker "$BENCH"`.
В ограниченной среде macOS инициализация llama_context может завершиться
ошибкой. Проверка структуры JSON и вхождения исходного фрагмента не
гарантирует педагогическую точность. Профиль предназначен для эксперимента.

В worker выберите `english_app.worker.local_pipeline(env_dir)` или передайте
три реализации в `english_app.inference.Pipeline`. Метод
`await pipeline.run(text="Hello", request_tts=False)` обходит STT.
Для голоса передайте `audio=wav_bytes` (PCM16 mono 16 kHz, до 60 секунд,
до 10 MB) после проверки согласия и владения. `inspect_audio` возвращает
длину записи. Проверка цифровой тишины не измеряет время активной речи.
Этапы `transcribe`, `respond` и `synthesize` доступны отдельно
для контрольных точек worker. При таком вызове внешний worker отвечает
за общий дедлайн и проверку отмены между этапами.

На весь `run` выделено 15 секунд. Временная ошибка `Transient` или таймаут
этапа разрешает до двух повторов с jitter в пределах общего срока.
Невалидный ответ модели допускает один повтор. Ошибка синтеза или истечение
его лимита (2 секунды) сохраняет ответ и даёт `audio=None`.
Для отмены используйте `Task.cancel()`. Локальные адаптеры загружают модели
в дочерних процессах на каждом этапе, при отмене worker завершает процесс.
Холодный старт может превысить бюджет. Входные данные передаются через
анонимные каналы, без записи в файлы и командную строку.

[Методика и результаты сравнения моделей](../docs/decisions/004-inference.md). Проверка расчётов без моделей — `python -m unittest discover -s benchmark`.
