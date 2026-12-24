# pack-publisher

通用 Minecraft 整合包发布工具，首期面向 Yanyuge Server Pack v1。当前完成 P0 工程骨架，尚无可执行 CLI。

## 独立构建

在本目录使用 JDK 17，确保 `JAVA_HOME` 指向该 JDK。首次运行 Wrapper 需要下载 Gradle 9.9.3 或已有对应缓存。

```powershell
.\gradlew.bat projects
.\gradlew.bat clean build
```

四个模块仅生成中间 JAR。当前编译和测试任务均为 `NO-SOURCE`。构建无需 HMCL 或游戏实例。

版本由本目录的 `gradle.properties` 管理。模块职责见[架构](../../docs/yanyuge/server-pack/publisher/architecture.md)，后续交付见[实施计划](../../docs/yanyuge/server-pack/publisher/implementation-plan.md)。
