package cn.qwaecd.publisher.core.snapshot;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static java.nio.charset.StandardCharsets.UTF_8;

/// v1 固定字段顺序的紧凑编码器，不将报告和配置对象直接序列化。
@NotNullByDefault
public final class ManifestV1 {
    /// 单个清单最大字节数。
    public static final int LIMIT = 4 * 1024 * 1024;

    /// 禁止格式化或 HTML 转义影响签名字节。
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();

    /// 仅提供协议转换。
    private ManifestV1() {
    }

    /// 自托管对象的唯一相对路径。
    public static String object(String hash) {
        if (!hash.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException();
        return "files/sha256/" + hash.substring(0, 2) + "/" + hash;
    }

    /// 从扫描快照生成一次签名字节。
    public static byte @Unmodifiable [] encode(BuildRequest request, Map<String, List<PackSource>> sources, long revision,
                                        @Nullable String baseHash) throws IOException {
        JsonObject manifest = new JsonObject();
        manifest.addProperty("schemaVersion", 1);
        manifest.addProperty("id", request.id());
        manifest.addProperty("name", request.name());
        manifest.addProperty("version", request.version());
        manifest.addProperty("revision", revision);
        if (baseHash != null)
            manifest.addProperty("baseManifestSha256", baseHash);
        manifest.addProperty("publishedAt", Instant.now().toString());
        if (request.changelog() != null)
            manifest.addProperty("changelog", request.changelog());
        JsonObject game = new JsonObject();
        game.addProperty("minecraft", request.minecraft());
        JsonObject loader = new JsonObject();
        loader.addProperty("type", request.loader());
        loader.addProperty("version", request.loaderVersion());
        game.add("loader", loader);
        manifest.add("game", game);
        JsonArray files = new JsonArray();
        for (var entry : request.scan().files()) {
            if (!entry.status().equals("candidate"))
                continue;
            JsonObject file = new JsonObject();
            file.addProperty("path", entry.path());
            file.addProperty("kind", entry.kind());
            if (entry.modIds() != null) {
                file.add("modIds", JSON.toJsonTree(entry.modIds()));
                file.addProperty("required", entry.required());
            }
            file.addProperty("policy", entry.policy());
            file.addProperty("size", entry.size());
            file.addProperty("sha256", entry.sha256());
            JsonArray links = new JsonArray();
            for (PackSource source : sources.getOrDefault(entry.path(), List.of())) {
                JsonObject link = new JsonObject();
                link.addProperty("type", source.type());
                if (source.type().equals("curseforge")) {
                    link.addProperty("projectId", Integer.parseInt(source.projectId()));
                    link.addProperty("fileId", Integer.parseInt(source.fileId()));
                } else {
                    link.addProperty("projectId", source.projectId());
                    link.addProperty("versionId", source.fileId());
                }
                link.addProperty("url", source.url());
                links.add(link);
            }
            if (links.isEmpty()) {
                JsonObject local = new JsonObject();
                local.addProperty("type", "http");
                local.addProperty("url", object(Objects.requireNonNull(entry.sha256())));
                links.add(local);
            }
            file.add("sources", links);
            files.add(file);
        }
        manifest.add("files", files);
        byte @Unmodifiable [] raw = JSON.toJson(manifest).getBytes(UTF_8);
        if (files.isEmpty() || raw.length > LIMIT || revision < 1 || !request.scan().errors().isEmpty())
            throw new IOException("INVALID_SNAPSHOT");
        return raw;
    }
}
