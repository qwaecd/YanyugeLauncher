# CLI 实施计划与交付

[发布工具索引](../publisher-cli.md) · [验收矩阵](testing.md) · [仓库开发验证](../../development.md)

## CLI P0 验收记录

基线为 `feature/cli` 的 `d9d7c0536` 加工作区设计文档。Q1–Q123 已确认。[独立工程](../../../../tools/pack-publisher/README.md)使用标准 Gradle Wrapper，发行包版本和 SHA-256 与仓库根 Wrapper 一致，独立维护。未改动 HMCL 构建、玩家端或上游文件，无新增上游同步接入点。

在 Windows 的 `tools/pack-publisher/` 下将当前进程的 `JAVA_HOME` 从 JDK 21 切换到 JDK 17 后验证：

- `java -version` 和 `.\gradlew.bat --version` 确认 Java 17.0.11、Gradle 9.9.3。
- `.\gradlew.bat projects` 仅列出四个子项目。逐模块运行 `.\gradlew.bat :<模块名>:dependencies --configuration runtimeClasspath`，确认 core 无依赖，source、storage 分别依赖 core，cli 直接依赖其余三个模块。
- `.\gradlew.bat clean build` 成功。仅将 `git ls-files --others --exclude-standard .` 列出的工程文件复制到仓库外空目录，使用已有 Gradle 缓存执行 `.\gradlew.bat --offline clean build` 也成功。无需启动器工程或游戏实例。
- `git check-ignore -v --no-index` 和 `git status --short -uall` 确认版本文件及 Wrapper 可纳入 Git，各级构建输出与 Gradle 缓存均被忽略。

编译和测试均为 `NO-SOURCE`，仅验证构建骨架。未验证无缓存下载、其他操作系统、业务逻辑、可执行 JAR 或玩家端互操作。P0 已提交为 `d51b8bc13`。

## CLI P1 验收记录

[可执行 JAR](../../../../tools/pack-publisher/README.md)已实现根帮助、版本、模板、只读配置校验与脱敏展示、离线文档和字段规范。Picocli、Tomlj、Gson、Shadow 及 JUnit 仅在独立工程内使用。未修改启动器、玩家端协议、HMCL 构建或上游文件，无新增上游同步接入点。

- 在 Windows、JDK 17.0.11、Gradle 9.9.3 下运行 `.\gradlew.bat test` 和 `.\gradlew.bat --offline clean build` 成功。首次离线解析缺少 JUnit 缓存，正常构建补齐依赖后离线复验通过。测试不访问外网。
- [PublisherTest](../../../../tools/pack-publisher/publisher-cli/src/test/java/cn/qwaecd/publisher/cli/PublisherTest.java) 共 26 例通过，覆盖模板、结构化结果、参数与语法错误、规则和目标冲突、共享存储、COS 字段、严格模式、脱敏和只读行为。独立进程仅复制 JAR 至中文临时目录，检查无参数帮助、版本、Agent 指南、init 及 config validate --json。
- 核对 `build/libs/` 仅有 `pack-publisher-0.1.0.jar`，内含中文文档、模板及许可声明。仓库根 `.\gradlew.bat checkstyle checkTranslations` 通过，该检查不包含独立 CLI。
- 尚未验证其他操作系统、真实服务与凭据、玩家端互操作或最终 MVP 全流程。未实现扫描及后续命令。下一阶段为 [P2 扫描与策略](scanning.md)，待明确指令。

## 进度（Q111、Q113）

以下阶段属于发布 CLI，与[玩家端 P0–P9](../README.md)独立编号。每阶段同步测试、文档、实际检查结果、未验项和下一步，不在最后阶段集中补测试。

| 阶段 | 工作与通过条件 | 状态 |
|---|---|---|
| P0 | 建立独立 Wrapper、四模块及依赖方向，干净检出可独立构建 | 已完成（独立副本验证） |
| P1 | CLI、配置、JSON、退出码，JAR 可执行并检查配置 | 已完成 |
| P2 | 扫描、过滤、身份与策略，生成完整合成扫描报告 | 未开始 |
| P3 | 离线自托管、签名、落盘复验和玩家端黑盒消费 | 未开始 |
| P4 | 两个平台、来源缓存及混合来源构建，覆盖异常回退 | 未开始 |
| P5 | 增量复用、候选序号、历史、diff 及 verify，完成版本管理验证 | 未开始 |
| P6 | 存储抽象、本地发布、并发保护与事务，完成多版本恢复验收 | 未开始 |
| P7 | COS、并发上传、增量验证、公开复验，记录模拟和真实联调范围 | 未开始 |
| P8 | 完善中文内置文档和 Agent 指南，复核全流程与最终独立 JAR | 未开始 |

## 构建及版本（Q108–Q110）

在 `tools/pack-publisher/` 运行。P1 已接入 Shadow，测试包括独立 JAR 启动检查。

| 命令 | 用途 |
|---|---|
| `.\gradlew.bat test` | 模块自动化测试 |
| `.\gradlew.bat check` | 完整本地检查 |
| `.\gradlew.bat shadowJar` | Gradle Shadow 插件生成单个 Fat JAR |
| `.\gradlew.bat build` | 构建并生成发行 JAR |

独立语义化版本由项目 `gradle.properties` 管理，从 `0.1.0` 开始。当前唯一发行物为 `build/libs/pack-publisher-0.1.0.jar`，普通模块 JAR 仅作中间产物。不生成其他发行归档。完成 MVP 验收后再决定是否进入 1.0.0。默认构建不执行外网联调。本期不增加 GitHub Actions 工作流。

实现时维护子项目 README、CHANGELOG、JAR 内置中文文档、[根变更记录](../../../../CHANGELOG.md)和[维护入口](../publisher-cli.md)。仓库专题解释设计与验收，内置文档面向实际用户和 Agent。只记录确已运行的验证结果。

## 实施权限（Q112）

在已定设计内自主处理类名、私有方法、内部数据结构、兼容依赖版本、文档措辞、测试辅助工具和局部性能优化。设计冲突、公开命令或配置语义变化、新架构依赖、玩家端协议或生产行为变化及业务取舍需重新确认。遵守[仓库边界](../../../../AGENTS.md)，破坏性操作、生产凭据和真实部署需另行授权。未经明确要求不提交、推送、打标签、发布 Release 或部署。
