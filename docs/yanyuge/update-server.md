# 启动器稳定版更新

客户端已接入，COS 对象发布和正式版替换演练待完成。启动器更新与整合包订阅独立。
[发行配置](../../HMCL/src/main/java/xin/yanyuge/launcher/Distribution.java) 固定使用
`https://content.yanyuge.qwaecd.cn/launcher/`。玩家端无需云凭据或 COS SDK。

## 公开对象

| COS 对象键 | 要求 |
| --- | --- |
| `launcher/stable.json` | UTF-8 JSON，最多 16 KiB。建议 `Cache-Control: no-cache, must-revalidate` |
| `launcher/stable.html` | 更新对话框使用的 UTF-8 HTML。按版本从新到旧排列，例如 `<h1 data-version="1.0.1">1.0.1</h1><p>修复说明</p>` |
| `launcher/releases/1.0.1/YanyugeLauncher-1.0.1.jar` | 示例版本的最终签名 JAR。版本目录及文件不可覆盖，可长期缓存 |

只对发行物授予匿名读取。自定义域名应直接返回 200，不要求 Cookie、签名参数或 Referer。
EXE 供首次手动安装，自动升级使用 JAR。更新日志加载失败时上游对话框会尝试用浏览器打开日志地址。

## 清单契约

以下仅为示例，零摘要须换成最终签名 JAR 的实际 SHA-256。版本使用团队标签去掉 v 后的三段数字。

```json
{
  "version": "1.0.1",
  "jar": "https://content.yanyuge.qwaecd.cn/launcher/releases/1.0.1/YanyugeLauncher-1.0.1.jar",
  "jarsha256": "0000000000000000000000000000000000000000000000000000000000000000",
  "force": false
}
```

[LauncherUpdates](../../HMCL/src/main/java/xin/yanyuge/launcher/LauncherUpdates.java)
严格检查版本、固定 URL、64 位小写十六进制摘要。force 可省略，只接受 false。重复、未知字段及上游 jarsha1 清单均拒绝。
不使用上游动态接口和查询参数。清单不含独立签名，HTTPS 与 COS 写权限保护发布指向。
摘要用于下载检查。运行下载内容前，现有启动器还要验证团队 RSA 签名，再检查包内版本、发行标记、应用标识和 stable 渠道。

## 更新行为

正式稳定版启动时先自验签，成功后 GET stable.json。清单连接限时 3 秒，总预算 8 秒。
清单和 JAR 均拒绝重定向。忽略且不更改继承的预览设置。开发版和 CI 不请求更新。
仅更高版本触发更新提示，用户确认后下载。设置页点击更新行可在无新版时重新检查。
旧版文件迁移保持关闭。自验签失败时停止更新，账号相关行为保持原样。

## 更新临时文件

[UpdateTemp](../../HMCL/src/main/java/xin/yanyuge/launcher/UpdateTemp.java) 在下载任务开始后才占用系统临时目录下的
`yanyuge-update-<UUID>.jar`。任务失败或取消时只删除本次创建的目标。交接时通过子进程环境传递 UUID 和 SHA-256，
不接受外部删除路径。更新进程在退出时尝试删除自己的临时包。若 Windows 尚未释放文件，新启动器在后台按摘要复核并重试约 10 秒。
不扫描临时目录，不清理历史版本残留。进程被强制终止、重启失败且文件仍被占用或持续锁定时，仍可能留下临时包。
此清理不改变启动器覆盖、改名及重启失败时的恢复方式。

## 发布与恢复

1. 依照[发行检查单](release.md)完成授权、签名、对应源码与独立测试。对最终 JAR 使用 `Get-FileHash -Algorithm SHA256`，将十六进制转为小写。
2. 上传版本化 JAR、手动下载制品、对应源码及日志，复核匿名下载、长度、摘要、团队签名和日志标题。最后切换 stable.json，复查公开内容。
3. 暂停故障推送时恢复上份清单，已升级用户需更高版本修复。保留历史制品。不得重复使用标签或覆盖历史 JAR。
4. 上线前在隔离环境实测两版签名构建的 JAR 和 EXE 升级、替换、重启、配置保留及失败恢复。覆盖错误摘要、错签、断网、缺文件、目标被占用和重启失败。现有替换流程不保证写入中断后自动回滚，保留可手动恢复的原版制品。
