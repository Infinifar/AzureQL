# AzureQL Android 开发约定

Kotlin + Jetpack Compose + Material 3 重构版青龙面板客户端。

## 1. Project Specifications
- **Minimum SDK:** 31 (Android 12)
- **Target / Compile SDK:** 37，以 `app/build.gradle.kts` 为准
- **Language:** Kotlin，版本见 `gradle/libs.versions.toml`
- **Build System:** Gradle Kotlin DSL + version catalog

## 2. Architecture & Design Patterns
- **Presentation Layer:** Jetpack Compose + ViewModel + StateFlow/SharedFlow
- **Domain Layer:** UseCases (纯 Kotlin, 无 Android 依赖)
- **Data Layer:** Repository Pattern (Retrofit + DataStore + Room)
- **Dependency Injection:** Hilt

## 3. Asynchronous Programming
- Kotlin Coroutines + Flow 独占
- 注入 Dispatchers, 不硬编码 Dispatchers.IO

## 4. UI Framework
- Jetpack Compose + Material 3 (Material You)
- 类型安全 Navigation Compose (@Serializable routes)

## 5. Testing Philosophy
- Unit: JUnit + MockK + Turbine
- Integration: Hilt + MockWebServer
- UI: Compose Test Rule

- `scripts/check-fast.sh` 离线检查 Android 测试模块并列出编译任务。
- `scripts/check.sh` 与两套 CI 共用，构建 Debug APK、运行单元测试和 Lint、编译 UI 测试。
  编译、模拟器运行、真机验收分别记录。详见 `docs/GITLAB_CI.md`。

## 6. Module Structure

完整清单见 `settings.gradle.kts`。常用入口如下。

- `:app` — Application entry, DI setup
- `:core:model` — Domain models (Pure Kotlin)
- `:core:data` — Repositories, DataSources
- `:core:domain` — UseCases, Repository interfaces
- `:core:ui` — Shared Composables, Theme
- `:feature:login` — Login + Two-Factor Auth
- `:feature:backup` — QingLong server backup and restore
