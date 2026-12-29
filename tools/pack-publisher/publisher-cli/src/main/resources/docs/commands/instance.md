# instance

仅供使用测试发布项目的组包成员。普通测试玩家无需发布工具。先在开发版启动器的首页实例菜单安装测试整合包，核对团队给出的测试地址和公钥指纹。在实例设置开启组包模式，复制实例路径，关闭游戏。使用独立、干净的实例，个人模组和游戏自动产生的配置也可能进入打包选择。

    instance --target staging --input "<实例目录>"
    instance --target staging
    sync --target staging
    sync --target staging --apply --plan <计划摘要>
    scan --target staging --offline
    build --target staging --version 1.0.2
    instance --target staging --unbind

staging 替换为自己的测试目标。各步使用同一个 --config。实例路径指向包含 modpack.cfg 的文件夹，相对路径按项目配置所在目录计算。绑定前复验签名、订阅和游戏身份，拒绝正式订阅。项目与实例需在同一磁盘分区。一次只由一人发布。

只指定目标时查看输入。绑定只在本机的当前配置和目标生效，WebUI 共用。显式传给 scan、sync、build 的 --input 仅覆盖本次输入。第一次先用 sync 核对并确认团队版本，存在分歧时按照 docs commands/sync 选择。同步会备份并直接修改实例内的分发文件，不会上传。确认没有个人文件和误删的模组再打包、预演、发布。

--unbind 恢复原项目输入，保留实例、组包模式和备份。恢复自动更新前，先备份或发布修改，在启动器的实例设置中退出组包模式。若同步中断，先在原项目、原目标按提示执行 sync --restore。
