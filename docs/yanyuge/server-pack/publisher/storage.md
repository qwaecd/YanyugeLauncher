# 本地目录与 COS 存储

[发布工具索引](../publisher-cli.md) · [配置](configuration.md) · [发布顺序](publishing.md)

## 接口与后端（Q66–Q73）

核心只使用以 `/` 分隔的相对对象路径。`StorageBackend` 提供 `stat` 查询大小和元数据、`read` 流式读取、`put` 写入、`capabilities` 声明能力和 `close` 释放资源。当前能力声明覆盖单对象替换与分块上传。两个后端均未声明成对原子切换或条件提交，使用单发布者协议。基础接口不要求列目录、创建目录、删除、重命名或回收。适配器处理连接、路径前缀和越界防护。

- `local` 将 `root`、目标 `prefix` 与相对对象路径组合，支持静态站点目录、已挂载共享目录和离线中转。在目标文件系统中尽量用临时文件加原子替换。遵守相同的增量、验签、序号与恢复规则。
- `cos` 使用腾讯云官方 Java SDK、HTTPS、指定地域与 Bucket，可配置对象前缀及独立 CDN 公开地址。通过环境变量提供长期密钥或已取得的临时凭据和 Session Token。继承 Bucket 权限，不主动设置 ACL、申请凭据、建桶、修改权限或配置 CDN。
- Q69–Q71 最终移除 HTTP 上传协议、认证及配置。公开读取和清单 `http` 来源不受影响。

以下配置使用官方 COS Java SDK 5.6.283，与[项目配置](configuration.md)中的 `storage.local` 可并存。

~~~toml
[storage.cos]
type = "cos"
region = "ap-guangzhou"
bucket = "example-1234567890"

[storage.cos.credentials]
secret_id_env = "COS_SECRET_ID"
secret_key_env = "COS_SECRET_KEY"
# 临时凭据启用下一项，长期凭据省略
# session_token_env = "COS_SESSION_TOKEN"

[targets.production]
storage = "cos"
prefix = "minecraft/main/"
public_url = "https://packs.example.com/main/"
verification = "public"

[upload]
cache_max_age_seconds = 31536000
concurrency = 4
max_retries = 3
connect_timeout_seconds = 10
request_timeout_seconds = 300
verification = "auto"
~~~

## 对象准备（Q74–Q77）

上例为上传参数默认值。并发对象数上限 64。超过 5 MiB 使用分块上传。新写内容一律回读核对 SHA-256。文件流式读取，COS 大文件使用 SDK 分块上传。网络异常有限退避重试，认证、权限等确定性失败及时停止。不自建跨进程分块断点系统。

仅上传 `manifest.json`、`manifest.json.sig` 和清单实际引用的 `files/sha256/**` 对象。禁止递归上传整个产物目录，不提供任意文件上传命令。

`upload.verification` 控制对象复用强度。`auto` 先检查存在性、大小，再比对可信 SHA-256 元数据。缺可靠摘要时结合已验证的发布记录，不能确认就重新验证或上传。COS ETag 不能代替 SHA-256。`full` 流式读取远端对象并计算 SHA-256。此设置与目标的 `storage/public` 复验范围独立。

支持时设置以下元数据，缓存时间可配置。本地目录由静态服务器配置。工具不刷新 CDN。

| 路径 | Content-Type | Cache-Control |
|---|---|---|
| `manifest.json` | `application/json` | `no-cache, must-revalidate` |
| `manifest.json.sig` | `application/octet-stream` | `no-cache, must-revalidate` |
| 内容对象 | `application/octet-stream` | `public, max-age=31536000, immutable` |
