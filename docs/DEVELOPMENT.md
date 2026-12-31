# 开发与验证

## 本地环境

使用 Bash、JDK 25 和 Android SDK 37。通过 `ANDROID_HOME` 或本机 `local.properties` 的 `sdk.dir` 指定 SDK。首次构建需联网下载 Gradle 和依赖，依赖齐全后可加 `--offline`。

[Gradle 守护进程](../gradle/gradle-daemon-jvm.properties)使用 JDK 25。[应用构建配置](../app/build.gradle.kts)指定 Java 17 编译目标、Android 版本和 APK 版本。[版本目录](../gradle/libs.versions.toml)管理依赖。

## 选择检查范围

在仓库根目录执行。先为改动选一个可观察的成功结果和一个失败场景，再用最小范围的测试重现问题。

| 目的 | 命令 |
| --- | --- |
| 离线检查本地文档链接、脚本和 Android 测试配置 | `scripts/check-offline.sh` |
| 仅检查 Android 测试配置并列出编译任务 | `scripts/check-fast.sh` |
| 复现一个接口问题 | `./gradlew :core:data:testDebugUnitTest --tests '*DirectoryCheckApiTest'` |
| 验证单个功能模块 | `./gradlew :feature:script:testDebugUnitTest` |
| 执行与 CI 一致的检查 | `scripts/check.sh` |
| 在隔离设备运行脚本模块的 UI 测试 | `./gradlew :feature:script:connectedDebugAndroidTest` |

两个离线入口都无需 SDK 或 Gradle。只读钩子运行的 `check-fast.sh` 只依赖 `feature/` 和 `settings.gradle.kts`，自动发现各 feature 的 `src/androidTest`。
在完整仓库中，`check-offline.sh` 还会检查脚本和文档。两个入口的标准输出均为 Android 测试编译任务。

本地和两套 CI 的 `check.sh` 先运行 `check-offline.sh`，再构建 Debug APK、运行 Debug 单元测试和 Lint，并编译所列 UI 测试。脚本会核对当前版本的 APK 和单测报告。资源有限时可用 `scripts/check.sh --max-workers=1`。

- APK 位于 `app/build/outputs/apk/debug/`。在各模块的 `build/reports/tests/testDebugUnitTest/` 和 `build/reports/lint-results-debug.html` 查看结果。
- JVM 测试沿用 JUnit、MockK 和 Turbine。HTTP 契约可用 MockWebServer 覆盖异常响应、分页和重试。UI 交互用 Compose Test Rule。
- 运行设备测试前用 `adb devices -l` 确认只连接了目标测试设备。涉及升级或登录态时保留应用数据，签名不匹配时停止覆盖安装。性能测量见[基准测试](../benchmark/README.md)。

## 行为验证与交接

接口变更用隔离的青龙 **2.25.0** 和测试账户复验。适配新版时，同一组输入也要在目标版本上运行。例如，任务提交响应丢失后，检查触发记录并确认没有重复执行。涉及 UI 时实际操作受影响的页面，核对失败后的状态和重试结果。

在变更说明中给出复现条件、预期与实际结果、执行命令和未验证范围。区分缓存命中、实际执行、仅编译和零用例。设备结果附系统、应用及服务端版本。截图和日志去除令牌、地址、环境变量值及证书信息。按[审查重点](../REVIEW.md)核对风险。

## CI 与分发

- [GitHub Actions](../.github/workflows/ci.yml) 在 PR 和 `main` 推送时运行验证。手动工作流可生成签名 APK 供验证，或创建 Release 草稿。仅在获得发布授权后操作。
- [GitLab CI](../.gitlab-ci.yml) 用于日常验证。本仓库的 `main` 对应 GitLab 的 `master`，推送前核对目标分支。Debug 产物和报告保留 14 天。默认分支和标签还会构建 Release，产物保留 30 天。GitLab 不创建公开 Release。
- GitLab 可构建未签名 Release。签名所需的 `KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS` 和 `KEY_PASSWORD` 通过受保护的 CI 变量一起提供，缺少部分值会失败。密钥和凭据不得进入版本库或日志。
