# 腾讯云 COS

在项目中添加独立连接和目标。示例为占位值，需替换。凭据从当前进程环境读取，长期凭据省略 session_token_env，临时凭据需指定该字段并提供令牌。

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

授予指定前缀的读写、查询和必要分块权限。只使用 HTTPS，不建桶、不改 ACL、不刷新 CDN。前缀与玩家访问目录分别配置。超过 5 MiB 分块。auto 复用大小和 SHA-256 元数据均匹配的对象，无摘要时回读。full 始终回读。新写对象完整回读。
