# 启动器更新服务

当前自动更新、预览选项和旧版迁移均已停用。[发行配置类](../../HMCL/src/main/java/xin/yanyuge/launcher/Distribution.java)
的 `UPDATE_URL` 为空，不读取上游地址覆盖参数。接入前先验证下列协议并复核稳定版渠道、历史预览设置及验签。
下文描述上游协议，尚无生产端点。

## 请求与响应

[UpdateChecker](../../HMCL/src/main/java/org/jackhuang/hmcl/upgrade/UpdateChecker.java)
发送 GET 请求。示例路径为 `/api/update_link?version=1.0.0&channel=stable`。
上游支持 stable、dev、nightly 和各自的 -preview 后缀。团队首期只发布 stable，客户端上线前需限制未支持渠道。

[RemoteVersion](../../HMCL/src/main/java/org/jackhuang/hmcl/upgrade/RemoteVersion.java)
要求 JSON 含 version、jar、jarsha1，force 缺省为 false。以下仅示意字段，地址及摘要需替换。

```json
{
  "version": "1.0.1",
  "jar": "https://download.example.com/1.0.1/launcher.jar",
  "jarsha1": "0000000000000000000000000000000000000000",
  "force": false
}
```

## 服务验收

- 按渠道返回最新已发布版本，无新版时仍返回完整描述。拒绝未知渠道，不回落到 HMCL 官方源。
- 保持 force 为 false。验证相同版本、旧客户端、新于服务端的客户端均不会产生循环更新。
- JAR 上传并验证后再切换元数据。保留兼容摘要并验证团队签名，详情见[安全规范](security.md)。
- 演练超时、缺字段、文件缺失、摘要错误、签名错误和重启失败。失败时应保留可用版本并允许重试。
  恢复流程见[发布手册](release.md)。