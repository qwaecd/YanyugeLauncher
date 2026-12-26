# 烟雨阁启动器 · Yanyuge Launcher

服务器运维团队维护的 Minecraft 启动器，基于 [HMCL](https://github.com/HMCL-dev/HMCL) 开发。
本项目独立维护，未获 HMCL 官方发行版身份。团队仓库为 [qwaecd/YanyugeLauncher](https://github.com/qwaecd/YanyugeLauncher)。

当前开发基线为 `0.2.1`。GitHub Actions 只构建未签名测试包，团队在受控环境签名。
正式版已接入团队稳定版更新清单，线上服务尚待部署验证。开发和 CI 构建不自动更新，请勿作为正式版分发。
当前未配置微软登录应用，暂不支持新增微软账号登录。整合包首次安装需要公开的已签名清单和可下载文件。
启动器沿用 HMCL 的数据目录规则，与已有安装可能共享数据。

[发行配置与本地构建](yanyuge/README.md) · [团队标志](HMCL/src/main/resources/yanyuge/yanyuge-mark.svg)

## 本地开发

安装 JDK 17+、Git 和 Node.js 22（含 npm），配置 `JAVA_HOME`，在仓库根目录用 PowerShell 执行
`.\gradlew.bat build`。首次构建需要下载依赖。打包见[上游构建说明](docs/Contributing_zh_Hans.md)。

- 开发前阅读 [Agent 规范](AGENTS.md)和[维护手册](docs/yanyuge/README.md)。
- 查看[下游变更](CHANGELOG.md)和[上游项目说明](docs/README_zh_Hans.md)。上游贡献流程仅供参考。
- 本项目沿用 [GNU GPLv3 及 HMCL 附加条款](LICENSE)，分发前执行[合规检查](docs/yanyuge/licensing.md)。
