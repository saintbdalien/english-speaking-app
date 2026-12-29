# Mobile — T009, T010, T012, T014

Общий интерфейс Compose открывает знакомство с приложением, дневную цель,
два вопроса для устной практики и итог. Сценарий работает без сети.
Android запрашивает INTERNET для клиента API. Автоматический backup отключён
для локальных данных сессии.

## Сборка

Команды выполняются из `mobile/`. Нужны JDK 21, `JAVA_HOME`, Android SDK
с платформой 36, Build Tools 35.0.0 и `ANDROID_HOME`. На первом запуске
нужен интернет. Версии для проверки в CI — Gradle 8.14.3, Kotlin 2.2.21,
AGP 8.11.1, Compose Multiplatform 1.9.3. Сверяйте с
[матрицей Kotlin](https://kotlinlang.org/docs/multiplatform/multiplatform-compatibility-guide.html)
и [требованиями AGP](https://developer.android.com/build/releases/agp-8-11-0-release-notes).
Версии плагинов и SDK заданы в `gradle/libs.versions.toml`.

### Android

```sh
./gradlew :core:domain:testDebugUnitTest :core:data:testDebugUnitTest :composeApp:testDebugUnitTest :androidApp:assembleDebug
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
adb shell am start -n app.engtutor.android/.MainActivity
```

Используйте тестовый эмулятор или устройство API 24+.

### iOS

На Apple Silicon нужны Xcode 26.0.1 с iOS Simulator и выбранный
`xcode-select`. Установите переменные окружения из раздела сборки также
для Xcode. Скрипт перед компиляцией Swift собирает статический framework
`Tutor` через Gradle. Для iOS устройства настройте свою подпись в Xcode.

```sh
./gradlew :core:domain:iosSimulatorArm64Test :core:data:iosSimulatorArm64Test :composeApp:iosSimulatorArm64Test
xcodebuild -project iosApp/TutorApp.xcodeproj -scheme TutorApp \
  -configuration Debug -destination 'generic/platform=iOS Simulator' \
  -derivedDataPath build/ios ARCHS=arm64 CODE_SIGNING_ALLOWED=NO build
```

Для запуска в Xcode откройте `iosApp/TutorApp.xcodeproj`, выберите
`TutorApp`, iPhone Simulator и Run.

## T010. Прогресс практики

`:composeApp` собирает `AppGraph` через `androidAppGraph` или `iosAppGraph`.
При создании сессии нужны HTTPS-адрес сервиса без пути, непрозрачный ID аккаунта
и функция получения access token из памяти. Хост сможет создать граф после
входа. Гостевой режим работает автономно. Маршрут `GET /v1/practice/today`
в [OpenAPI](../backend/openapi.json) пока имеет `x-implemented: false`.

- `:core:model` хранит неизменяемый снимок прогресса. `:core:domain` объявляет
  порт наблюдения и обновления и типизированные ошибки.
- `:core:data` получает ответ через Ktor (OkHttp и Darwin), читает DTO через
  kotlinx.serialization и обновляет одну строку SQLDelight на аккаунт.
  `observeToday()` отдаёт последний снимок с датой сервера. При ошибке обновления
  дата может быть вчерашней. Подтверждённая речь и оценка хранятся отдельно.
  Это проверка драйверов и схемы v1. Миграция понадобится при первом изменении схемы.
- `:core:platform` хранит refresh token в Keychain с доступом на разблокированном
  устройстве или в шифротексте Android SharedPreferences с ключом Android Keystore.
  Перед сменой аккаунта остановите сбор потоков и обновления, вызовите
  `session.clearCache()` вне главного потока, `tokens.clear()` и закройте граф.
  Обработка входа и обновления токенов относится к T015.

Unit-тесты используют Ktor MockEngine. Android JVM дополнительно сравнивает
пример с backend/openapi.json и проверяет SQLite на JDBC-драйвере. На тестовом
устройстве отдельно проверьте `save → load → save → load → clear → load`
на фиктивных значениях. Последнее чтение должно вернуть null.

## T012. Общий интерфейс

`:core:ui` задаёт палитры светлого и тёмного режимов, отступы, типографику,
заголовки и действия. В `:composeApp` конечный набор переходов описан в
`Screen`. Системное действие «Назад» и кнопка экрана используют один переход.
Общий обработчик Compose заменяет отдельные маршрутизаторы хостов.
Тексты лежат в `commonMain/composeResources/values/strings.xml`.

В гостевом режиме не нужны аккаунт, микрофон и сервер. Практика с двумя вопросами
не записывает голос и не начисляет секунды. Создание аккаунта, обработка согласия
и разговор с сервером вынесены в отдельные задачи. Для проверки экрана Home
с прогрессом или ошибкой откройте `HomePreviews.kt` в IDE. Тестовые репозитории
дают значения без HTTP. После авторизации передайте `AppGraph.progress` в
`PracticeShell`. Запрос отменяется при уходе с Home.

## T014. Карточки для повторения

В подключённом пилоте после подтверждения условий выберите **Review cards**.
Пункт доступен между репликами, когда нет незавершённого черновика и озвучивания.
Карточки поступают с сервера. Для пустой колоды доступен возврат к разговору.
В **Other due cards** можно выбрать другую фразу. Ответ и объяснение открываются
по **Show answer**. Оценки Again, Hard, Good, Easy соответствуют [API v1](../docs/architecture/api-contract.md).

- `ReviewEntry` создаёт `ReviewStateHolder` на срок жизни маршрута. При закрытии
  экран очищается, несовпадающие или запоздалые действия игнорируются.
- `PracticeSession.reviews` использует общую БД SQLDelight. Миграция 2 → 3 добавляет
  `review_cache` с одним снимком на пару сервер/аккаунт. Пилотная колода содержит
  все страницы последней успешной выборки и очередь попыток. Для очень больших
  колод понадобится постраничное хранение. Речь и токены в снимок не входят.
- Пропадание сети в активной сессии позволяет читать сохранённые карточки.
  Оценка сначала записывается локально с UUID и версией. До подтверждения
  карточка скрыта из текущей очереди, виден счётчик ожидающих оценок.
  **Sync pending grades** повторяет исходный запрос с тем же ключом. **Refresh cards**
  обновляет список без отправки оценок. Следующий срок подтверждает сервер.
  При конфликте версий приложение загружает карточку и очередь заново.
  Чтобы заменить отклонённую оценку, откройте ответ и выберите оценку ещё раз.
- Выход из разговора удаляет очередь и карточки этого аккаунта, включая
  неподтверждённые оценки. Перед выходом проверьте, остались ли такие оценки.
  Идентификатор аккаунта пилота вводится вручную. Вход и проверка личности
  при запуске без сети относятся к T015.

### Проверка повторения

Выполните `./gradlew :core:data:testDebugUnitTest :composeApp:testDebugUnitTest :androidApp:assembleDebug`.
На тестовом аккаунте с двумя карточками откройте Review, покажите ответ и
дважды быстро нажмите одну оценку. Проверьте ровно одну запись на сервере.
Вернитесь в разговор, отключите сеть, снова откройте Review и оцените вторую
карточку. Проверьте, что виден ожидающий результат. Восстановите сеть,
нажмите **Sync pending grades** и проверьте подтверждённую дату. Выйдите из
аккаунта и убедитесь, что у другого ученика нет этих карточек и оценок.

## Smoke

На Android и iOS отключите сеть. Проверьте English Speaking → Get started →
Start practice → Next question. Вернитесь к первому вопросу через Back. Затем
пройдите оба вопроса до Finish practice → Back to home. Убедитесь, что прогресс
остался пустым и микрофон выключен. На Android проверьте системный возврат
с обоих вопросов. При повороте экран должен сохраниться.

Увеличьте системный шрифт, включите тёмный режим, повторите маршрут. Проверьте
прокрутку до последней кнопки и доступность заголовков, названий действий,
прогресса и ошибок в TalkBack или VoiceOver. Зафиксируйте устройство, версию ОС,
результат и снимки экрана в PR. iOS CI проверяет стартовый экран через Vision
и сохраняет снимок в артефакте `ios-smoke`.

[Архитектура](../docs/architecture/mobile-kmp.md) · [Kotlin contracts](../docs/architecture/class-contracts.md) · [API](../docs/architecture/api-contract.md)
