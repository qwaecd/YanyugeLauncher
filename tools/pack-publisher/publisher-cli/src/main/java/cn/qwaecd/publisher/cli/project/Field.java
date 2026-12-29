package cn.qwaecd.publisher.cli.project;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import cn.qwaecd.publisher.core.RemoteOptions;

import com.google.gson.annotations.SerializedName;
import java.util.List;

/// 配置叶字段。星号代表连接或目标名，[] 代表规则元素。
@NotNullByDefault
record Field(String path, String type, boolean required,
             @SerializedName("default") @Nullable Object fallback, String description) {

    /// 声明无默认值的必填字段。
    private static Field required(String path, String type, String description) {
        return new Field(path, type, true, null, description);
    }

    /// 声明可缺省或按条件要求的字段。
    private static Field option(String path, String type, @Nullable Object value, String description) {
        return new Field(path, type, false, value, description);
    }

    /// 校验器与离线文档共用的 v1 字段和默认值。
    static final @Unmodifiable List<Field> ALL = List.of(
            required("config_version", "integer", "配置格式，固定为 1"),
            option("development", "boolean", false, "允许开发用回环 HTTP 订阅目录"),
            required("pack.id", "string", "稳定整合包标识"),
            required("pack.name", "string", "初始实例名称"),
            required("pack.version", "string", "展示版本"),
            option("pack.revision", "integer|string", "auto", "自动或正整数序号"),
            option("pack.changelog", "string", null, "更新说明，与文件互斥"),
            option("pack.changelog_file", "string", null, "UTF-8 更新说明文件"),
            required("game.minecraft", "string", "游戏版本"),
            required("game.loader", "string", "加载器 patch ID"),
            required("game.loader_version", "string", "加载器版本"),
            required("input.root", "string", "游戏运行目录"),
            required("input.include", "string[]", "明确包含的相对路径，不能为空"),
            option("input.exclude", "string[]", List.of(), "优先排除的 Glob"),
            option("mods.directories", "string[]", List.of("mods"), "Mod 识别目录"),
            option("mods.default_required", "boolean", true, "默认必需"),
            option("mods.optional", "string[]", List.of(), "可选 Mod ID"),
            option("mods.required", "string[]", List.of(), "必需 Mod ID"),
            option("rules", "table[]", List.of(), "顺序覆盖的文件规则"),
            required("rules[].match", "string", "相对路径 Glob"),
            option("rules[].kind", "string", null, "普通文件类别"),
            option("rules[].policy", "string", null, "managed、preserve 或 once"),
            option("sources.providers", "string[]", List.of("modrinth", "curseforge"), "平台查询顺序"),
            option("sources.strategy", "string", "all", "all 或 first"),
            option("sources.verification", "string", "metadata", "metadata 或 probe"),
            option("sources.success_ttl_days", "integer", 30, "成功来源缓存天数"),
            option("sources.miss_ttl_hours", "integer", 24, "明确未命中缓存小时数"),
            option("sources.force_local", "string[]", List.of(), "强制自托管 Glob"),
            option("sources.modrinth.enabled", "boolean", true, "启用 Modrinth"),
            option("sources.curseforge.enabled", "boolean", true, "启用 CurseForge"),
            option("sources.curseforge.api_key_env", "string", null, "API Key 的环境变量名"),
            option("output.directory", "string", "./dist", "构建根目录"),
            option("signing.private_key_env", "string", null, "提供私钥路径的环境变量名，和文件二选一"),
            option("signing.private_key_file", "string", null, "私钥文件路径，和环境变量二选一"),
            required("signing.trusted_public_keys", "string[]", "可信公钥文件路径，不能为空"),
            required("publish.target", "string", "默认目标名称"),
            option("publish.storage_config", "string", null, "共享存储 TOML 文件"),
            required("targets.*.storage", "string", "存储连接名"),
            option("targets.*.prefix", "string", "", "相对对象前缀"),
            required("targets.*.public_url", "string", "公开订阅目录，保留尾斜杠"),
            option("targets.*.verification", "string", "public", "public 或 storage"),
            required("storage.*.type", "string", "local 或 cos"),
            option("storage.*.root", "string", null, "本地存储必填，基于声明文件"),
            option("storage.*.region", "string", null, "COS 必填地域"),
            option("storage.*.bucket", "string", null, "COS 必填存储桶"),
            option("storage.*.credentials.secret_id_env", "string", null, "COS 环境变量方式必填，SecretId 变量名"),
            option("storage.*.credentials.secret_key_env", "string", null, "COS 环境变量方式必填，SecretKey 变量名"),
            option("storage.*.credentials.session_token_env", "string", null, "COS 环境变量方式的临时令牌变量名"),
            option("storage.*.credentials.secret_id", "string", null, "COS 直接填写方式必填，SecretId，与 *_env 互斥"),
            option("storage.*.credentials.secret_key", "string", null, "COS 直接填写方式必填，SecretKey，与 *_env 互斥"),
            option("storage.*.credentials.session_token", "string", null, "COS 直接填写方式的临时令牌，与 *_env 互斥"),
            option("verify.connect_timeout_seconds", "integer", RemoteOptions.DEFAULT.connectSeconds(), "公开校验连接超时秒数"),
            option("verify.request_timeout_seconds", "integer", RemoteOptions.DEFAULT.requestSeconds(), "公开校验等待响应头超时秒数"),
            option("verify.read_timeout_seconds", "integer", RemoteOptions.DEFAULT.readSeconds(), "公开校验单文件完整响应体读取时限秒数"),
            option("upload.cache_max_age_seconds", "integer", 31536000, "内容对象缓存秒数"),
            option("upload.concurrency", "integer", 4, "并发数"),
            option("upload.max_retries", "integer", 3, "最大重试次数"),
            option("upload.connect_timeout_seconds", "integer", 10, "连接超时秒数"),
            option("upload.request_timeout_seconds", "integer", 300, "请求超时秒数"),
            option("upload.verification", "string", "auto", "auto 或 full")
    );
}
