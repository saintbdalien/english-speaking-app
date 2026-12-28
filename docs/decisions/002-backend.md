# ADR-002: modular monolith и worker inference

Статус: предложено; проверяется на пилоте.

- Один FastAPI backend с границами identity, conversation, review, entitlements, telemetry. KMP-клиент обращается к conversation application service через версионированный HTTP API.
- Длительные вычисления выносятся в workers. Начинаем с одной deployment unit для API + bot adapter (или отдельных процессов) и одного worker; масштабируем отдельно API и GPU worker по нагрузке.
- Не добавляем Kubernetes, Kafka, microservices, отдельные БД на каждый домен или сложные event sourcing-пайплайны до появления нагрузки/operational bottleneck.
- Аудио хранится отдельно от бизнес-таблиц, минимальная retention; удаление пользователя должно затронуть DB, очередь и аудио store.
- AI adapters подменяются без смены HTTP API или мобильного домена. Каждый провайдер проходит benchmark по английской речи, качеству исправлений, p95 latency и стоимости минуты.
- Сервер — источник истины для результата turn, review due date и entitlement; мобильный кэш работает offline для чтения и допускает безопасную повторную отправку с идемпотентностью.
