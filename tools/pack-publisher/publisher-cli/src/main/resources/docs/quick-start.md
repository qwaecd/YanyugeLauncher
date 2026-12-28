# 快速开始

收到项目交接包时，先从独立可信渠道核对完整 ZIP 的 SHA-256，再按包内 README.md 或 docs commands/handoff 操作。导入成功后跳过 init 和 keygen。

人工操作可以在交接目录或已有项目中运行 java -jar pack-publisher.jar web。自动打开失败时，复制终端显示的本机地址与配对码。完成操作后用「退出工具」关闭服务。功能与参数见 docs commands/web。

已有项目先在网页「检查更新」或运行 sync。若同事发布了新版，先合入更新，再准备下一版。处理分歧和撤销见 docs commands/sync。一次只由一人发布。

新建项目需要 Java 17，在独立项目目录中运行。下列命令均以 java -jar pack-publisher-0.3.0.jar 为前缀。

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
