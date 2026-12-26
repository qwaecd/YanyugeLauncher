# 来源

sources.providers 选择 modrinth、curseforge，force_local 匹配必须自托管的路径。CurseForge 的 api_key_env 仅填写环境变量名。
scan 和 build 的 --offline 禁止请求并允许使用缓存，--no-external 全部自托管，--refresh 忽略已有来源缓存并重新查询。已选择平台的 Mod 不保留自托管副本。发布不重新匹配平台。
