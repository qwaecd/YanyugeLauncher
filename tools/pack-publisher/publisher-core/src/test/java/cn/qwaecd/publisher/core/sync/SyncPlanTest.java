package cn.qwaecd.publisher.core.sync;

import cn.qwaecd.publisher.core.scan.ScanResult;
import cn.qwaecd.publisher.core.scan.ScanResult.Entry;
import cn.qwaecd.publisher.core.snapshot.SignedManifest;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/// 使用与签名、存储无关的合成文件索引验证模组对齐与诊断。
@NotNullByDefault
class SyncPlanTest {
    /// 同一文件可声明多个顶层模组 ID。
    private static Entry mod(String name, String @Unmodifiable ... ids) {
        return new Entry("mods/" + name + ".jar", "candidate", "LOCAL", "mod", "managed",
                1L, "hash", List.of(ids), true, "forge");
    }

    /// 只提供比较器读取的字段。
    private static SignedManifest manifest(@Unmodifiable List<Entry> mods) {
        var json = new JsonObject();
        json.add("files", new Gson().toJsonTree(mods));
        json.addProperty("name", "demo");
        json.addProperty("version", "1");
        var game = new JsonObject();
        var loader = new JsonObject();
        loader.addProperty("version", "1");
        game.add("loader", loader);
        json.add("game", game);
        return new SignedManifest(new byte[0], new byte[0], json, "hash");
    }

    /// 按共同版本、本地、团队的顺序比较。
    private static SyncPlan compare(@Unmodifiable List<Entry> base, @Unmodifiable List<Entry> local,
                                    @Unmodifiable List<Entry> remote) throws Exception {
        return SyncPlan.compare(manifest(base), manifest(remote), new ScanResult(local, List.of(), List.of()),
                "test", Set.of(), "demo", "1", "1", Set.of());
    }

    /// 同一次检查列出团队和共同版本各自的重复，不能误报本机。
    @Test
    void sources() {
        var a = mod("a", "alpha");
        var b = mod("b", "beta");
        var failure = assertThrows(VersionConflict.class, () -> compare(
                List.of(a, b, mod("old", "beta")), List.of(a, b), List.of(a, mod("next", "beta"), mod("new", "alpha"))));
        assertEquals("SYNC_MOD_CONFLICT", failure.getMessage());
        assertEquals(List.of(
                new VersionConflict.ModConflict(List.of("alpha"), false, List.of(a.path()),
                        List.of(a.path(), "mods/new.jar"), List.of(a.path())),
                new VersionConflict.ModConflict(List.of("beta"), false, List.of(b.path()),
                        List.of("mods/next.jar"), List.of(b.path(), "mods/old.jar"))), failure.modConflicts());
    }

    /// 拆分后的两个 ID 可能有相同或不同的排序首路径，均须展示两者和原 JAR。
    @Test
    void splitJar() {
        for (String name : List.of("a", "z")) {
            var bundle = mod(name, "alpha", "beta");
            var failure = assertThrows(VersionConflict.class, () -> compare(List.of(bundle), List.of(bundle),
                    List.of(mod("b", "alpha"), mod("c", "beta"))));
            assertEquals(List.of(new VersionConflict.ModConflict(List.of("alpha", "beta"), true,
                    List.of(bundle.path()), List.of("mods/b.jar", "mods/c.jar"), List.of(bundle.path()))),
                    failure.modConflicts());
        }
    }

    /// 旧路径被其他 ID 占用时，不得建议直接移走另一模组。
    @Test
    void reusedPath() {
        var before = mod("a", "alpha");
        var failure = assertThrows(VersionConflict.class, () -> compare(List.of(before),
                List.of(mod("a", "other"), mod("b", "alpha")), List.of(before)));
        assertTrue(failure.modConflicts().get(0).overlap());
    }

    /// 相同的旧重复文件仍按路径比较，正常升级改名仍只产生一项更新。
    @Test
    void compatiblePaths() throws Exception {
        var a = mod("a", "alpha");
        var b = mod("b", "alpha");
        @Unmodifiable List<Entry> both = List.of(a, b);
        assertTrue(compare(both, both, both).items().isEmpty());
        assertEquals(1, compare(both, List.of(a), List.of(a)).items().size());
        assertEquals(1, compare(List.of(a), List.of(a), List.of(b)).items().size());
    }

    /// 网页诊断不携带受保护路径或伪装成标识的本机路径。
    @Test
    void safeDetails() {
        var detail = new VersionConflict.ModConflict(List.of("D:/private/example"), false,
                List.of("../outside", "C:/mods/example.jar", ".publisher/private.jar", "mods/a.jar"),
                List.of(), List.of());
        assertEquals(List.of("mods/a.jar"), detail.local());
        assertFalse(detail.toString().contains("private"));
    }
}
