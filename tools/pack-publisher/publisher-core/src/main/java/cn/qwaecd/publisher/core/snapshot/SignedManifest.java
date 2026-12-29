package cn.qwaecd.publisher.core.snapshot;

import cn.qwaecd.publisher.core.scan.ScanPaths;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.*;
import java.time.OffsetDateTime;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;

/// 仅在外部公钥验签后构造。保留原始字节以供同序号复用和历史归档。
@NotNullByDefault
public record SignedManifest(byte @Unmodifiable [] raw, byte @Unmodifiable [] signature, JsonObject json, String hash) {
    /// 从目录读取一对有界文件，历史目录不要求同时保存内容对象。
    public static SignedManifest load(Path directory, List<PublicKey> keys, String url)
            throws IOException, GeneralSecurityException {
        byte @Unmodifiable [] raw = BoundedFiles.read(directory.resolve("manifest.json"), ManifestV1.LIMIT);
        byte @Unmodifiable [] sig = BoundedFiles.read(directory.resolve("manifest.json.sig"), 64);
        PackKeys.verify(keys, url, raw, sig);
        return new SignedManifest(raw, sig, parse(raw), digest(raw));
    }

    /// 统一使用小写十六进制。
    public static String digest(byte @Unmodifiable [] data) throws GeneralSecurityException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    /// 解析器只支持发布工具生成的完整 v1 快照。调用方负责区分未验签预览。
    public static JsonObject parse(byte @Unmodifiable [] raw) throws SignatureException {
        try {
            String text = UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
            try (var reader = new JsonReader(new StringReader(text))) {
                reader.setStrictness(Strictness.STRICT);
                checkKeys(reader, 0);
                require(reader.peek() == JsonToken.END_DOCUMENT);
            }
            JsonObject json = JsonParser.parseString(text).getAsJsonObject();
            require(number(json, "schemaVersion") == 1 && number(json, "revision") > 0);
            if (json.has("baseManifestSha256"))
                require(text(json, "baseManifestSha256").matches("[0-9a-f]{64}"));
            for (String key : List.of("id", "name", "version"))
                text(json, key);
            if (json.has("publishedAt"))
                OffsetDateTime.parse(text(json, "publishedAt"));
            if (json.has("changelog"))
                require(json.getAsJsonPrimitive("changelog").isString());
            var game = json.getAsJsonObject("game");
            text(game, "minecraft");
            var loader = game.getAsJsonObject("loader");
            require(text(loader, "type").matches("legacyfabric|fabric|forge|cleanroom|neoforge|liteloader|quilt"));
            text(loader, "version");
            var files = json.getAsJsonArray("files");
            require(!files.isEmpty());
            var paths = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            for (var item : files)
                validateFile(item.getAsJsonObject(), paths);
            for (String path : paths)
                for (int i = path.indexOf('/'); i >= 0; i = path.indexOf('/', i + 1))
                    require(!paths.contains(path.substring(0, i)));
            return json;
        } catch (RuntimeException | IOException e) {
            throw new SignatureException("INVALID_MANIFEST");
        }
    }

    /// 生成树之前拒绝重复字段和不合理的嵌套。
    private static void checkKeys(JsonReader reader, int depth) throws IOException, SignatureException {
        require(depth <= 16);
        switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                reader.beginObject();
                var keys = new HashSet<String>();
                while (reader.hasNext()) {
                    require(keys.add(reader.nextName()));
                    checkKeys(reader, depth + 1);
                }
                reader.endObject();
            }
            case BEGIN_ARRAY -> {
                reader.beginArray();
                while (reader.hasNext())
                    checkKeys(reader, depth + 1);
                reader.endArray();
            }
            default -> reader.skipValue();
        }
    }

    /// 验证路径、权限与来源的组合。外部来源不得带自托管副本。
    private static void validateFile(JsonObject file, Set<String> paths) throws SignatureException {
        String path = text(file, "path");
        require(ScanPaths.valid(path) && !ScanPaths.privateTarget(path) && paths.add(path));
        String kind = text(file, "kind");
        String policy = text(file, "policy");
        boolean mod = kind.equals("mod");
        require(kind.matches("mod|config|resourcepack|shaderpack|script|other") && policy.matches("managed|preserve|once"));
        if (mod) {
            require(policy.equals("managed") && paths.add(path + ".disabled") && !path.endsWith(".disabled"));
            require(file.getAsJsonPrimitive("required").isBoolean() && !file.getAsJsonArray("modIds").isEmpty());
            for (var id : file.getAsJsonArray("modIds"))
                require(id.getAsJsonPrimitive().isString() && !id.getAsString().isBlank());
        } else {
            require(!file.has("modIds") && !file.has("required"));
        }
        number(file, "size");
        String object = ManifestV1.object(text(file, "sha256"));
        var sources = file.getAsJsonArray("sources");
        require(!sources.isEmpty());
        for (var element : sources) {
            var source = element.getAsJsonObject();
            String type = text(source, "type");
            String url = text(source, "url");
            if (type.equals("http")) {
                require(sources.size() == 1 && url.equals(object) && !source.has("projectId")
                        && !source.has("fileId") && !source.has("versionId"));
            } else {
                require(mod);
                if (type.equals("curseforge")) {
                    require(!source.has("versionId"));
                    new PackSource(type, Long.toString(number(source, "projectId")), Long.toString(number(source, "fileId")), url);
                } else {
                    require(!source.has("fileId"));
                    new PackSource(type, text(source, "projectId"), text(source, "versionId"), url);
                }
            }
        }
    }

    /// 严格读取非负十进制整数，不接受字符串、浮点或指数形式。
    private static long number(JsonObject object, String key) throws SignatureException {
        var value = object.getAsJsonPrimitive(key);
        require(value.isNumber() && value.getAsString().matches("0|[1-9][0-9]*"));
        return Long.parseLong(value.getAsString());
    }

    /// 读取非空字符串。
    private static String text(JsonObject object, String key) throws SignatureException {
        var value = object.getAsJsonPrimitive(key);
        require(value.isString() && !value.getAsString().isBlank());
        return value.getAsString();
    }

    /// 不将不可信字段值写入异常。
    private static void require(boolean valid) throws SignatureException {
        if (!valid)
            throw new SignatureException("INVALID_MANIFEST");
    }

    /// 已签名序号。
    public long revision() {
        return json.get("revision").getAsLong();
    }

    /// 原始清单的父版本随签名跨机传递。首版及旧版工具生成的清单可能没有此字段。
    public @Nullable String baseHash() {
        return json.has("baseManifestSha256") ? json.get("baseManifestSha256").getAsString() : null;
    }

    /// 忽略自动生成的时间、序号和发布谱系，保留来源顺序及全部策略。
    public boolean sameContent(JsonObject proposed) {
        return business(json).equals(business(proposed));
    }

    /// 复制顶层，避免修改已验证快照。
    private static JsonObject business(JsonObject manifest) {
        JsonObject result = new JsonObject();
        manifest.asMap().forEach((key, value) -> {
            if (!key.equals("publishedAt") && !key.equals("revision") && !key.equals("baseManifestSha256"))
                result.add(key, value);
        });
        return result;
    }

    /// 仅忽略可由启动器切换的加载器版本。保留 Minecraft、加载器类型和所有扩展字段的原有约束。
    private static JsonObject fixedGame(JsonObject manifest) {
        var game = manifest.getAsJsonObject("game").deepCopy();
        var loader = game.getAsJsonObject("loader");
        switch (loader.get("type").getAsString()) {
            case "neoforge", "forge", "fabric" -> loader.remove("version");
        }
        return game;
    }

    /// 交接和同步在加载文件之前校验订阅身份，加载器换版遵守与构建相同的约束。
    public void checkIdentity(String id, String minecraft, String loader, String loaderVersion) throws VersionConflict {
        var config = new JsonObject();
        config.addProperty("id", id);
        var game = new JsonObject();
        game.addProperty("minecraft", minecraft);
        var component = new JsonObject();
        component.addProperty("type", loader);
        component.addProperty("version", loaderVersion);
        game.add("loader", component);
        config.add("game", game);
        compatible(config);
    }

    /// 历史遍历没有顺序，此处只比较固定身份。构建和发布另外检查序号及同序号原始字节。
    public void compatible(JsonObject next) throws VersionConflict {
        if (!json.get("id").equals(next.get("id")) || !fixedGame(json).equals(fixedGame(next)))
            throw new VersionConflict("IDENTITY_CONFLICT");
    }

    /// 已验签的目标加载器版本，按原始字符串展示。
    public String loaderVersion() {
        return json.getAsJsonObject("game").getAsJsonObject("loader").get("version").getAsString();
    }
}
