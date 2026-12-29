package cn.qwaecd.publisher.core.scan;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import org.tomlj.Toml;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeSet;
import java.util.zip.ZipFile;

/// 仅解析约定入口的顶层声明，不加载类、遍历依赖或解压到磁盘。
@NotNullByDefault
record ModMetadata(String loader, @Unmodifiable List<String> ids) {
    /// 单份元数据解压上限，超出时按不可识别处理。
    private static final int LIMIT = 4 * 1024 * 1024;

    /// 按加载器优先顺序选取首个存在的描述文件。
    static @Nullable ModMetadata read(Path path) {
        try (ZipFile zip = new ZipFile(path.toFile())) {
            for (String key : List.of("META-INF/neoforge.mods.toml", "META-INF/mods.toml",
                    "fabric.mod.json", "quilt.mod.json", "mcmod.info")) {
                @Nullable java.util.zip.ZipEntry entry = zip.getEntry(key);
                if (entry == null)
                    continue;
                try (var in = zip.getInputStream(entry)) {
                    byte @Unmodifiable [] bytes = in.readNBytes(LIMIT + 1);
                    if (bytes.length > LIMIT)
                        return null;
                    String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                    return parse(key, text);
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // 原始字节在解析前独立读取并校验。禁止向调用方泄漏解析器附带的原文。
        }
        return null;
    }

    /// 读到残缺声明时整份降级，避免遗漏同一个 JAR 内的必需 ID。
    private static @Nullable ModMetadata parse(String key, String text) throws IOException {
        var ids = new TreeSet<String>();
        String loader;
        if (key.endsWith(".toml")) {
            loader = key.contains("neoforge") ? "neoforge" : "forge";
            var toml = Toml.parse(text);
            if (toml.hasErrors())
                return null;
            @Nullable org.tomlj.TomlArray mods = toml.getArray("mods");
            if (mods == null)
                return null;
            for (int i = 0; i < mods.size(); i++) {
                @Nullable String id = mods.getTable(i).getString("modId");
                if (id == null)
                    return null;
                ids.add(id);
            }
        } else {
            JsonReader reader = new JsonReader(new StringReader(text));
            reader.setStrictness(Strictness.STRICT);
            JsonElement json = JsonParser.parseReader(reader);
            if (reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT)
                return null;
            if (key.equals("mcmod.info")) {
                loader = "legacyforge";
                @Nullable com.google.gson.JsonArray mods = json.isJsonArray() ? json.getAsJsonArray() : json.getAsJsonObject().getAsJsonArray("modList");
                if (mods == null)
                    return null;
                for (JsonElement mod : mods)
                    ids.add(id(mod.getAsJsonObject(), "modid"));
            } else if (key.equals("fabric.mod.json")) {
                loader = "fabric";
                ids.add(id(json.getAsJsonObject(), "id"));
            } else {
                loader = "quilt";
                ids.add(id(json.getAsJsonObject().getAsJsonObject("quilt_loader"), "id"));
            }
        }
        if (ids.isEmpty() || ids.stream().anyMatch(s -> s.isBlank() || s.contains("?") || s.contains("@") || s.chars().anyMatch(Character::isISOControl)))
            return null;
        return new ModMetadata(loader, List.copyOf(ids));
    }

    /// 不将数字或布尔值强转为 ID。
    private static String id(JsonObject obj, String name) {
        @Nullable com.google.gson.JsonPrimitive value = obj.getAsJsonPrimitive(name);
        if (value == null || !value.isString())
            throw new IllegalArgumentException();
        return value.getAsString();
    }
}
