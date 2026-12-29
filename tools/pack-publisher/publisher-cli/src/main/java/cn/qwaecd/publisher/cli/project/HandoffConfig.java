package cn.qwaecd.publisher.cli.project;

import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.storage.CosStorage;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.ToNumberPolicy;
import org.jetbrains.annotations.NotNullByDefault;
import org.tomlj.Toml;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;

import static java.nio.charset.StandardCharsets.UTF_8;

/// 交接项目的两个 UTF-8 配置文件。调用方写入加密流后应立即关闭，清除字节数组中的凭据。
@NotNullByDefault
record HandoffConfig(byte[] project, byte[] storage) implements AutoCloseable {
    /// 转换为 TOML 写入器接受的普通表，保留 64 位整数序号和其他字段类型。
    private static final Gson GSON = new GsonBuilder().setObjectToNumberStrategy(ToNumberPolicy.LONG_OR_DOUBLE).create();
    /// 主配置引用的唯一共享文件。
    private static final String STORAGE = "./secrets/storage.toml";
    /// 私钥位置独立于发件人的文件名和环境变量。
    private static final String PRIVATE = "./secrets/private.der";

    /// 只携带选中目标、对应连接和完整的公钥信任列表。绝不序列化原始 TOML 或修改正在使用的配置。
    static HandoffConfig create(JsonObject config, Configuration connections) throws IOException {
        JsonObject project = config.deepCopy();
        JsonObject publish = project.getAsJsonObject("publish");
        publish.addProperty("storage_config", STORAGE);
        String name = publish.get("target").getAsString();
        JsonObject target = project.getAsJsonObject("targets").getAsJsonObject(name);
        JsonObject selected = new JsonObject();
        selected.add(name, target);
        project.add("targets", selected);

        project.getAsJsonObject("input").addProperty("root", "./client");
        project.getAsJsonObject("output").addProperty("directory", "./dist");
        JsonObject pack = project.getAsJsonObject("pack");
        if (pack.has("changelog_file"))
            pack.addProperty("changelog_file", "./changelog.txt");
        JsonObject signing = project.getAsJsonObject("signing");
        signing.remove("private_key_env");
        signing.addProperty("private_key_file", PRIVATE);
        signing.add("trusted_public_keys", publicFiles(signing.getAsJsonArray("trusted_public_keys").size()));

        String id = target.get("storage").getAsString();
        JsonObject connection = project.remove("storage").getAsJsonObject().getAsJsonObject(id);
        if (connection.get("type").getAsString().equals("local")) {
            // 以 secrets/storage.toml 为基准，解析到新项目内的 staging。
            connection.addProperty("root", "../staging");
        } else {
            var credentials = connections.cosCredentials(id).materialize();
            checkCredentials(credentials);
            var fields = new JsonObject();
            fields.addProperty("secret_id", credentials.secretId());
            fields.addProperty("secret_key", credentials.secretKey());
            if (credentials.sessionToken() != null)
                fields.addProperty("session_token", credentials.sessionToken());
            connection.add("credentials", fields);
        }
        var shared = new JsonObject();
        var storage = new JsonObject();
        storage.add(id, connection);
        shared.add("storage", storage);
        return new HandoffConfig(encode(project), encode(shared));
    }

    /// 由 Tomlj 转义表名、字符串及规则数组，避免把配置值当成 TOML 语法拼接。
    private static byte[] encode(JsonObject data) {
        return Toml.toToml(GSON.fromJson(data, Object.class)).getBytes(UTF_8);
    }

    /// 固定编号保留公钥顺序，防止归档提供绝对路径或跨目录引用。
    private static JsonArray publicFiles(int count) {
        var files = new JsonArray(count);
        for (int index = 0; index < count; index++)
            files.add("./secrets/public-" + index + ".der");
        return files;
    }

    /// 交接必须包含可独立使用的凭据，禁止将脱敏占位符或接收端环境变量当成凭据。
    private static void checkCredentials(CosStorage.Credentials credentials) throws IOException {
        if (credentials.fromEnvironment() || invalid(credentials.secretId()) || invalid(credentials.secretKey())
                || credentials.sessionToken() != null && invalid(credentials.sessionToken()))
            throw new IOException("HANDOFF_CREDENTIALS");
    }

    /// 从环境读取的值也必须符合直接填写凭据的约束。
    private static boolean invalid(String value) {
        return value.equals("***") || value.isBlank() || value.chars().anyMatch(Character::isISOControl);
    }

    /// 在访问归档声明的输入、说明或密钥之前，核对所有路径和单目标约束。返回脱敏的项目配置。
    static JsonObject validate(Path base) throws IOException {
        Path file = base.resolve("publisher.toml");
        Path shared = base.resolve(STORAGE).normalize();
        if (!ScanPaths.check(file).isRegularFile() || !ScanPaths.check(shared).isRegularFile())
            throw new IOException("HANDOFF_CONFIG");
        var connections = new Configuration();
        JsonObject config = connections.loadHandoff(file, shared);
        if (!connections.errors.isEmpty())
            throw new IOException("HANDOFF_CONFIG");
        JsonObject publish = config.getAsJsonObject("publish");
        JsonObject pack = config.getAsJsonObject("pack");
        JsonObject signing = config.getAsJsonObject("signing");
        JsonArray keys = signing.getAsJsonArray("trusted_public_keys");
        if (config.getAsJsonObject("targets").size() != 1 || config.getAsJsonObject("storage").size() != 1
                || !publish.has("storage_config") || !STORAGE.equals(publish.get("storage_config").getAsString())
                || !"./client".equals(config.getAsJsonObject("input").get("root").getAsString())
                || !"./dist".equals(config.getAsJsonObject("output").get("directory").getAsString())
                || pack.has("changelog_file") && !"./changelog.txt".equals(pack.get("changelog_file").getAsString())
                || !signing.has("private_key_file") || !PRIVATE.equals(signing.get("private_key_file").getAsString())
                || !publicFiles(keys.size()).equals(keys))
            throw new IOException("HANDOFF_CONFIG");

        String name = publish.get("target").getAsString();
        String id = config.getAsJsonObject("targets").getAsJsonObject(name).get("storage").getAsString();
        JsonObject connection = config.getAsJsonObject("storage").getAsJsonObject(id);
        if (connection.get("type").getAsString().equals("local")) {
            if (!"../staging".equals(connection.get("root").getAsString()))
                throw new IOException("HANDOFF_CONFIG");
            connection.addProperty("root", "staging");
        } else {
            checkCredentials(connections.cosCredentials(id));
        }
        return config;
    }

    /// 擦除两个待写文件的可变缓冲区。
    @Override
    public void close() {
        Arrays.fill(project, (byte) 0);
        Arrays.fill(storage, (byte) 0);
    }
}
