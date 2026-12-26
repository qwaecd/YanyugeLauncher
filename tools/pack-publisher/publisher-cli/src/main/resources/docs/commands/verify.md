# verify

verify --target staging --json 从输出目录独立读取清单和签名，使用目标公开地址和外部可信公钥验签，核对协议、订阅身份、已用序号及自托管对象。可用 --output 指定输出根。
无需私钥、输入目录或平台密钥。默认不联网，remoteVerified 为 false。仅在授权联网时添加 --remote，要求公开清单和签名与本地产物一致，并下载每条来源检查实际长度和 SHA-256。不会上传或登记发布成功。
退出 6 表示签名或完整性检查失败，7 表示订阅身份或序号冲突，8 表示远端不可访问。请检查可信公钥、公开目录和实际内容，不要跳过验签。

## 大文件和慢速网络

    verify --target staging --remote --connect-timeout-seconds 20 --request-timeout-seconds 120 --read-timeout-seconds 300 --proxy http://127.0.0.1:10809 --json

代理可省略，端口按运行机器调整。仅接受无认证的 HTTP 代理。HTTPS 目标仍通过 TLS 验证。仅本地 verify 时不能传入代理或超时参数。

每次请求的连接时限默认为 8 秒。发出请求到收到响应头的时限默认为 30 秒，包含连接时间。收到响应头后，读取该文件完整响应体的时限默认为 60 秒，持续收到数据也不会重置计时。慢速大文件优先提高 --read-timeout-seconds。可在 publisher.toml 持久化，命令行覆盖只对本次有效。

    [verify]
    connect_timeout_seconds = 20
    request_timeout_seconds = 120
    read_timeout_seconds = 300

失败时检查 errors[0].path、reason 和 message。READ_TIMEOUT 指读取超时，REQUEST_TIMEOUT 指等待响应头超时，CONNECT_TIMEOUT 指连接超时。HTTP_ERROR 给出实际状态码，拒绝重定向。SIZE_MISMATCH 或 SHA256_MISMATCH 需核查对象和签名快照。检查在首次失败时停止，解决问题后可对相同产物重新运行。
