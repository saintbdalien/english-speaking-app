# Mobile — T009, T010

Минимальный экран Compose из `:composeApp` показывает заголовок и имя ОС.
`:core:platform` читает версию Android или имя системы через UIKit. Хосты
только открывают экран. Для стартового экрана сервер не требуется.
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

Используйте тестовый эмулятор или устройство API 24+. Общие тесты
проверяют получение имени платформы и текст при пустом значении.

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
входа. Bootstrap-экран работает автономно. Маршрут `GET /v1/practice/today`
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

## Smoke

Откройте обе сборки без сети. Проверьте заголовок English Speaking и
строку Ready on Android с версией либо Ready on iOS. Поверните устройство,
увеличьте системный шрифт и проверьте доступность обеих строк через
TalkBack или VoiceOver. Зафиксируйте устройство, версию ОС, результат
и снимок экрана в PR. Сборка CI сама по себе проверяет только тесты
и компиляцию.

[Архитектура](../docs/architecture/mobile-kmp.md) · [Kotlin contracts](../docs/architecture/class-contracts.md) · [API](../docs/architecture/api-contract.md)
