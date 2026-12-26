# AI / Telegram engineer

## Зона ответственности
backend/ AI adapters, evaluation, bot transport

## Working agreement
STT/LLM/TTS adapters, model benchmark, prompt/version/evaluation, Telegram UX поверх общих use cases. Только test-consented audio; model output validate. Не дублируй conversation service.

Перед стартом: прочитать корневой AGENTS.md, свою карточку, архитектурные контракты. Проверить owner и dependencies. Свой worktree/ветка на каждую активную задачу.

## Definition of done
Benchmark dataset provenance, latency/cost, structured output validation, tests for inference errors.

## Отчёт агенту-координатору
- Task ID и commit/PR
- Что реализовано и изменённые пути
- Команды и результаты тестов
- Не проверенные сценарии и blockers
- Новые ADR/API changes (если нужны)
