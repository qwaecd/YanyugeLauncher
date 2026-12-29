# scan

用 --target 选择绑定了组包实例的测试目标，确认已经退出游戏。绑定和同步流程见 docs commands/instance。

运行 scan --offline --json 检查项目，--input <目录> 临时覆盖输入。输入与 .publisher 必须分离。
默认只向已启用的平台查询已识别 Mod。Modrinth 使用 SHA-1，CurseForge 使用指纹及环境变量引用的 API Key。
sources.strategy 可选 all 或 first。sources.verification 默认 metadata，probe 对精确直链额外发起 HEAD。
--offline 禁止联网，允许复用过期成功记录并警告。--no-external 跳过平台和来源缓存。--refresh 强制刷新，不与前两项合用。
sources.force_local 按 Glob 强制自托管。来源失败时核对 fallbackCount、fallbackBytes 和自托管授权。
--details 展开逐文件结果。--strict 将警告升级为失败。退出 4 时检查 errors 和报告，退出 12 时等待锁释放。
工作目录下记录缓存、最近 30 次扫描和构建各自的报告及 14 天摘要日志。
密钥文件、项目交接外层 ZIP 和加密的 project.zip 会触发 SENSITIVE 阻塞。请将它们放在输入目录之外。
