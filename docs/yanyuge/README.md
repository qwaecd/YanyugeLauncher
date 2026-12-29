# 运维团队维护手册

当前基准和直接修改以[上游修改清单](upstream-changes.md)为准。[构建签名流程](../../yanyuge/README.md)已接入，启动器生产公钥和指纹已登记。客户端已接入[稳定版静态清单](update-server.md)，线上部署和首次正式发行待完成。

| 任务 | 先读 | 完成后维护 |
| --- | --- | --- |
| 界面、主题与品牌资源 | [烟雨阁设计规范](YANYUGE-DESIGN.md)、[启动器设计适配规范](ui-design.md)、[架构](architecture.md) | 适配边界、[上游修改清单](upstream-changes.md)、[变更记录](../../CHANGELOG.md) |
| 服务器整合包 | [分阶段计划与交接](server-pack/README.md) | 阶段进度、协议及验收记录 |
| 整合包生产部署 | [上线准备与回退](server-pack/deployment.md) | 公开订阅地址、验收证据、发布记录 |
| 整合包发布工具 | [CLI 设计与决策索引](server-pack/publisher-cli.md) | [实施进度](server-pack/publisher/implementation-plan.md)、命令、输入输出与互操作测试 |
| 本机发布界面 | [WebUI 使用与实现](server-pack/publisher/webui.md)、[团队上手指南](../../tools/pack-publisher/QUICKSTART.md) | 操作流程、交接说明、会话与发布保护、[验收矩阵](server-pack/publisher/testing.md) |
| 新功能或修复 | [架构](architecture.md)、[开发验证](development.md) | [变更记录](../../CHANGELOG.md)、受影响接口 |
| 修改 HMCL 或同步上游 | [同步流程](upstream.md)、[修改清单](upstream-changes.md) | 基准、接入点、回归结果 |
| 首次推送或修改自动化 | [CI 审查](ci.md) | 工作流触发条件、权限和外部目标 |
| 维护更新服务 | [接口约定](update-server.md)、[安全规范](security.md) | 协议样例、兼容范围和恢复步骤 |
| 准备发行 | [版本与发布](release.md)、[合规清单](licensing.md) | 标签、源码入口、验证记录 |

[返回项目首页](../../README.md) · [Agent 规范](../../AGENTS.md)
