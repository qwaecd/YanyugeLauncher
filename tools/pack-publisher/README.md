# pack-publisher

独立的 Minecraft 整合包发布工具，首期面向 Yanyuge Server Pack v1。当前 P1 可创建和校验项目配置，暂不支持扫描、构建整合包或发布。

## 构建和测试

在本目录使用 JDK 17。首次构建需要下载 Gradle 9.9.3、插件及 Maven 依赖。测试使用临时项目，无需 HMCL、游戏实例、网络服务或凭据。

```powershell
.\gradlew.bat clean build
$jar = (Resolve-Path build/libs/pack-publisher-0.1.0.jar).Path
java -jar $jar --version
java -jar $jar docs agent-guide
java -jar $jar docs config-schema --json
```

仅分发上述单个 JAR，模块 JAR 为中间产物。版本由 `gradle.properties` 管理。

## 准备项目

在已有的运维项目目录中运行。已有配置时跳过 `init`，它不会覆盖文件。

```powershell
java -jar $jar init
java -jar $jar config validate --json
java -jar $jar config show --target staging
```

替换模板中的示例值。默认读取当前目录的 `publisher.toml`，可用 `--config <文件>` 指定。两个配置命令只读，均不读取环境凭据、游戏或密钥文件。成功退出码为 0，内部错误为 1，参数错误为 2，配置错误为 3。诊断写入标准错误。

详见[配置](../../docs/yanyuge/server-pack/publisher/configuration.md)、[命令](../../docs/yanyuge/server-pack/publisher/commands.md)和[实施计划](../../docs/yanyuge/server-pack/publisher/implementation-plan.md)。
