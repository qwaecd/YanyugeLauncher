# 发布顺序

单发布者操作，同一项目由工作锁保护。先上传所有缺失内容，复查远端原始字节，再依次切换签名和清单，最后复验并记录历史。双文件切换期间可能短暂错配，绝不跳过验签。
BUILT 仅本地。STORED 已占用序号。PUBLISHED 要求匿名 GET 公开元数据和自托管对象通过。外部平台另用 verify --remote 检查。
长期保留 .publisher/history 和 reports/publish。不要删除仍可能由旧清单引用的对象。
