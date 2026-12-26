# ADR-003: Git-first release pipeline

Статус: предложено.

Monorepo хранит mobile, backend, docs, инфраструктуру и release metadata, потому что мобильный клиент тесно зависит от API contract, а команда/продукт на старте малы. Версии API отделены от версий продукта.

Каждая задача фиксируется коммитом и PR; каждый принятый продуктовый инкремент — GitHub release с SemVer тегом. Main всегда проходит CI. Только один release-agent создаёт теги, release version и changelog. Не переписываем теги. Сначала публикуем baseline v0.0.1 (документация), далее бот и мобильные версии. Не публикуем бинарники или deployment без пройденных проверок.

Временные ветки, credentials, ASR raw transcripts, production DB, build cache не коммитятся. Публичность репозитория решает владелец; рекомендуем private на старте.
