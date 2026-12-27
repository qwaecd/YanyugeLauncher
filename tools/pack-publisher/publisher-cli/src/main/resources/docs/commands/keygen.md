# keygen

仅当获得新建密钥的授权时执行 keygen --output <目录>。输出目录应隔离于输入、仓库和发布目录，并由发行人限制访问权限。
新建 private-key.pem（未加密 PKCS#8）和 public-key.pem（X.509 SPKI），已有文件不覆盖。输出只包含公钥 Base64 和 SHA-256 指纹。
将私钥路径放入 signing.private_key_env 指定的环境变量，或使用 signing.private_key_file 指向文件。
signing.trusted_public_keys 只列出独立可信公钥文件。新公钥不会自动得到玩家端信任。不得传递明文私钥或把它放入日志。接手已有项目请沿用原签名密钥，详见 docs commands/handoff。
