# Разработка, GitHub и релизы

## Первый выпуск для Android

Пользователи получают Android-сборку через **RuStore**. Техническая альфа [T016](../backlog/T016.md) может остаться внутри команды. Разработка iOS и её CI приостановлены. Google Play и App Store отложены. Общее ядро Kotlin Multiplatform и интерфейс Compose Multiplatform сохраняем.

Каждую принятую версию фиксируем Git-тегом и GitHub Release. Публикация подписанной сборки в RuStore требует отдельного решения владельца. Для [T015](../backlog/T015.md) владелец выбрал собственный логин и пароль без обязательного телефона и SMS. Базовое восстановление доступа — резервные коды. Почта и российские сервисы идентификации возможны позднее.

## Версии продукта (план, не обещание сроков)

| Версия | Условие релиза |
|---|---|
| v0.0.1 | Архитектурная документация, утверждённые границы и backlog |
| v0.2.0-alpha.1 | Внутренняя Android-сборка, общий UI на Compose Multiplatform, голос и текст проверены на staging |
| v0.2.0 | Android MVP для RuStore, повторение, авторизация, кэш, ошибки и разрешения; мобильный пилот и D7 измерены |
| v0.3.0-beta.1 | Закрытая Android-бета, наблюдаемость, entitlement/trial в sandbox, D7 baseline |
| v1.0.0 | Публичный выпуск Android в RuStore после одобрения владельца, проверок безопасности, требований магазина, экономики и удержания |

Новая рабочая версия каждого реализованного инкремента — отдельный тег (можно использовать patch или pre-release для промежуточного состояния). Экспериментальные ветки/промежуточные коммиты отправляются в GitHub через PR, но не обязаны становиться публичным релизом. Приватный репозиторий не равен приватности опубликованного мобильного приложения.

## Когда Евгений пересоздаст репозиторий

1. Создать **пустой private repository** (не добавлять README/license/.gitignore при создании).
2. Предоставить URL формата `https://github.com/<owner>/<repo>.git` или SSH URL и авторизованный доступ в локальном Codex/CLI. Не передавать токен/пароль в чат.
3. Если получен git bundle из этой поставки, распаковать/клонировать:

```bash
git clone -b main english-speaking-app-v0.0.1.bundle english-speaking-app
cd english-speaking-app
git tag --list
git remote -v
git remote remove origin             # origin пока указывает на локальный bundle
git remote add origin https://github.com/<owner>/<repo>.git
python3 scripts/check_plan.py
git push -u origin main
git push origin v0.0.1
```

Если используешь уже существующий checkout текущего проекта, не клонируй повторно — только добавь новый origin после проверки `git remote -v`. Если remote существует и непустой, сначала согласовать историю; не force push.

4. На GitHub проверить Actions, настроить protection/rules для main: PR, required checks, запрет force push, review (если план и настройки GitHub позволяют). Для исключения self-approval у соло-разработчика — независимый review агентом и ручной merge координатором; защитные правила учитывать фактически доступные опции.
5. Настроить CI secrets только при необходимости и только через GitHub Secrets/окружения. Production credentials и signing keys никогда не входят в репозиторий.
6. Release workflow при push тега v* проверяет план и публикует GitHub Release. Сначала это документационный release. Application builds, test matrix, артефакты и подпись добавляются после bootstrap.

## Цикл задач

```bash
git switch main
git pull --ff-only
git switch -c task/T009-mobile-bootstrap
# реализация и тесты
git add <файлы>
git commit -m "feat(T009): bootstrap KMP application"
git push -u origin task/T009-mobile-bootstrap
```

Каждая задача — один логически связный PR. Review: контракт, ошибки, тесты, security, UX. Не менять main напрямую после начального bootstrap.

## Цикл выпуска

Координатор проверяет merged PR, критерии этапа, changelog, migration, API compatibility, результаты test matrix. Для приложения — сборка Android, backend unit/integration, E2E smoke; для документации — check_plan.py. Обновляет VERSION/CHANGELOG в PR, после merge на чистом main:

```bash
git switch main
git pull --ff-only
python3 scripts/check_plan.py
# обязательные проверки соответствующего этапа
git tag -a v0.2.0-alpha.1 -m "KMP mobile alpha"
git push origin v0.2.0-alpha.1
```

Тег должен совпадать с VERSION, создаваться из проверенного коммита main; если не прошёл CI, исправление получает новый тег. Не ретегировать опубликованные версии.

CI на baseline проверяет структуру файлов и DAG, не выдаёт это за сборку приложения. В T002 и T009 CI расширяется обязательными backend/mobile checks до первых функциональных релизов. При первом GitHub push проверить, что Actions действительно разрешены и Release появился; в текущей среде новый remote ещё не задан.
