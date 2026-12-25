# 信任与签名

生成密钥见 docs commands/keygen。公钥须来自独立可信渠道。签名绑定订阅目录的原始拼写和 manifest.json 原始字节，不能修改端口、尾斜杠、换行或重新格式化。manifest.json.sig 为 64 字节二进制签名。
inspect 默认不可信。verify 和 publish 都需要可信公钥，不需要私钥。更换公开地址须重新构建签名。
