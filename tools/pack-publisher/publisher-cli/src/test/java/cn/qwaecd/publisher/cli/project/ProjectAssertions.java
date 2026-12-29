package cn.qwaecd.publisher.cli.project;

import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/// 跨入口测试使用的包内断言，正式接口无需公开连接凭据和字段表。
@NotNullByDefault
public final class ProjectAssertions {
    /// 仅用于测试临时项目。
    private ProjectAssertions() {
    }

    /// 命令输出必须完整反映每个受支持配置项。
    public static void schema(JsonObject schema) {
        var fields = schema.getAsJsonArray("fields");
        assertEquals(Field.ALL.size(), fields.size());
        for (int i = 0; i < fields.size(); i++) {
            Field expected = Field.ALL.get(i);
            var field = fields.get(i).getAsJsonObject();
            assertEquals(expected.path(), field.get("path").getAsString());
            assertEquals(expected.fallback() != null, field.has("default"));
            assertFalse(field.get("description").getAsString().isBlank());
        }
    }

    /// 检查两种凭据来源与配置显示树分离。
    public static void credentials(Path file) {
        var config = new Configuration();
        var parsed = config.load(file, java.util.Map.of(), false);
        assertTrue(config.errors.isEmpty());
        assertFalse(parsed.toString().contains("PRIVATE_SENTINEL"));
        var direct = config.cosCredentials("cloud");
        assertFalse(direct.fromEnvironment());
        assertEquals("PRIVATE_SENTINEL_ID", direct.secretId());
        assertEquals("PRIVATE_SENTINEL_KEY+/", direct.secretKey());
        assertEquals("PRIVATE_SENTINEL_TOKEN=", direct.sessionToken());
        assertTrue(config.cosCredentials("other").fromEnvironment());
        assertEquals("PRIVATE_SENTINEL_TOKEN_ENV", config.cosCredentials("other").sessionToken());
    }
}
