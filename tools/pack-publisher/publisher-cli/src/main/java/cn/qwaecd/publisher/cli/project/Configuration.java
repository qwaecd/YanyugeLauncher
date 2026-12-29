package cn.qwaecd.publisher.cli.project;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import cn.qwaecd.publisher.storage.CosStorage;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlPosition;
import org.tomlj.TomlTable;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/// 一次只读配置解析。按字段白名单合并，不解析环境变量，也不读取游戏、说明和密钥文件。
@NotNullByDefault
public final class Configuration {
    /// 转换已检查过的基本类型。
    private static final Gson GSON = new Gson();

    /// 字段路径对应的来源位置，不保留源文本。
    private final Map<String, String> positions = new HashMap<>();

    /// 本次解析的原始设置与可复用的团队选择，独立于连接凭据。
    public final ProjectSettings settings = new ProjectSettings();

    /// 与可输出的配置树分离，仅向选中连接的存储适配器或加密项目交接提供凭据。
    private final transient Map<String, CosStorage.Credentials> cosCredentials = new HashMap<>();

    /// 只允许读取通过配置校验的 COS 连接。
    CosStorage.Credentials cosCredentials(String connection) {
        return Objects.requireNonNull(cosCredentials.get(connection));
    }

    /// 同一次解析的独立错误。
    final List<String> errors = new ArrayList<>();

    /// 可由严格模式升级的配置警告。
    final List<String> warnings = new ArrayList<>();

    /// 已脱敏的配置诊断，严格模式只影响本次调用。
    public @org.jetbrains.annotations.Unmodifiable List<String> errors(boolean strict) {
        if (!strict || warnings.isEmpty())
            return List.copyOf(errors);
        var result = new ArrayList<>(errors);
        result.add("严格模式不允许上述警告");
        return List.copyOf(result);
    }

    /// 只暴露允许展示的警告。
    public @org.jetbrains.annotations.Unmodifiable List<String> warnings() {
        return List.copyOf(warnings);
    }

    /// 命令行配置文档与解析器共用字段定义。
    public static JsonObject schema() {
        return new com.google.gson.Gson().toJsonTree(Map.of("configVersion", 1, "fields", Field.ALL)).getAsJsonObject();
    }

    /// 配置字段错误仅显示字段位置，不回显输入值。
    private void error(String path, String reason) {
        errors.add(path + positions.getOrDefault(path, "") + " " + reason);
    }

    /// 为 TOML 诊断生成中文行列号。
    private static String location(@Nullable TomlPosition pos) {
        return pos == null ? "" : "（第 " + pos.line() + " 行，第 " + pos.column() + " 列）";
    }

    /// 读取主文件或共享连接。解析器原始错误可能包含敏感数据。
    private JsonObject read(Path file, boolean shared) {
        String label = shared ? "publish.storage_config" : "--config";
        try {
            var parsed = Toml.parse(file);
            if (parsed.hasErrors()) {
                parsed.errors().forEach(e -> errors.add(label + location(e.position()) + " TOML 语法错误"));
                return new JsonObject();
            }
            if (shared && !parsed.keySet().equals(Set.of("storage"))) {
                error(label, "共享文件只能包含 storage 表");
                return new JsonObject();
            }
            return table(parsed, "", "", shared);
        } catch (IOException | SecurityException e) {
            error(label, "无法读取 UTF-8 配置文件，请检查路径与权限");
            return new JsonObject();
        }
    }

    /// 按字段前缀展开普通表、命名表和规则，缺失的普通表仍检查必填项并应用默认值。
    private JsonObject table(@Nullable TomlTable source, String schema, String path, boolean shared) {
        JsonObject result = new JsonObject();
        @Unmodifiable Set<String> keys = source == null ? Set.of() : Set.copyOf(source.keySet());
        Set<String> known = new HashSet<>();
        for (Field field : Field.ALL) {
            if (!field.path().startsWith(schema) || shared && !field.path().startsWith("storage."))
                continue;
            if (schema.isEmpty() && field.path().startsWith("rules[]."))
                continue;
            String name = field.path().substring(schema.length()).split("\\.", 2)[0];
            if (!known.add(name))
                continue;
            String key = path + name;
            @Nullable Object raw = source == null ? null : source.get(List.of(name));
            if (source != null && raw != null)
                positions.put(key, location(source.inputPositionOf(List.of(name))));
            if (field.path().equals(schema + name)) {
                if (raw == null) {
                    if (field.required())
                        error(key, "缺少必填字段");
                    else if (field.fallback() != null)
                        result.add(name, GSON.toJsonTree(field.fallback()));
                } else if (raw instanceof TomlArray array && name.equals("rules")) {
                    result.add(name, rules(array, key));
                } else {
                    scalar(result, field, name, key, raw);
                }
            } else if (raw != null && !(raw instanceof TomlTable)) {
                error(key, "需要 TOML 表");
            } else if (name.equals("targets") || name.equals("storage")) {
                result.add(name, namedEntries((TomlTable) raw, name, shared));
            } else if (raw != null || !name.equals("credentials")) {
                result.add(name, table((TomlTable) raw, schema + name + ".", key + ".", shared));
            }
        }
        for (String name : keys) {
            if (!known.contains(name)) {
                String key = path + (!schema.equals("storage.*.credentials.") && name.matches("[a-zA-Z0-9_-]{1,64}")
                        ? name : "<未知>");
                positions.put(key, location(Objects.requireNonNull(source).inputPositionOf(List.of(name))));
                error(key, "未知字段");
            }
        }
        return result;
    }

    /// 逐条检查规则并保留声明顺序。
    private JsonArray rules(TomlArray array, String key) {
        JsonArray rules = new JsonArray();
        for (int i = 0; i < array.size(); i++) {
            String item = key + "[" + i + "]";
            positions.put(item, location(array.inputPositionOf(i)));
            if (array.get(i) instanceof TomlTable rule) {
                JsonObject entry = table(rule, "rules[].", item + ".", false);
                if (!entry.has("kind") && !entry.has("policy"))
                    error(item, "至少指定 kind 或 policy");
                rules.add(entry);
            } else {
                error(item, "需要规则表");
            }
        }
        return rules;
    }

    /// 命名表用原始键查找，避免把点号误作层级分隔符。
    private JsonObject namedEntries(@Nullable TomlTable named, String name, boolean shared) {
        JsonObject entries = new JsonObject();
        if (named != null) {
            for (String id : named.keySet()) {
                if (!safeName(id) || id.contains("@")) {
                    error(name, "名称必须是安全的单段目录名");
                    continue;
                }
                String entry = name + "." + id;
                positions.put(entry, location(named.inputPositionOf(List.of(id))));
                if (named.get(List.of(id)) instanceof TomlTable nested)
                    entries.add(id, table(nested, name + ".*.", entry + ".", shared));
                else
                    error(entry, "需要命名表");
            }
        }
        return entries;
    }

    /// 拒绝隐式类型转换与混合数组。
    private void scalar(JsonObject result, Field field, String name, String key, Object raw) {
        boolean valid = switch (field.type()) {
            case "string" -> raw instanceof String;
            case "boolean" -> raw instanceof Boolean;
            case "integer" -> raw instanceof Long;
            case "integer|string" -> raw.equals("auto") || raw instanceof Long n && n > 0;
            case "string[]" -> raw instanceof TomlArray a && a.toList().stream()
                    .allMatch(v -> v instanceof String s && !s.isBlank());
            default -> false;
        };
        if (!valid) {
            error(key, "类型或值错误，需要 " + field.type());
            return;
        }
        if (raw instanceof String s) {
            if ((name.equals("private_key_file") || name.equals("root") || name.equals("directory")
                    || name.endsWith("_file") || name.equals("storage_config"))
                    && (s.contains("PRIVATE KEY") || s.chars().anyMatch(Character::isISOControl)))
                error(key, "需要文件系统路径，不能直接填写密钥或控制字符");
            if (s.isBlank() && !name.equals("prefix"))
                error(key, "不能为空");
            else if (name.endsWith("_env") && !s.matches("[A-Za-z_][A-Za-z0-9_]*"))
                error(key, "需要环境变量名");
            else if (field.path().startsWith("storage.*.credentials.") && s.chars().anyMatch(Character::isISOControl))
                error(key, "COS 凭据不能包含控制字符");
            String choices = switch (field.path()) {
                case "game.loader" -> "legacyfabric|fabric|forge|cleanroom|neoforge|liteloader|quilt";
                case "rules[].kind" -> "config|resourcepack|shaderpack|script|other";
                case "rules[].policy" -> "managed|preserve|once";
                case "sources.verification" -> "metadata|probe";
                case "sources.strategy" -> "all|first";
                case "storage.*.type" -> "local|cos";
                case "targets.*.verification" -> "storage|public";
                case "upload.verification" -> "auto|full";
                default -> "";
            };
            if (!choices.isEmpty() && !s.matches(choices))
                error(key, "允许值为 " + choices);
            if (name.equals("prefix") && !s.isEmpty() && !relative(s.replaceFirst("/$", ""), false)
                    || name.equals("match") && !relative(s, true))
                error(key, "需要安全的相对路径");
        }
        if (raw instanceof Long n && (name.equals("config_version") && n != 1
                || key.startsWith("sources.") && (n < 0 || n > Integer.MAX_VALUE)
                || key.startsWith("verify.") && (n < 1 || n > Integer.MAX_VALUE)
                || key.startsWith("upload.") && (n > (name.endsWith("timeout_seconds") ? Integer.MAX_VALUE / 1000 : Integer.MAX_VALUE) || n < (name.equals("max_retries") ? 0 : 1))))
            error(key, "数值超出范围");
        if (raw instanceof TomlArray array) {
            @Unmodifiable List<Object> items = List.copyOf(array.toList());
            if (field.required() && items.isEmpty())
                error(key, "列表不能为空");
            if (name.equals("providers") && (!Set.of("modrinth", "curseforge").containsAll(items)
                    || new HashSet<>(items).size() != items.size()))
                error(key, "平台未知或重复");
            boolean glob = name.equals("exclude") || name.equals("force_local");
            if ((glob || name.equals("include") || name.equals("directories"))
                    && items.stream().anyMatch(item -> !relative(item.toString(), glob)))
                error(key, "需要使用 / 分隔的安全相对路径");
            result.add(name, GSON.toJsonTree(items));
        } else {
            result.add(name, GSON.toJsonTree(raw));
        }
    }

    /// 单个文件名不得指向父级、Windows 设备或其他路径。
    private static boolean safeName(String s) {
        return !s.isBlank() && !s.endsWith(".") && !s.endsWith(" ")
                && !s.matches("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?")
                && !s.matches("(?s).*[\\p{Cntrl}<>:\"/\\\\|?*].*");
    }

    /// 仅检查配置中的路径语法，实际链接与文件冲突交给扫描阶段。
    private static boolean relative(String value, boolean glob) {
        return Arrays.stream(value.split("/", -1)).allMatch(s -> safeName(glob ? s.replace('*', 'x') : s));
    }

    /// 合并项目、共享连接和命令参数。结果可能包含敏感路径，不能直接输出。
    public JsonObject load(Path file, Map<String, String> overrides, boolean publicOnly) {
        JsonObject config = read(file, false);
        if (!errors.isEmpty())
            return new JsonObject();
        mergeStorage(file, config.getAsJsonObject("publish"), config.getAsJsonObject("storage"));
        return validate(config, overrides, publicOnly);
    }

    /// 只读取调用方指定的两个交接文件，不解析归档自报的共享路径。保留本地存储原始路径供核对。
    JsonObject loadHandoff(Path file, Path shared) {
        JsonObject config = read(file, false);
        JsonObject connections = read(shared, true);
        if (!errors.isEmpty())
            return new JsonObject();
        if (!config.getAsJsonObject("storage").isEmpty())
            error("storage", "交接项目的存储连接必须独立保存");
        config.add("storage", connections.get("storage"));
        return validate(config, Map.of(), false);
    }

    /// 对普通项目和交接项目应用相同的字段约束及凭据隔离规则。
    private JsonObject validate(JsonObject config, Map<String, String> overrides, boolean publicOnly) {
        if (errors.isEmpty())
            settings.capture(config);
        JsonObject publish = config.getAsJsonObject("publish");
        JsonObject storage = config.getAsJsonObject("storage");
        JsonObject pack = config.getAsJsonObject("pack");
        if (pack.has("changelog") && pack.has("changelog_file"))
            error("pack.changelog_file", "与 pack.changelog 互斥");
        overrides.forEach((path, value) -> {
            positions.remove(path);
            int dot = path.indexOf('.');
            if (path.equals("pack.changelog_file"))
                pack.remove("changelog");
            var section = config.getAsJsonObject(path.substring(0, dot));
            if (path.startsWith("verify."))
                section.addProperty(path.substring(dot + 1), Integer.parseInt(value));
            else
                section.addProperty(path.substring(dot + 1), value);
        });
        JsonObject signing = config.getAsJsonObject("signing");
        if (signing.has("private_key_env") && signing.has("private_key_file")
                || !publicOnly && !signing.has("private_key_env") && !signing.has("private_key_file"))
            error("signing", "private_key_env 和 private_key_file 必须二选一");
        JsonObject mods = config.getAsJsonObject("mods");
        for (JsonElement id : mods.getAsJsonArray("optional")) {
            if (mods.getAsJsonArray("required").contains(id))
                error("mods.optional", "与 mods.required 存在重复 ID");
        }
        JsonObject sources = config.getAsJsonObject("sources");
        JsonObject curse = sources.getAsJsonObject("curseforge");
        if (sources.getAsJsonArray("providers").asList().stream().anyMatch(p -> p.getAsString().equals("curseforge"))
                && curse.get("enabled").getAsBoolean() && !curse.has("api_key_env"))
            warnings.add("sources.curseforge.api_key_env 未配置，无法查询 CurseForge");
        storage.asMap().forEach((id, entry) -> checkStorage(id, entry.getAsJsonObject()));
        JsonObject targets = config.getAsJsonObject("targets");
        if (!targets.has(publish.get("target").getAsString()))
            error("publish.target", "未定义该目标");
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        targets.asMap().forEach((id, entry) -> {
            JsonObject target = entry.getAsJsonObject();
            if (!names.add(id))
                error("targets." + id, "目标名大小写冲突");
            if (!storage.has(target.get("storage").getAsString()))
                error("targets." + id + ".storage", "未定义该连接");
            if (!directory(target.get("public_url").getAsString(), config.get("development").getAsBoolean()))
                error("targets." + id + ".public_url", "需要合法 HTTPS 订阅目录，保留尾斜杠");
        });
        if (!errors.isEmpty())
            return new JsonObject();
        return config;
    }

    /// COS 凭据已在校验时隔离，其余路径和引用在展示边界脱敏。
    public static JsonObject display(JsonObject config) {
        redact(config);
        return config;
    }

    /// 共享本地连接转为项目相对路径，防止误用当前进程目录。
    private void mergeStorage(Path file, JsonObject publish, JsonObject storage) {
        if (publish.has("storage_config")) {
            try {
                Path shared = file.resolveSibling(publish.get("storage_config").getAsString()).normalize();
                JsonObject extra = read(shared, true);
                if (errors.isEmpty() && extra.has("storage")) {
                    extra.getAsJsonObject("storage").asMap().forEach((id, value) -> {
                        if (storage.has(id)) {
                            error("storage." + id, "与共享连接重名");
                            return;
                        }
                        JsonObject connection = value.getAsJsonObject();
                        if (connection.has("root")) {
                            Path local = Path.of(connection.get("root").getAsString());
                            if (local.isAbsolute()) {
                                storage.add(id, connection);
                                return;
                            }
                            Path root = shared.resolveSibling(local).normalize();
                            connection.addProperty("root", Objects.requireNonNull(file.getParent()).relativize(root).toString().replace('\\', '/'));
                        }
                        storage.add(id, connection);
                    });
                }
            } catch (IllegalArgumentException e) {
                error("publish.storage_config", "共享配置或连接路径无效");
            }
        }
    }

    /// 后端专有字段互斥，主配置与共享文件使用相同的凭据规则。
    private void checkStorage(String id, JsonObject connection) {
        String path = "storage." + id;
        if (!connection.has("type"))
            return;
        if (connection.get("type").getAsString().equals("local")) {
            if (!connection.has("root") || connection.size() != 2)
                error(path, "local 仅允许 type 和必填的 root");
        } else {
            for (String key : List.of("region", "bucket", "credentials")) {
                if (!connection.has(key))
                    error(path + "." + key, "COS 必填字段");
            }
            if (connection.has("root"))
                error(path + ".root", "COS 不支持本地目录");
            if (connection.has("credentials"))
                checkCredentials(id, connection.getAsJsonObject("credentials"));
        }
    }

    /// 每个 COS 连接独立选择一组凭据。令牌也必须同源，绝不从另一组补齐。
    private void checkCredentials(String id, JsonObject fields) {
        String path = "storage." + id + ".credentials";
        boolean env = fields.keySet().stream().anyMatch(key -> key.endsWith("_env"));
        if (env && fields.keySet().stream().anyMatch(key -> !key.endsWith("_env"))) {
            error(path, "COS 凭据不能混用直接值和环境变量，临时令牌也必须使用同一种方式");
            return;
        }
        if (fields.isEmpty()) {
            error(path, "请填写 secret_id 和 secret_key，或 secret_id_env 和 secret_key_env");
            return;
        }
        String suffix = env ? "_env" : "";
        for (String key : List.of("secret_id" + suffix, "secret_key" + suffix)) {
            if (!fields.has(key)) {
                error(path + "." + key, "COS 必填字段");
                return;
            }
        }
        @Nullable JsonElement token = fields.get("session_token" + suffix);
        cosCredentials.put(id, new CosStorage.Credentials(fields.get("secret_id" + suffix).getAsString(),
                fields.get("secret_key" + suffix).getAsString(), token == null ? null : token.getAsString(), env));
        // 扫描、构建、日志与配置展示只接触脱敏后的配置树，保留字段名便于核对来源。
        fields.asMap().replaceAll((key, value) -> new com.google.gson.JsonPrimitive("***"));
    }

    /// 保留原始 URL 拼写，仅开发模式允许指定端口的 IPv4 回环地址。
    public static boolean directory(String text, boolean development) {
        try {
            URI uri = URI.create(text);
            return uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawQuery() == null
                    && uri.getRawFragment() == null && !uri.getRawAuthority().endsWith(":")
                    && uri.getPort() != 0 && uri.getPort() <= 65535
                    && uri.getRawPath().matches("/([A-Za-z0-9_-][A-Za-z0-9_.-]*/)+")
                    && ("https".equals(uri.getScheme()) || development && "http".equals(uri.getScheme())
                    && "127.0.0.1".equals(uri.getHost()) && uri.getPort() > 0);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /// 展示时遮盖密钥引用、自由文本、绝对路径和 URL 私有参数。
    private static void redact(JsonObject obj) {
        obj.asMap().replaceAll((key, value) -> {
            if (key.endsWith("_env") || key.equals("private_key_file") || key.equals("changelog"))
                return new com.google.gson.JsonPrimitive("***");
            if (value.isJsonObject())
                redact(value.getAsJsonObject());
            else if (value.isJsonArray()) {
                JsonArray copy = new JsonArray();
                for (JsonElement item : value.getAsJsonArray()) {
                    if (item.isJsonObject())
                        redact(item.getAsJsonObject());
                    copy.add(mask(item));
                }
                return copy;
            }
            return mask(value);
        });
    }

    /// 对可携带本机身份或查询参数的字符串整体遮盖。
    private static JsonElement mask(JsonElement value) {
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                && value.getAsString().matches("(?is)(/|[a-z]:|\\\\|.*[?@]|.*authorization|.*private key).*"))
            return new com.google.gson.JsonPrimitive("***");
        return value;
    }
}
