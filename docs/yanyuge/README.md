# 运维团队维护手册

当前基准和直接修改以[上游修改清单](upstream-changes.md)为准。[构建签名流程](../../yanyuge/README.md)已接入。生产公钥、更新服务和首次正式发行待配置。

| 任务 | 先读 | 完成后维护 |
| --- | --- | --- |
| 新功能或修复 | [架构](architecture.md)、[开发验证](development.md) | [变更记录](../../CHANGELOG.md)、受影响接口 |
| 修改 HMCL 或同步上游 | [同步流程](upstream.md)、[修改清单](upstream-changes.md) | 基准、接入点、回归结果 |
| 首次推送或修改自动化 | [CI 审查](ci.md) | 工作流触发条件、权限和外部目标 |
| 维护更新服务 | [接口约定](update-server.md)、[安全规范](security.md) | 协议样例、兼容范围和恢复步骤 |
| 准备发行 | [版本与发布](release.md)、[合规清单](licensing.md) | 标签、源码入口、验证记录 |

[返回项目首页](../../README.md) · [Agent 规范](../../AGENTS.md)