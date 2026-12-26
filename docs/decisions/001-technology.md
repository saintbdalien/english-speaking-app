# ADR-001: Kotlin Multiplatform + Compose Multiplatform

Статус: принято для проектирования. Дата: 2026-12-24.

**Контекст:** исходный бриф предлагает Flutter. Владелец проекта запросил Kotlin Multiplatform и общий Compose Multiplatform. Требуются Android/iOS с одним продуктовым поведением, но с нативными API для речи, разрешений и подписки.

**Решение:** общий Kotlin для моделей, use cases, data/repository, state holders и большинства экранов в commonMain. Android и iOS имеют свои entrypoints, platform adapters и интеграцию со сторами. Android использует Compose, iOS — Compose Multiplatform. Не обещаем 100% общего кода: platform UI/UX и lifecycle могут отличаться.

**Компромисс:** меньше дублирования, но нужно поддерживать сборку Kotlin/Native и Xcode, проверять аудио и lifecycle на физических устройствах. Desktop/Web не входят в MVP. Новые targets можно добавить, если будет доказанная потребность.

**Альтернативы:** Flutter остаётся упомянут лишь для истории; два полностью нативных клиента увеличивают объём поддержки.

**Проверка:** spike должен собрать один общий экран и вызов platform adapter на Android и iOS. Версии Kotlin, Compose, Gradle, AGP, SDK и Xcode фиксируются только после рабочего matrix build.

Официальные ссылки: [Compose platform-specifics](https://kotlinlang.org/docs/multiplatform/compose-platform-specifics.html), [expect/actual](https://kotlinlang.org/docs/multiplatform/multiplatform-expect-actual.html), [native entrypoints](https://kotlinlang.org/docs/multiplatform/compose-multiplatform-entry-points.html).
