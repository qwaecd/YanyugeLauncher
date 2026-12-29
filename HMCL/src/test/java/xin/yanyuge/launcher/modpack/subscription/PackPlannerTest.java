// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jackhuang.hmcl.game.GameInstanceID;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import xin.yanyuge.launcher.modpack.subscription.PackPlan.Change;
import xin.yanyuge.launcher.modpack.subscription.PackPlan.State;
import xin.yanyuge.launcher.modpack.publication.PackPublication;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// Signed, offline planning against the desktop layout with a real subscription and synthetic payloads.
@NotNullByDefault
class PackPlannerTest {
    /// Test-only signing context.
    private final KeyPair signer = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();

    /// Trust only this test's ephemeral key.
    private final PackTrust trust = PackTrust.development(List.of(
            Base64.getEncoder().encodeToString(signer.getPublic().getEncoded())), false);

    /// Registered isolated fixture.
    private final DefaultGameInstance instance;

    /// Canonical run directory.
    private final Path root;

    /// Construct a temporary repository with the desktop subscription layout.
    PackPlannerTest(@TempDir Path base) throws Exception {
        root = Files.createDirectories(base.resolve("versions/Fixture"));
        write("Fixture.json", """
                {"mainClass":"fixture.Main","root":true,"patches":[{"id":"game","version":"1.20.1"},{"id":"forge","version":"47"}]}""");
        var repository = new PackWorkspace(base.resolve("versions"));
        repository.refresh();
        instance = repository.getInstance(new GameInstanceID("Fixture"));
    }

    /// Write only fixture data before planning.
    private void write(String path, String content) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    /// A file with explicit policy and exact byte constraints.
    private static String file(String path, String policy, String value) {
        byte[] bytes = value.getBytes(UTF_8);
        return """
                {"path":"%s","kind":"config","policy":"%s","size":%d,"sha256":"%s",
                "sources":[{"type":"http","url":"files/data"}]}"""
                .formatted(path, policy, bytes.length, DigestUtils.digestToString("SHA-256", bytes));
    }

    /// Both IDs share the same archive and permission.
    private static String mod(String path, boolean required, String value) {
        return file(path, "managed", value).replace("\"config\"",
                "\"mod\",\"modIds\":[\"first\",\"second\"],\"required\":" + required);
    }

    /// Generate a signed publication without network access.
    private PackPublication release(int revision, String @Unmodifiable ... entries) throws Exception {
        return sign("""
                {"schemaVersion":1,"id":"fixture","name":"Pack","version":"v%d","revision":%d,
                "game":{"minecraft":"1.20.1","loader":{"type":"forge","version":"47"}},"files":[%s]}"""
                .formatted(revision, revision, String.join(",", entries)));
    }

    /// Bind the exact bytes to a non-default directory.
    private PackPublication sign(String json) throws Exception {
        URI directory = URI.create("https://example.invalid/pre-test/");
        Signature signature = Signature.getInstance("Ed25519");
        signature.initSign(signer.getPrivate());
        signature.update(("YanyugeServer/v1\n" + directory + "\n" + json).getBytes(UTF_8));
        return trust.verify(directory, json.getBytes(UTF_8), signature.sign());
    }

    /// Capture all directories and file contents, including the actual subscription.
    private @Unmodifiable Map<String, String> snapshot() throws IOException {
        var contents = new TreeMap<String, String>();
        try (var files = Files.walk(root)) {
            for (Path path : files.toList())
                contents.put(root.relativize(path).toString(), Files.isDirectory(path) ? "/" : Files.readString(path));
        }
        return Map.copyOf(contents);
    }

    /// Check read-only behavior for both successful and rejected comparisons.
    private PackPlan compare(PackPublication old, PackPublication next, State state) throws IOException {
        var store = new PackSubscriptions(instance, trust);
        store.saveInstalled(old, java.util.UUID.randomUUID(), state);
        var before = snapshot();
        try {
            return PackPlanner.plan(instance, trust, next, store.read().orElseThrow());
        } finally {
            assertEquals(before, snapshot());
        }
    }

    /// Missing and corrupt files are repaired even when no new publication exists.
    @Test
    void repairSameRevision() throws Exception {
        var old = release(5, file("a", "managed", "aaa"), file("b", "preserve", "b"),
                file("c", "once", "c"), file("d", "managed", "d"));
        write("a", "bad");
        write("d", "d");
        var plan = compare(old, old, State.EMPTY);
        assertEquals(List.of("a", "b"), plan.changes().stream().map(Change::path).toList());
        assertTrue(plan.changes().get(0).protect());
        assertNull(plan.changes().get(1).before());
        assertEquals(Set.of("c"), plan.next().initialized());
        assertThrows(UnsupportedOperationException.class, plan.changes()::clear);
    }

    /// Compare directly across skipped versions. Only modified managed removals need recovery copies.
    @Test
    void removeAndPreserve() throws Exception {
        var old = release(1, file("a", "managed", "old"), file("b", "preserve", "old"),
                file("c", "preserve", "old"), file("d", "once", "old"), file("e", "managed", "old"));
        write("a", "edit");
        write("b", "edit");
        write("c", "old");
        write("d", "old");
        write("e", "old");
        write("extra", "player");
        var plan = compare(old, release(9), State.EMPTY);
        assertEquals(List.of("a", "c", "e"), plan.changes().stream().map(Change::path).toList());
        assertTrue(plan.changes().stream().allMatch(change -> change.target() == null));
        assertEquals(List.of(true, false, false), plan.changes().stream().map(Change::protect).toList());
        assertTrue(plan.next().initialized().contains("d"));
    }

    /// Unedited preserve files follow the publisher, edited ones survive. Identical additions are adopted.
    @Test
    void replaceAndAdopt() throws Exception {
        var old = release(3, file("a", "preserve", "v3"), file("b", "preserve", "v3"));
        write("a", "v3");
        write("b", "edit");
        write("c", "local");
        var next = release(10, file("a", "preserve", "v1"), file("b", "preserve", "v1"),
                file("c", "managed", "local"), file("d", "managed", "new"));
        var changes = compare(old, next, State.EMPTY).changes();
        assertEquals(List.of("a", "d"), changes.stream().map(Change::path).toList());
        assertNotNull(changes.get(0).before());
        assertFalse(changes.get(0).protect());
        assertNull(changes.get(1).before());
    }

    /// Once paths retain history across removal and later reintroduction, including preexisting values.
    @Test
    void initializeOnlyOnce() throws Exception {
        write("existing", "user");
        var next = release(4, file("existing", "once", "default"), file("fresh", "once", "init"),
                file("returned", "once", "old"));
        var plan = compare(release(2), next, new State(Set.of("returned"), Set.of()));
        assertEquals(List.of("fresh"), plan.changes().stream().map(Change::path).toList());
        assertEquals(Set.of("existing", "fresh", "returned"), plan.next().initialized());
    }

    /// Replacing modpack.cfg cannot splice a later publication into an already read history.
    @Test
    void oneGenerationPerComparison() throws Exception {
        var store = new PackSubscriptions(instance, trust);
        var first = release(1);
        var second = release(2);
        var target = release(3, file("fresh", "once", "init"));
        store.saveInstalled(first, java.util.UUID.randomUUID(), new State(Set.of("fresh"), Set.of()));
        var saved = store.read().orElseThrow();
        store.saveInstalled(second, java.util.UUID.randomUUID(), State.EMPTY);
        var earlier = PackPlanner.plan(instance, trust, target, saved);
        assertEquals(first, earlier.installed());
        assertTrue(earlier.changes().isEmpty());
        var later = new PackUpdate(instance, trust, () -> false).plan(target);
        assertEquals(second, later.installed());
        assertEquals("fresh", later.changes().get(0).path());
    }

    /// The old optional archive may be renamed and lose its first ID without losing its disabled state.
    @Test
    void disabledRename() throws Exception {
        var old = release(1, mod("mods/a.jar", false, "jar"));
        var next = release(6, mod("mods/b.jar", false, "jar").replace("\"first\",", ""));
        write("mods/a.jar.disabled", "jar");
        write("mods/player.jar", "jar");
        var plan = compare(old, next, State.EMPTY);
        assertEquals(Set.of("second"), plan.next().disabledIds());
        assertEquals(2, plan.changes().size());
        assertEquals("mods/b.jar.disabled", plan.changes().get(0).path());
        assertEquals("mods/a.jar.disabled", plan.changes().get(0).reuseFrom());
        assertNull(plan.changes().get(1).target());
        assertEquals("mods/a.jar.disabled", plan.changes().get(1).path());
    }

    /// Required archives are re-enabled, while changed content also requires a recovery copy.
    @ParameterizedTest
    @ValueSource(strings = {"jar", "edit"})
    void enableRequired(String bytes) throws Exception {
        var old = release(1, mod("mods/a.jar", true, "jar"));
        write("mods/a.jar.disabled", bytes);
        var plan = compare(old, old, State.EMPTY);
        assertEquals("mods/a.jar", plan.changes().get(0).path());
        assertEquals(bytes.equals("jar") ? "mods/a.jar.disabled" : null, plan.changes().get(0).reuseFrom());
        assertEquals(bytes.equals("edit"), plan.changes().get(1).protect());
        assertTrue(plan.next().disabledIds().isEmpty());
    }

    /// Missing optional files use recorded preferences. A real enabled file wins over stale history.
    @Test
    void optionalPreference() throws Exception {
        var old = release(1, mod("mods/a.jar", false, "jar"));
        var state = new State(Set.of(), Set.of("second"));
        assertEquals("mods/a.jar.disabled", compare(old, old, state).changes().get(0).path());
        write("mods/a.jar", "jar");
        var enabled = compare(old, old, state);
        assertTrue(enabled.changes().isEmpty());
        assertTrue(enabled.next().disabledIds().isEmpty());
    }

    /// No duplicate-ID search or blanket disable across archives.
    @Test
    void separateArchives() throws Exception {
        var old = release(1, mod("mods/a.jar", false, "jar"), mod("mods/b.jar", false, "jar"));
        write("mods/a.jar.disabled", "jar");
        write("mods/b.jar", "jar");
        write("mods/extra.jar", "jar");
        assertTrue(compare(old, old, State.EMPTY).changes().isEmpty());
    }

    /// Two variants at a single managed location are ambiguous. Do not choose a victim.
    @Test
    void conflictingVariants() throws Exception {
        var old = release(1, mod("mods/a.jar", true, "jar"));
        write("mods/a.jar.disabled", "jar");
        write("mods/a.jar", "user");
        assertThrows(IOException.class, () -> compare(old, old, State.EMPTY));
    }

    /// An old signed path must not lead removal through a symlink or Windows junction.
    @Test
    void redirectedRemoval() throws Exception {
        Path outside = Files.createDirectory(root.resolveSibling("external"));
        Files.writeString(outside.resolve("data"), "private");
        try {
            Files.createSymbolicLink(root.resolve("redirect"), outside);
        } catch (IOException | UnsupportedOperationException e) {
            if (!System.getProperty("os.name").startsWith("Windows"))
                org.junit.jupiter.api.Assumptions.abort("Symbolic links unavailable");
            var junction = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                    "New-Item -ItemType Junction -Path redirect -Target (Resolve-Path ../external).Path -ErrorAction Stop")
                    .directory(root.toFile()).start();
            assertEquals(0, junction.waitFor());
        }
        var old = release(1, file("redirect/data", "managed", "old"));
        new PackSubscriptions(instance, trust).saveInstalled(old);
        var error = assertThrows(IOException.class, () -> new PackUpdate(instance, trust, () -> false).plan(release(2)));
        assertTrue(error.getMessage().contains("redirect/data"));
        assertEquals("private", Files.readString(outside.resolve("data")));
    }

    /// Re-publishing previous bytes at a higher revision is a valid operational rollback.
    @Test
    void republishEarlierContent() throws Exception {
        var old = release(7, file("config/a", "managed", "v7"));
        write("config/a", "v7");
        var next = sign(release(12, file("config/a", "managed", "v1")).json().replace("v12", "v1"));
        var plan = compare(old, next, State.EMPTY);
        assertEquals(12, plan.target().manifest().revision());
        assertEquals("v1", plan.target().manifest().version());
        assertEquals(1, plan.changes().size());
        assertFalse(plan.changes().get(0).protect());
    }

    /// Ignore model fields fabricated by a caller. Only the verified JSON can supply operations.
    @Test
    void reconstructSignedTarget() throws Exception {
        var old = release(1);
        var next = release(2);
        var forged = new PackPublication(next.directory(), next.json(), next.signature(),
                release(2, file("unexpected", "managed", "data")).manifest());
        assertTrue(compare(old, forged, State.EMPTY).changes().isEmpty());
        var tampered = new PackPublication(next.directory(), next.json() + " ", next.signature(), next.manifest());
        assertThrows(IOException.class, () -> compare(old, tampered, State.EMPTY));
    }

    /// A different unowned file blocks the whole plan even if earlier operations were valid.
    @ParameterizedTest
    @ValueSource(strings = {"managed", "preserve"})
    void rejectPlayerConflict(String policy) throws Exception {
        write("custom", "mine");
        var next = release(2, file("new", "managed", "new"), file("custom", policy, "pack"));
        var error = assertThrows(IOException.class, () -> compare(release(1), next, State.EMPTY));
        assertTrue(error.getMessage().contains("custom"));
    }

    /// A disabled alias, instance metadata or a parent file cannot become a payload target.
    @ParameterizedTest
    @ValueSource(strings = {"mods/a.jar.disabled", "modpack.cfg", "FIXTURE.jar", "Fixture.json", "parent/file"})
    void rejectUnsafeTarget(String path) throws Exception {
        write("parent", "file");
        var next = release(2, mod("mods/a.jar", false, "jar"), file(path, "managed", "payload"));
        assertThrows(IOException.class, () -> compare(release(1), next, State.EMPTY));
    }

    /// All successor checks apply at the planning boundary, independently of network fetching.
    @ParameterizedTest
    @ValueSource(strings = {"fixture", "1.20.1", "forge", "revision", "equal"})
    void incompatiblePublication(String field) throws Exception {
        var old = release(4);
        var next = switch (field) {
            case "revision" -> release(3);
            case "equal" -> sign(old.json() + " ");
            default -> sign(release(5).json().replace(field, field.equals("forge") ? "fabric" : "other"));
        };
        assertThrows(IOException.class, () -> compare(old, next, State.EMPTY));
    }

    /// IDs select policy within a signed path. Extra files with the same ID remain player-owned.
    @Test
    void permissions() throws Exception {
        var required = release(1, mod("mods/a.jar", true, "jar")).manifest();
        var optional = release(2, mod("mods/a.jar", false, "jar")).manifest();
        var rule = PackModPolicy.resolve(required, "mods/a.jar.disabled", "second");
        assertFalse(rule.canDisable());
        assertFalse(rule.canRemoveOrReplace());
        assertTrue(PackModPolicy.resolve(optional, "mods/a.jar", "first").canDisable());
        assertFalse(PackModPolicy.resolve(optional, "mods/a.jar", "second").canRemoveOrReplace());
        assertEquals(PackModPolicy.PLAYER, PackModPolicy.resolve(required, "mods/other.jar", "first"));
        assertEquals(PackModPolicy.PLAYER, PackModPolicy.resolve(required, "mods/a.jar", "unrelated"));
    }
}
