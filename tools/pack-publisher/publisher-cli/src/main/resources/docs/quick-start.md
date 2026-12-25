# 快速开始

需要 Java 17，在独立项目目录中运行。下列命令均以 java -jar pack-publisher-0.1.0.jar 为前缀。

    --version
    init
    config validate --json
    scan --offline --json

先替换示例中的包、游戏、输入路径、可选 Mod 和真实订阅目录。仅当获得授权时执行 keygen --output keys，把私钥文件路径放入 PACK_PRIVATE_KEY_PATH 环境变量，确认可信公钥路径。不得将密钥纳入扫描或版本库。

    build --no-external --json
    verify --json
    diff --json
    publish --dry-run --json

只在确认分发权、目标和写权限后单独执行 publish。模板将结果写到本地 staging/main，存储验证通过后为 STORED。
