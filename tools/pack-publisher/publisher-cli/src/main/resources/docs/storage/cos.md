# 腾讯云 COS

在项目中添加独立连接和目标。示例为占位值，需替换。每个连接的 credentials 表可选择环境变量或直接填写。以下使用环境变量，临时凭据再启用 session_token_env。

    [storage.cloud]
    type = "cos"
    region = "ap-shanghai"
    bucket = "example-1234567890"
    [storage.cloud.credentials]
    secret_id_env = "COS_SECRET_ID"
    secret_key_env = "COS_SECRET_KEY"
    # session_token_env = "COS_SESSION_TOKEN"
    [targets.dev]
    storage = "cloud"
    prefix = "test/main/"
    public_url = "https://packs.example.com/main/"
    verification = "public"
    [upload]
    concurrency = 4
    max_retries = 3
    verification = "auto"
    connect_timeout_seconds = 10
    request_timeout_seconds = 300
    cache_max_age_seconds = 31536000

直接填写时用下表替换上例的整个 [storage.cloud.credentials] 表。长期凭据省略 session_token，临时凭据启用它并填写相应令牌。

    [storage.cloud.credentials]
    secret_id = "<SecretId>"
    secret_key = "<SecretKey>"
    # session_token = "<SessionToken>"

同一连接内两组字段互斥，包括临时令牌。不能缺项、写空值或用另一组补齐。不同连接可以各自选择来源。
可以将 [storage.cloud] 及其 credentials 表单独保存在本机 storage.toml，在主配置的 [publish] 下设置 storage_config = "storage.toml"。目标和上传参数仍写在主配置。不要重复声明同名连接。
直接填写的凭据以明文保存在磁盘。限制文件访问权限，不要提交或分发原配置。config validate 仅检查配置，config show 将凭据值和环境变量名显示为 ***。
handoff export 会将所选连接的实际凭据写入加密项目，包括环境变量提供的凭据。仅交给有权使用这些凭据的发布人，详见 docs commands/handoff。

授予指定前缀的读写、查询和必要分块权限。只使用 HTTPS，不建桶、不改 ACL、不刷新 CDN。前缀与玩家访问目录分别配置。超过 5 MiB 分块。auto 复用大小和 SHA-256 元数据均匹配的对象，无摘要时回读。full 始终回读。新写对象完整回读。
