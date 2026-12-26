# Роли и координация агентов

Это не семь постоянно запущенных LLM. Это устойчивые роли для отдельных Codex-сессий/задач; часть ролей может исполнять один агент последовательно. Только независимые задачи делаем параллельно. Coordinator — единственная точка интеграции и решение конфликтов.

| Роль | Файл | Ownership |
|---|---|---|
| Coordinator | [coordinator.md](coordinator.md) | backlog, ADR, cross-module contracts, review |
| Product | [product.md](product.md) | product docs, experiments, metrics |
| Mobile Core | [mobile-core.md](mobile-core.md) | mobile core, native adapters, build config |
| Mobile UI | [mobile-ui.md](mobile-ui.md) | compose UI, features, state presentation |
| Backend | [backend.md](backend.md) | FastAPI, auth, storage, API and DB contracts |
| AI & Bot | [ai-bot.md](ai-bot.md) | inference adapters, bot, evaluation |
| QA & Release | [qa-release.md](qa-release.md) | checks, test evidence, release, observability |

## Передача задачи
```text
Роль: Mobile Core
Задача: T009
Прочитай AGENTS.md, agents/mobile-core.md, backlog/T009.md.
Проверь зависимости и границы файлов. Работай в отдельной ветке,
не меняй API без согласования. Верни summary, diff, команды тестов, риски.
```

## Граф исполнения

- Старт: Product T001 → time-boxed пилотный протокол; Backend T002 и AI & Bot T003 после определения контракта (T002).
- После backend bootstrap AI-пайплайн, conversation, review, Telegram UX — последовательно по зависимости; Android/iOS spike может идти параллельно, поскольку не зависит от готовой inference.
- KMP Core и UI имеют общий contract, но UI реализует feature screens после core stubs. Shared version catalog и API контракт меняет только назначенный owner.
- QA проверяет каждый этап, не подменяет evidence словами «вроде работает»; Coordinator решает go/no-go.
- Release-agent не жмёт merge и не пушит тег непроверенной сборки. Каждый новый stage сопровождается GitHub PR/release и changelog.

Состояние и истинные зависимости задаёт [manifest](../backlog/manifest.json). Подробности — в каждой карточке.
