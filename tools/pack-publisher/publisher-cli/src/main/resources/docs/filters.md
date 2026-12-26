# 筛选与管理

input.root 为实例目录。include 限定候选，exclude 排除不发布内容。使用相对路径和 /，如 mods、config、**/*.bak。禁止链接、穿越、大小写冲突及玩家私有目录。
[[rules]] 下用 match 指定路径模式，policy 选择 managed、preserve 或 once。托管文件由更新器维护，保留策略用于玩家可修改的配置，首次写入策略用于初始化。用 scan --details 复核实际分类及排除原因。
