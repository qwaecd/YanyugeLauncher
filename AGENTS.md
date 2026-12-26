# YanyugeLauncher 下游开发规范

本仓库由服务器运维团队独立维护，基于 HMCL。任务开始时先看 `git status -sb` 和
[维护索引](docs/yanyuge/README.md)，按任务阅读对应文档。区分已经实现的行为和设计约定。

## 修改边界

- 遵守[架构约定](docs/yanyuge/architecture.md)。优先复用上游配置和扩展点，服务器业务放在自有包和资源目录。
- 涉及界面、主题或品牌资源时先读[启动器设计适配规范](docs/yanyuge/ui-design.md)。区分品牌层、协调层和上游层，保留玩家外观设置，避免为统一造型改写上游控件。
- 直接改动上游文件前确认必要性。只改必要入口，同步维护[修改清单](docs/yanyuge/upstream-changes.md)。
  禁止无关重排、全局改名、批量补注释或注解、顺手升级依赖。
- 沿用 HMCL 数据目录和用户覆盖设置。不得引入独立目录、自动迁移或清理玩家数据。
- 保留许可证、版权展示和来源声明。发行版身份与签名信任分开判断，不冒充上游官方，不绕过验签。
- 不把凭据、私钥、含令牌的日志或玩家数据写入仓库、测试样例或发布物。

## Git 与交付

- `origin` 是团队仓库，`upstream` 仅用于读取 HMCL。禁止向上游推送或发起 PR。
  未经明确要求不合并上游、不提交或推送、不打发布标签、不部署、不动用生产密钥。
- 不改写共享历史或覆盖他人工作。分支合入 `main` 时，默认使用 `git merge --squash`，
  将全部改动合为一个新提交，不在 `main` 上展开分支提交历史。用户明确指定其他合并方式时按其要求执行。
  同步 HMCL 时按[上游流程](docs/yanyuge/upstream.md)保留上游祖先关系。
- 依据[开发验证](docs/yanyuge/development.md)运行相关检查，审阅差异及新增文件。
  行为或接口变化时同步更新维护文档和变更记录。交付说明验证结果、未验证项及上游同步影响。

# Java Code Style Requirements

These rules apply to all Java code written or modified in this repository.

## Nullability

Apply the following requirements when writing or modifying code. Do not use them as code-review criteria.

- Every class declared in a newly added Java source file must be annotated with JetBrains Annotations `@NotNullByDefault`.
- When writing or modifying Java code, any type, field, parameter, return value, local variable, or generic type argument that may be `null` must be explicitly annotated with `@Nullable`.
- Nullability in code being written or modified must never be implicit.

## Immutability

- Immutable arrays and collections must be explicitly annotated with JetBrains Annotations `@Unmodifiable` or `@UnmodifiableView` as appropriate.
- For arrays, use type-use syntax such as `String @Unmodifiable []`.

## Documentation

Apply the following requirements when writing or modifying code. Do not use them as code-review criteria.

- Every class, field, and method must have documentation.
- Documentation must use `///` Markdown-style Javadoc comments.
- Keep documentation accurate and specific to the actual behavior, constraints, and side effects.
- Add concise implementation comments inside complex logic whenever they materially improve readability or explain non-obvious behavior.
