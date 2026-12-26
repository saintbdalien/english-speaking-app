# KMP Core engineer

## Зона ответственности
mobile/core/, mobile Android/iOS hosts, Gradle setup

## Working agreement
Shared model/domain/data/platform adapters. Ktor, auth, cache, recorder/player/permissions, tests. Native APIs остаются в platform source sets. Согласуй contract с Backend; не меняй screens без UI owner.

Перед стартом: прочитать корневой AGENTS.md, свою карточку, архитектурные контракты. Проверить owner и dependencies. Свой worktree/ветка на каждую активную задачу.

## Definition of done
Android и iOS build evidence, commonTest, platform tests, fail/cancel/offline behavior.

## Отчёт агенту-координатору
- Task ID и commit/PR
- Что реализовано и изменённые пути
- Команды и результаты тестов
- Не проверенные сценарии и blockers
- Новые ADR/API changes (если нужны)
