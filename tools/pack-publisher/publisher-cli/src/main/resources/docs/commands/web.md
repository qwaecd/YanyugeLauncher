# web

使用 Java 17 在当前电脑启动整合包发布界面。命令会打开默认浏览器，关闭网页不会停止服务。没有自动打开时，复制终端显示的地址和本机配对码。保留终端，不要分享地址栏中的片段、配对码或终端截图。用「退出工具」或 Ctrl+C 退出。

    java -jar pack-publisher.jar web
    java -jar pack-publisher.jar web --config project/publisher.toml --target staging
    java -jar pack-publisher.jar web --config project/publisher.toml --target staging --instance <游戏目录>
    java -jar pack-publisher.jar web --no-open --input project.zip --output my-project

在测试目标下点「选择组包实例」，选择实例文件夹、versions 或包含 versions 的游戏目录。没有桌面选择器时，--instance 可预先指定目录，仍需在网页上选择并确认。--input 用于交接包。详见 docs commands/instance。

- 仅监听 127.0.0.1 的随机端口。--no-open 只显示地址和配对码。--proxy 仅作用于本次服务，规则同 publish。web 是交互命令，不接受 --json、--strict 和 --quiet。
- 默认查找当前目录中的 project.zip、publisher.toml 和导入目录中的 publisher.toml。桌面环境可通过本机文件窗口选择。如果没看到窗口，请查看任务栏，或点「取消选择」保留原来的文件。--input 是交接包，--output 是要新建的项目目录，默认在交接包旁新建 project。导入不覆盖已有目录。--config 指向已有项目。
- 先通过独立渠道核对外层压缩包的 SHA-256，再运行随包工具。交接口令请在界面输入，可另填签名公钥指纹。导入后的目录含明文私钥和存储配置，务必保密。
- 打开项目会只读检查团队版本。看到「查看变更」时先核对新增、替换和移除项。逐项选择本地或团队版本，确认后「备份并同步」。页面只比较部分配置值，选择会保留整份文件。同步只修改本机，项目页可撤销上次同步。详见 docs commands/sync。
- 核对目标、文件范围、可停用模组、版本名称、更新说明及分发权限。来源默认沿用已采用的相同模组来源，其余按项目设置查询。刷新或同步会重置未打包的编辑。打包不会自动发布，发布成功后会记住本次文件选择和安装方式。
- 签名后查看差异，再预演。预演会读取目标存储，不提交远端改动。确认只有自己正在发布后，再单独点「正式发布」和「确认发布」。核对期间如文件、目标或版本变化，请重新检查。
- 失败后保留原项目、签名包、.publisher 和发布记录。重新打开项目，读取原签名包并查看状态，排除原因后用原包重新预演并确认。公开验证待完成时无需升版。遇到版本冲突、验签异常或缺失清单，请先向团队核对。完整远端复验会下载全部来源，不登记发布结果。

更多命令见 docs commands/handoff、docs commands/build、docs commands/publish、docs commands/status 和 docs commands/verify。
