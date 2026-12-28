# Backend English Speaking App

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
docker compose down
```

Контрактные и runtime-проверки T004 описаны ниже.

## Контракт и worker

`uv run --locked python contract.py > openapi.json` обновляет снимок для
ревью API с мобильной командой по таблице и 15 JSON-примерам из
[спецификации](../docs/architecture/api-contract.md). Проверяйте diff и тест
снимка после изменения документа, включая порядок примеров. Метка
`x-implemented: false` обозначает будущие операции. Схемы работающих операций генерируются из HTTP DTO. Runtime `/openapi.json` показывает загруженные маршруты. В экспортном снимке добавлены будущие операции для сверки с клиентом.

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

## T004. Сквозная проверка API и worker

PostgreSQL 16, Python 3.12. Из `backend/` выполните `uv sync --locked` и
`docker compose up -d --wait db`. В каждом терминале задайте переменные окружения.
Для примера используется локальная одноразовая БД из compose.

```bash
export DATABASE_URL=postgresql://postgres@127.0.0.1:55432/english_test
export MEDIA_ORIGIN=https://localhost:8443
export POLICY_VERSION=pilot-1
export DAILY_LIMIT=100
```

По умолчанию тесты применяют и откатывают обе миграции на **пустой** БД.
Для HTTP + PostgreSQL + реального STT → LLM → TTS дополнительно задайте
`LOCAL_MODEL_ENV` (абсолютный путь к подготовленной в T003 среде с моделями)
и `LICENSED_SAMPLE_WAV` (путь к разрешённому тестовому WAV PCM16).
Для unit и fake integration эти две переменные не нужны.

```bash
TEST_DATABASE_URL="$DATABASE_URL" uv run --locked python -m pytest -q
uv run --locked ruff check src tests benchmark contract.py
uv run --locked ruff format --check src tests benchmark contract.py
uv run --locked python contract.py > openapi.json
```

Для отдельного стенда примените обе миграции один раз в чистой базе.

```bash
for migration in migrations/001_jobs.up.sql migrations/002_conversation.up.sql
do
  docker compose exec -T db psql -U postgres -d english_test -1 -v ON_ERROR_STOP=1 < "$migration" || exit 1
done
uv run --locked python -m english_app.provision Europe/Moscow
uv run --locked uvicorn english_app.main:factory --factory --host 127.0.0.1 --no-access-log
```

Проверьте личность вне приложения. Оператор вводит в скрытом приглашении
заранее выданный доверенной системой случайный bearer token (32 байта энтропии,
URL-safe base64). В БД попадает только SHA-256, TTL доступа один час. Часовой пояс
проверяется по IANA и PostgreSQL. Для staging используйте одноразовую учётную
запись. Выбор провайдера и ротация refresh token относятся к отдельной задаче.

Проксируйте оба маршрута `/v1/` и `/media/` через HTTPS с доверенным
сертификатом. Задайте адрес сервиса медиа без пути и завершающего слеша.
**Отключите access logs в Uvicorn, на прокси и в трассировке**. В URL медиа
находится временный MAC. Также запретите логирование заголовков, тел и SQL
параметров и ограничьте размер запроса (1 920 044 байта для PUT и 16 КБ JSON)
и частоту по IP на прокси. Запустите отдельный worker с теми же настройками:

```bash
uv run --locked python -m english_app.queue "$LOCAL_MODEL_ENV"
```

`GET /v1/consents/current` показывает версию pilot-1, это техническая заглушка
до согласования текста. После явного согласия отправьте receipt, создайте
сессию, запросите upload, PUT без bearer на полученный адрес, отправьте turn
и опрашивайте `Location` до terminal status. Примеры полей есть в
[контракте](../docs/architecture/api-contract.md). Проверяйте право на запись и
согласие до любых операций с реальными записями. Оценка качества Qwen в T003
оставляет открытым выбор модели для пилота. Срез сохраняет исправления с
`card_id=null`, создание карточек и SRS входят в T005.

Для рестарта хранятся вход, STT transcript и проверенный ответ LLM по этапам.
Worker выдаёт lease на 30 с, бюджет одного прогона до 20 с. После истечения
lease другой worker может продолжить с сохранённого этапа. Четвёртый захват
переводит turn в failed. Отмена и отзыв согласия блокируют дальнейшую фиксацию.
Голосовые и текстовые turns резервируют дневной лимит при приёме под блокировкой
аккаунта. Локальная дата для прогресса вычисляется на сервере. Энергетический
порог по окнам 20 мс отсекает паузы, но может учитывать фоновый шум. Вся оценка
помечена estimated, подтверждённое время речи равно нулю.

В пилотном стенде PostgreSQL временно хранит аудио в bytea. Макет хранит
до десяти активных незавершённых загрузок на аккаунт. Ссылка подписана на
операцию, владельца, объект и срок 5 минут. Через час с выдачи upload
недоступен, после STT исходник удаляется. Playback живёт до 24 ч. Worker очищает
просроченные bytes, отзыв удаляет аудио и отменяет открытые задания, DELETE
/v1/me каскадно удаляет аккаунт, транскрипты, исправления, jobs, receipts и
медиа. До допуска реальных пользователей нужны private object storage и
отдельная политика retention истории, резервных копий и журналов PostgreSQL.

Откат 002 удалит все беседы и связанные задания. Остановите API и worker,
сделайте защищённый backup, проверьте восстановление, примените
`migrations/002_conversation.down.sql` одной транзакцией с ON_ERROR_STOP=1
и только затем возвращайте предыдущий код. 001 откатывайте отдельно.
