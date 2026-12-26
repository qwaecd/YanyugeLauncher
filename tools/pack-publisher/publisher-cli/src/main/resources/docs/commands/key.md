# key export / key import

仅限已获授权的签名人。只负责上传的人用已签名产物和独立可信公钥即可。两条命令离线执行，无需项目配置，不更新签名配置或启动器信任。

发送方执行 `key export --input <密钥目录> --output <新文件.zip> --prompt`，在终端隐藏输入口令两次。
目录中只能有一套配对文件，支持 private.der 和 public.der，或 private-key.pem 和 public-key.pem。其他文件不打包。每个文件最多 16 KiB。
口令至少 4 个字符，不能全为空白。实际交接建议用密码管理器生成长随机口令。两个条目均以 AES-256 加密，文件名可见。归档和口令应通过不同的受控渠道交接。另行核对发送方身份和公钥指纹。

接收方执行 `key import --input <文件.zip> --output <受保护目录> --fingerprint <64位十六进制指纹> --prompt`。
仅接受本工具导出的密钥包。校验口令、完整性和密钥配对，可选 --fingerprint 在落盘前比对公钥 SPKI 的 SHA-256。省略它无法确认发送方身份。
原文件名和内容保留，拒绝覆盖。私钥恢复为明文文件。将 PACK_PRIVATE_KEY_PATH 指向恢复的私钥文件，并按原有可信公钥配置签名。修改口令或删除归档无法撤销已交出的签名权限。

非交互默认从 PACK_KEY_ARCHIVE_PASSWORD 读取口令，也可用 --password-env <变量名> 指定。使用后清除变量。--prompt 与 --json、--password-env 互斥。禁止把口令作为命令行参数传入。
成功返回 fingerprint、publicKeyFile、privateKeyFile。参数和口令输入错误退出 2，密钥、归档、指纹或文件操作失败退出 6。归档和密钥均须保存在仓库、游戏、工作区和发布目录之外。
