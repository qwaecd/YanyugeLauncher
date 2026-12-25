# 本地目录

    [storage.local]
    type = "local"
    root = "./staging"

targets.staging.storage 选 local，prefix = "main/" 对应 staging/main/。与输入、输出、工作目录隔离。挂载点须支持同目录原子移动。服务器负责配置 MIME 和缓存。离线中转用 verification = "storage"。
