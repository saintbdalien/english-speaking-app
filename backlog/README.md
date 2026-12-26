# Backlog — задачи реализации

Все задачи реализации пока `todo`. Документационный baseline завершён отдельно. `manifest.json` — машиночитаемый граф, карточки — scope и acceptance. Статусы: todo, in_progress, review, done, blocked. Только Coordinator переводит done с evidence.

## Порядок работы

- Стартовые независимые задачи: T001 (продукт), T002 (backend bootstrap), T009 (KMP spike; не развивать продуктовый UI до решения пилота без согласования).
- После T002 — T003 → T004 → T005 → T006 → T007 → T008. Это критическая цепочка пилота.
- T009 → T010 → T011/T012 могут идти параллельно при зафиксированных контрактах и ограниченном scope. T013/T014 — будущий мобильный vertical slice. Alpha release T016 зависит и от результатов пилота.
- После mobile MVP — billing, closed beta, public launch с отдельным одобрением.

| ID | Задача | Агент | Зависимости | Target |
|---|---|---|---|---|
| [T001](T001.md) | Зафиксировать пилотный протокол | product | — | v0.1.0-bot.1 |
| [T002](T002.md) | Bootstrap FastAPI и контракт | backend | — | v0.1.0-bot.1 |
| [T003](T003.md) | Benchmark и AI ports | ai-bot | T002 | v0.1.0-bot.1 |
| [T004](T004.md) | Conversation vertical slice | backend | T002, T003 | v0.1.0-bot.1 |
| [T005](T005.md) | Review cards и SRS | backend | T004 | v0.1.0-bot.1 |
| [T006](T006.md) | Telegram pilot vertical slice | ai-bot | T001, T004, T005 | v0.1.0-bot.1 |
| [T007](T007.md) | Pilot readiness gate | qa-release | T006 | v0.1.0-bot.1 |
| [T008](T008.md) | Пилот 10 пользователей и D7 | product | T007 | v0.1.0 |
| [T009](T009.md) | KMP bootstrap и platform spike | mobile-core | — | v0.2.0-alpha.1 |
| [T010](T010.md) | Общие Kotlin contracts и data foundations | mobile-core | T002, T009 | v0.2.0-alpha.1 |
| [T011](T011.md) | Audio platform adapters | mobile-core | T009, T010 | v0.2.0-alpha.1 |
| [T012](T012.md) | Compose shell и общая design system | mobile-ui | T010 | v0.2.0-alpha.1 |
| [T013](T013.md) | Conversation feature end-to-end | mobile-ui | T004, T011, T012 | v0.2.0-alpha.1 |
| [T014](T014.md) | Review feature | mobile-ui | T005, T012 | v0.2.0 |
| [T015](T015.md) | Auth, offline recovery и lifecycle hardening | mobile-core | T010, T013, T014 | v0.2.0 |
| [T016](T016.md) | Alpha gate и release | qa-release | T013, T008 | v0.2.0-alpha.1 |
| [T017](T017.md) | Mobile MVP hardening gate | qa-release | T015, T016 | v0.2.0 |
| [T018](T018.md) | Entitlements, trial и billing contract | backend | T008, T017 | v0.3.0-beta.1 |
| [T019](T019.md) | Subscription UI и iOS/Android billing integration | mobile-ui | T018, T017 | v0.3.0-beta.1 |
| [T020](T020.md) | Closed beta и operational readiness | qa-release | T019, T017 | v0.3.0-beta.1 |
| [T021](T021.md) | Go/no-go public launch | product | T020 | v1.0.0 |
| [T022](T022.md) | Публичный 1.0 release | qa-release | T021 | v1.0.0 |

## Definition of done

1. Acceptance criteria карточки закрыты доказательствами, documented limitations.
2. Обязательные tests/CI green. Непроверенные блокирующие сценарии — не done.
3. Код и контракты reviewed, docs updated, Git PR accepted/merged.
4. Coordinator обновил manifest и changelog; release при выполнении stage gates.
5. Если задача не предварена утверждённым спринтом/ресурсами владельца, идём небольшими срезами без самовольных публикаций и реальных платежей.
