# inspect

    inspect dist/staging --json
    inspect dist/staging --public-key keys/public-key.pem --public-url https://packs.example.com/main/ --json

无需配置。默认 UNVERIFIED 仅展示结构和统计。两个选项须同时提供才会验签，VERIFIED 仅覆盖清单签名。核对文件内容请用 verify。不会写入历史。
