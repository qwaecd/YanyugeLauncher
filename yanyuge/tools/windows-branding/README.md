# 启动器图标

安装 Node.js 22 和 npm 后，在仓库根目录运行 `.\gradlew.bat :HMCL:makeExecutables`。
所有平台生成的 JAR 都包含 Windows 外壳，首次构建会用 npm ci 按锁文件安装依赖，禁用安装脚本。
玩家不需要 Node.js。

只需替换[正式原稿 yanyuge.png](../../../HMCL/src/main/resources/yanyuge/yanyuge.png) 并重新构建。原稿为 4200 × 4200，外侧透明、内部白色。

1. `generateYanyugeIcon` 用 JDK 从原稿分别缩放出 16、20、24、32、40、48、64、96、128、256 像素的 PNG，再用同一批文件生成 `yanyuge.ico`。
2. `brandWindowsLauncher` 读取 Gradle 校验过的上游外壳或显式指定的 `HMCL_LAUNCHER_EXE`。
   使用 `yanyuge.ico` 替换唯一的图标组及其图像，保留组 ID、语言和其他资源。缺少图标组、存在多个图标组或校验失败时停止构建。
3. `processResources` 将生成的外壳打入 JAR，供签名、EXE 拼接和后续更新复用。原稿不入包，缩略图放入 `yanyuge/icons/`，供 JavaFX 窗口、浅色标题栏、关于页面和 Windows 订阅实例的标题栏使用。
4. `makeDeb` 和 `makeRpm` 使用同一批图标中的 `256.png` 作为桌面图标。

中间产物位于 `HMCL/build/generated/yanyuge/`。不要改写下载缓存或直接处理最终 EXE。
升级上游外壳时，检查 EXE 前缀与 JAR 中的 `assets/HMCLauncher.exe` 完全一致，
并在 Windows 资源管理器以不同图标大小核对显示。若同名文件命中图标缓存，可复制到根目录 `temp/` 下换名验证。
