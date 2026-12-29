// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.addon.mod.LocalModFile;
import org.jackhuang.hmcl.download.DefaultCacheRepository;
import org.jackhuang.hmcl.download.DefaultDependencyManager;
import org.jackhuang.hmcl.download.DownloadCandidates;
import org.jackhuang.hmcl.download.DownloadProvider;
import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jackhuang.hmcl.game.GameInstanceID;
import org.jackhuang.hmcl.task.TaskExecutor;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import xin.yanyuge.launcher.modpack.subscription.PackModAccess.Action;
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
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// Real file moves, cache hits, signed subscriptions and simulated interruptions in isolated instances.
@NotNullByDefault
class PackUpdateTest {
    /// A fatal interruption skips in-process rollback but releases the test process lock.
    @NotNullByDefault
    private static final class InterruptedUpdate extends Error {
    }

    /// Never contact remote hosts on a cache miss.
    @NotNullByDefault
    private static final class Offline extends DownloadProvider {
        /// Exhaust all download candidates.
        @Override
        public DownloadCandidates getDownloadCandidates(String url) {
            return DownloadCandidates.of(List.of());
        }
    }

    /// Ephemeral publisher.
    private final KeyPair key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();

    /// Trust this test only.
    private final PackTrust trust = PackTrust.development(List.of(
            Base64.getEncoder().encodeToString(key.getPublic().getEncoded())), false);

    /// Isolated run directory.
    private final Path root;

    /// Transaction home for postconditions.
    private final Path home;

    /// Fixture instance with HMCL's desktop layout.
    private final DefaultGameInstance instance;

    /// Offline dependency manager.
    private final DefaultDependencyManager manager;

    /// Atomic subscription record.
    private final PackSubscriptions store;

    /// P4 publication without extra state.
    private final PackPublication old;

    /// Higher revision replacing, adding and removing files.
    private final PackPublication next;

    /// A new real repository and temporary cache for each scenario.
    PackUpdateTest(@TempDir Path base) throws Exception {
        root = Files.createDirectories(base.resolve("versions/Test"));
        home = root.resolve(".hmcl/state/yanyuge-pack");
        Files.writeString(root.resolve("Test.json"), """
                {"mainClass":"fixture.Main","root":true,"patches":[{"id":"game","version":"1.20.1"},{"id":"forge","version":"47"}]}""");
        Files.writeString(root.resolve("edited"), "player");
        Files.writeString(root.resolve("obsolete"), "old");
        Files.writeString(root.resolve("unrelated"), "user");
        var repository = new PackWorkspace(base.resolve("versions"));
        repository.refresh();
        instance = repository.getInstance(new GameInstanceID("Test"));
        var cache = new DefaultCacheRepository(base.resolve("cache"));
        manager = new DefaultDependencyManager(repository, new Offline(), cache);
        for (String value : List.of("new", "init", "old")) {
            Path source = Files.writeString(base.resolve(value), value);
            cache.cacheFile(source, "SHA-256", DigestUtils.digestToString("SHA-256", source));
        }
        old = release(1, file("edited", "old"), file("obsolete", "old"));
        next = release(3, file("edited", "new"), file("config/first", "init").replace("managed", "once"));
        store = new PackSubscriptions(instance, trust);
        store.saveInstalled(old);
    }

    /// Signed file with one offline source.
    private static String file(String path, String value) {
        return """
                {"path":"%s","kind":"config","policy":"managed","size":%d,"sha256":"%s",
                "sources":[{"type":"http","url":"files/data"}]}"""
                .formatted(path, value.length(), DigestUtils.digestToString("SHA-256", value.getBytes(UTF_8)));
    }

    /// Sign exactly the publication bytes used by recovery.
    private PackPublication release(int revision, String @Unmodifiable ... files) throws Exception {
        return pinned(revision, "47", files);
    }

    /// Sign the component and payload as one snapshot with an independent revision.
    private PackPublication pinned(int revision, String version, String @Unmodifiable ... files) throws Exception {
        URI directory = URI.create("https://example.invalid/main/");
        byte @Unmodifiable [] bytes = """
                {"schemaVersion":1,"id":"fixture","name":"Pack","version":"v%d","revision":%d,
                "game":{"minecraft":"1.20.1","loader":{"type":"forge","version":"%s"}},"files":[%s]}"""
                .formatted(revision, revision, version, String.join(",", files)).getBytes(UTF_8);
        Signature signature = Signature.getInstance("Ed25519");
        signature.initSign(key.getPrivate());
        signature.update(("YanyugeServer/v1\n" + directory + "\n").getBytes(UTF_8));
        signature.update(bytes);
        return trust.verify(directory, bytes, signature.sign());
    }

    /// Recreate the service with no retained in-memory transaction state.
    private PackUpdate service() {
        return new PackUpdate(instance, trust, () -> false);
    }

    /// Supply the new patch while retaining the cache containing the file delta.
    private DefaultDependencyManager components(PackPublication target) {
        var provider = PackLoaderTest.manager(instance, target.manifest().game()).getDownloadProvider();
        return new DefaultDependencyManager(instance.getRepository(), provider, manager.getCacheRepository());
    }

    /// Restart from the on-disk JSON, even at the instruction immediately after exchanging metadata.
    @ParameterizedTest
    @ValueSource(strings = {"loader-staged", "active", "placed", "loader-placed", "verified", "committed"})
    void loaderRestart(String boundary) throws Exception {
        String original = Files.readString(instance.getManifestFile());
        var target = pinned(5, "47.3.0", file("edited", "new"));
        var update = new PackUpdate(instance, trust, () -> false, (step, index) -> {
            if (step.equals(boundary))
                throw new InterruptedUpdate();
        });
        assertThrows(InterruptedUpdate.class, () -> update.apply(components(target), update.plan(target)).run());
        instance.getRepository().refresh();
        var restarted = instance.getRepository().getInstance(instance.getId());
        var game = new PackGame();
        var check = new PackCheck(restarted, manager, () -> trust, game);
        assertEquals(PackCheck.Result.LAUNCH, check.run(false).run(), check::message);
        game.release();
        var admitted = check.instance();
        assertSame(instance.getRepository().getInstance(instance.getId()), admitted);
        new PackUpdate(admitted, trust, () -> false).recover();
        if (boundary.equals("committed")) {
            clean();
            assertEquals(target, store.load().orElseThrow());
            assertEquals("47.3.0", PackLoader.installed(admitted, target.manifest().game()));
            assertEquals("new", Files.readString(root.resolve("edited")));
            assertTrue(Files.notExists(root.resolve("obsolete")));
        } else {
            unchanged();
            assertEquals("47", PackLoader.installed(admitted, old.manifest().game()));
            assertEquals(original, Files.readString(admitted.getManifestFile()));
        }
    }

    /// Ordinary cancellation after swapping metadata must restore the original bytes and snapshot immediately.
    @Test
    void cancelLoader() throws Exception {
        var target = pinned(3, "47.2.0", file("edited", "new"));
        var update = new PackUpdate(instance, trust, () -> false, (step, index) -> {
            if ("verified".equals(step))
                throw new CancellationException();
        });
        assertThrows(CancellationException.class, () -> update.apply(components(target), update.plan(target)).run());
        unchanged();
        var restored = instance.getRepository().getInstance(instance.getId());
        assertEquals("47", PackLoader.installed(restored, old.manifest().game()));
    }

    /// A later player edit blocks rollback and must leave the recovery materials untouched.
    @Test
    void loaderRecoveryConflict() throws Exception {
        var target = pinned(2, "47.1.0", file("edited", "new"));
        var update = new PackUpdate(instance, trust, () -> false, (step, index) -> {
            if ("loader-placed".equals(step))
                throw new InterruptedUpdate();
        });
        assertThrows(InterruptedUpdate.class, () -> update.apply(components(target), update.plan(target)).run());
        Path live = instance.getManifestFile();
        String replaced = Files.readString(live);
        Files.writeString(live, replaced + " ");
        var check = new PackCheck(instance, manager, () -> trust, new PackGame());
        assertEquals(PackCheck.Result.REPAIR, check.run(false).run());
        assertEquals(replaced + " ", Files.readString(live));
        assertTrue(Files.isRegularFile(home.resolve("active/old-instance.json")));
        Files.writeString(live, replaced);
        service().recover();
        unchanged();
    }

    /// Crash at a named boundary, then return control without running normal rollback.
    private void crash(String boundary, PackPublication target) {
        var update = new PackUpdate(instance, trust, () -> false, (step, index) -> {
            if ((step + index).equals(boundary))
                throw new InterruptedUpdate();
        });
        assertThrows(InterruptedUpdate.class, () -> update.apply(manager, update.plan(target)).run());
    }

    /// No pending records and no unrelated data loss.
    private void clean() throws IOException {
        assertTrue(Files.notExists(home.resolve("active")));
        assertTrue(Files.notExists(home.resolve("scratch")));
        assertEquals("user", Files.readString(root.resolve("unrelated")));
    }

    /// A failed update must preserve player edits and the previous signed publication.
    private void unchanged() throws IOException {
        clean();
        assertEquals(old, store.load().orElseThrow());
        assertEquals(PackPlan.State.EMPTY, store.read().orElseThrow().state());
        assertEquals("player", Files.readString(root.resolve("edited")));
        assertEquals("old", Files.readString(root.resolve("obsolete")));
        assertTrue(Files.notExists(root.resolve("config/first")));
    }

    /// Verify both the active snapshot and the persistent recovery copy.
    private void committed() throws IOException {
        clean();
        var installed = store.read().orElseThrow();
        assertEquals(next, installed.publication());
        assertEquals(Set.of("config/first"), installed.state().initialized());
        assertEquals("new", Files.readString(root.resolve("edited")));
        assertEquals("init", Files.readString(root.resolve("config/first")));
        assertTrue(Files.notExists(root.resolve("obsolete")));
        assertEquals("player", Files.readString(home.resolve("recovery/" + installed.transaction() + "/edited")));
    }

    /// Real HMCL asynchronous task execution commits state and keeps protected originals.
    @Test
    void success() throws Exception {
        var update = service();
        assertTrue(update.apply(manager, update.plan(next)).executor().test());
        committed();
        Files.delete(root.resolve("config/first"));
        var empty = release(4, file("edited", "new"));
        update.apply(manager, update.plan(empty)).run();
        var returned = release(5, file("edited", "new"), file("config/first", "init").replace("managed", "once"));
        assertTrue(service().plan(returned).changes().isEmpty());
    }

    /// Interrupt before and after each kind of move and the atomic publication.
    @ParameterizedTest
    @ValueSource(strings = {"prepared-1", "staged0", "staged1", "active-1", "backed-up0", "placed0",
            "placed1", "backed-up2", "verified-1", "committed-1"})
    void restart(String boundary) throws Exception {
        crash(boundary, next);
        service().recover();
        service().recover();
        if (boundary.equals("committed-1"))
            committed();
        else
            unchanged();
    }

    /// Even the same signed revision has an unambiguous commit decision.
    @ParameterizedTest
    @ValueSource(strings = {"verified-1", "committed-1"})
    void sameRevision(String boundary) throws Exception {
        crash(boundary, old);
        service().recover();
        if (boundary.equals("verified-1")) {
            unchanged();
        } else {
            clean();
            assertEquals("old", Files.readString(root.resolve("edited")));
            assertNotNull(store.read().orElseThrow().transaction());
        }
    }

    /// A second interruption during reverse traversal must not replay completed operations.
    @Test
    void interruptedRestore() throws Exception {
        crash("verified-1", next);
        var repair = new PackUpdate(instance, trust, () -> false, (step, index) -> {
            if (step.equals("restored") && index == 1)
                throw new InterruptedUpdate();
        });
        assertThrows(InterruptedUpdate.class, repair::recover);
        service().recover();
        service().recover();
        unchanged();
    }

    /// A staging miss after another successful download must not mutate the run tree.
    @Test
    void offline() throws Exception {
        var target = release(4, file("edited", "new"), file("missing", "unavailable"));
        var update = service();
        assertThrows(IOException.class, () -> update.apply(manager, update.plan(target)).run());
        unchanged();
    }

    /// Model filesystem failures and user cancellation during application.
    @ParameterizedTest
    @ValueSource(strings = {"staged", "backed-up", "placed", "verified"})
    void failure(String boundary) throws Exception {
        var update = new PackUpdate(instance, trust, () -> false, (step, index) -> {
            if (step.equals(boundary)) {
                if (step.equals("placed"))
                    throw new CancellationException();
                throw new IOException(step.equals("backed-up") ? "file busy" : "disk full");
            }
        });
        if (boundary.equals("placed"))
            assertThrows(CancellationException.class, () -> update.apply(manager, update.plan(next)).run());
        else
            assertThrows(IOException.class, () -> update.apply(manager, update.plan(next)).run());
        unchanged();
    }

    /// Competing launches and updates cannot acquire a second lease.
    @Test
    void runningAndBusy() throws Exception {
        var update = service();
        var plan = update.plan(next);
        var busy = new PackUpdate(instance, trust, () -> true);
        assertThrows(IOException.class, () -> busy.apply(manager, plan).run());
        try (var lease = update.acquireGameLease()) {
            assertThrows(IOException.class, () -> update.apply(manager, plan).run());
        }
        unchanged();
    }

    /// Re-derive plans rather than accepting externally supplied deletion instructions.
    @Test
    void staleOrForgedPlan() throws Exception {
        var update = service();
        var plan = update.plan(next);
        var forged = new PackPlan(old, next, List.of(new PackPlan.Change("unrelated", null, null, null, false)), plan.next(), plan.loader(),
                plan.previous(), plan.transaction());
        assertThrows(IOException.class, () -> update.apply(manager, forged).run());
        Files.writeString(root.resolve("edited"), "later");
        assertThrows(IOException.class, () -> update.apply(manager, plan).run());
        assertEquals("later", Files.readString(root.resolve("edited")));
        assertEquals(old, store.load().orElseThrow());
        clean();
    }

    /// A re-commit can invalidate consent without changing a single file or the signed revision.
    @Test
    void replacedSubscriptionInvalidatesReview() throws Exception {
        var update = service();
        var reviewed = update.plan(next);
        store.saveInstalled(old, java.util.UUID.randomUUID(), reviewed.previous());
        assertThrows(IOException.class, () -> update.apply(manager, reviewed).run());
        assertEquals(old, store.load().orElseThrow());
        assertEquals("player", Files.readString(root.resolve("edited")));
        clean();
    }

    /// Refuse to overwrite an intervening edit. Keep the original recoverable and block launch.
    @Test
    void recoveryConflict() throws Exception {
        crash("placed0", next);
        Files.writeString(root.resolve("edited"), "later");
        assertThrows(IOException.class, service()::recover);
        assertThrows(IOException.class, service()::acquireGameLease);
        assertEquals("later", Files.readString(root.resolve("edited")));
        assertEquals("player", Files.readString(home.resolve("active/keep/edited")));
        Files.writeString(root.resolve("edited"), "new");
        service().recover();
        unchanged();
    }

    /// Cancel through HMCL itself, after the first live write.
    @Test
    void cancelExecutor() throws Exception {
        var executor = new AtomicReference<TaskExecutor>();
        var update = new PackUpdate(instance, trust, () -> false, (step, index) -> {
            if (step.equals("placed"))
                executor.get().cancel();
        });
        executor.set(update.apply(manager, update.plan(next)).executor());
        assertFalse(executor.get().test());
        assertTrue(executor.get().isCancelled());
        unchanged();
    }

    /// Recovery failure supersedes cancellation and leaves the only original available.
    @Test
    void blockedRollback() throws Exception {
        var update = new PackUpdate(instance, trust, () -> false, (step, index) -> {
            if (step.equals("placed")) {
                Files.writeString(root.resolve("edited"), "later");
                throw new CancellationException();
            }
        });
        assertThrows(PackUpdate.RecoveryException.class, () -> update.apply(manager, update.plan(next)).run());
        assertEquals("player", Files.readString(home.resolve("active/keep/edited")));
        assertEquals("later", Files.readString(root.resolve("edited")));
        assertEquals(old, store.load().orElseThrow());
    }

    /// A damaged operation list must not be silently treated as an empty update.
    @Test
    void damagedJournal() throws Exception {
        crash("verified-1", next);
        Path journal = home.resolve("active/journal.json");
        String original = Files.readString(journal);
        Files.writeString(journal, "{}");
        assertThrows(IOException.class, service()::recover);
        assertEquals("player", Files.readString(home.resolve("active/keep/edited")));
        Files.writeString(journal, original);
        service().recover();
        unchanged();
    }

    /// Recovery must not withdraw a matching file from a newly redirected parent.
    @Test
    void redirectedRecovery() throws Exception {
        crash("verified-1", next);
        Path outside = Files.createDirectory(root.resolveSibling("external"));
        Files.writeString(outside.resolve("first"), "init");
        Files.move(root.resolve("config"), root.resolve("hold"));
        try {
            Files.createSymbolicLink(root.resolve("config"), outside);
        } catch (IOException | UnsupportedOperationException e) {
            if (!System.getProperty("os.name").startsWith("Windows"))
                org.junit.jupiter.api.Assumptions.abort("Symbolic links unavailable");
            var junction = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                    "New-Item -ItemType Junction -Path config -Target (Resolve-Path ../external).Path -ErrorAction Stop")
                    .directory(root.toFile()).start();
            assertEquals(0, junction.waitFor());
        }
        assertThrows(IOException.class, service()::recover);
        assertEquals("init", Files.readString(outside.resolve("first")));
        Files.delete(root.resolve("config"));
        Files.move(root.resolve("hold"), root.resolve("config"));
        service().recover();
        unchanged();
    }

    /// A real Windows handle denying deletion blocks a later move and rolls back earlier changes.
    @Test
    void lockedRemoval() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var update = service();
        try (var locked = Files.newByteChannel(root.resolve("obsolete"), java.nio.file.StandardOpenOption.READ,
                com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE)) {
            assertThrows(IOException.class, () -> update.apply(manager, update.plan(next)).run());
        }
        unchanged();
    }

    /// Disabled preferences and local reuse survive a rename without a remote file.
    @Test
    void disabledRename() throws Exception {
        String mod = file("mods/a.jar", "uncached").replace("\"config\"",
                "\"mod\",\"modIds\":[\"optional\"],\"required\":false");
        var installed = release(2, mod);
        store.saveInstalled(installed);
        Files.createDirectory(root.resolve("mods"));
        Files.writeString(root.resolve("mods/a.jar.disabled"), "uncached");
        var target = release(3, mod.replace("a.jar", "b.jar"));
        var update = service();
        update.apply(manager, update.plan(target)).run();
        assertTrue(Files.notExists(root.resolve("mods/a.jar.disabled")));
        assertEquals("uncached", Files.readString(root.resolve("mods/b.jar.disabled")));
        assertEquals(Set.of("optional"), store.read().orElseThrow().state().disabledIds());
        var current = store.read().orElseThrow();
        update.apply(manager, update.plan(target)).run();
        assertEquals(current, store.read().orElseThrow());
        Files.delete(root.resolve("mods/b.jar.disabled"));
        assertEquals("mods/b.jar.disabled", service().plan(target).changes().get(0).path());
    }

    /// Write real Fabric metadata so the same HMCL reader used by the list supplies the identity.
    private Path archive(String name, String id) throws IOException {
        Path path = Files.createDirectories(root.resolve("mods")).resolve(name);
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            zip.putNextEntry(new ZipEntry("fabric.mod.json"));
            zip.write("""
                    {"schemaVersion":1,"id":"%s","version":"1.0.0","name":"Fixture"}
                    """.formatted(id).getBytes(UTF_8));
        }
        return path;
    }

    /// Sign the exact archive bytes for an isolated offline update.
    private static String archiveEntry(Path file, String ids, boolean required) throws IOException {
        return """
                {"path":"mods/%s","kind":"mod","policy":"managed","size":%d,"sha256":"%s",
                "modIds":[%s],"required":%s,"sources":[{"type":"http","url":"files/data"}]}"""
                .formatted(file.getFileName(), Files.size(file), DigestUtils.digestToString("SHA-256", file), ids, required);
    }

    /// Look up the exact scanned archive, including disabled suffixes.
    private LocalModFile scanned(String name) throws IOException {
        return instance.getModManager().getLocalFiles().stream()
                .filter(file -> file.getFile().getFileName().toString().equals(name)).findFirst().orElseThrow();
    }

    /// An editor may replace managed mods. Switching back restores protection and invalidates pending update plans.
    @Test
    void editorPermissions() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(xin.yanyuge.launcher.Distribution.DEVELOPMENT);
        var source = PackSettings.Subscription.parse(old.directory().toString(),
                Base64.getEncoder().encodeToString(key.getPublic().getEncoded()));
        var scoped = PackTrust.custom(source);
        var file = archive("core.jar", "actual");
        store.saveInstalled(release(2, archiveEntry(file, "\"actual\"", true)));
        var core = scanned("core.jar");
        var update = new PackUpdate(instance, scoped, () -> false);
        var plan = update.plan(scoped.reverify(release(3)));
        assertFalse(PackModAccess.load(instance, List.of(core), scoped).canWrite(file));
        PackAuthoring.set(instance, scoped, true);
        var access = PackModAccess.load(instance, List.of(core), scoped);
        assertTrue(access.canWrite(file));
        assertTrue(access.allows(core, Action.REMOVE_OR_REPLACE));
        assertEquals("Instance is being edited",
                assertThrows(IOException.class, () -> update.apply(manager, plan).run()).getMessage());
        assertTrue(Files.isRegularFile(file));
        Files.writeString(home.resolve("authoring.json"), "{}");
        assertSame(PackModAccess.READ_ONLY, PackModAccess.load(instance, List.of(core), scoped));
        PackAuthoring.set(instance, scoped, false);
        assertFalse(PackModAccess.load(instance, List.of(core), scoped).canWrite(file));
    }

    /// Mixed selections skip protected rows before deletion, checking updates and disabling.
    @Test
    void managedSelection() throws Exception {
        var required = archive("core.jar", "actual");
        var optional = archive("extra.jar", "extra");
        var player = archive("player.jar", "actual");
        store.saveInstalled(release(2, archiveEntry(required, "\"primary\",\"actual\"", true),
                archiveEntry(optional, "\"extra\"", false)));
        var core = scanned("core.jar");
        var extra = scanned("extra.jar");
        var custom = scanned("player.jar");
        var selection = List.of(core, extra, custom);
        var access = PackModAccess.load(instance, selection, trust);
        assertNotNull(access.label(core));
        assertNotEquals(access.label(core), access.label(extra));
        assertNull(access.label(custom));
        assertNotNull(access.toggleLockReason(core));
        assertNull(access.toggleLockReason(extra));
        assertNull(access.toggleLockReason(custom));
        assertEquals(selection, access.eligible(selection, Action.ENABLE));
        assertEquals(List.of(extra, custom), access.eligible(selection, Action.DISABLE));
        assertEquals(List.of(custom), access.eligible(selection, Action.REMOVE_OR_REPLACE));
        assertFalse(access.canWrite(required));
        assertFalse(access.canWrite(optional.resolveSibling("extra.jar.disabled")));
        assertTrue(access.canWrite(player));
        for (var row : access.eligible(selection, Action.DISABLE))
            row.setActive(false);
        assertTrue(core.isActive());
        assertFalse(extra.isActive());
        for (var row : access.eligible(selection, Action.REMOVE_OR_REPLACE))
            row.delete();
        assertTrue(Files.exists(required));
        assertTrue(Files.exists(extra.getFile()));
        assertTrue(Files.notExists(custom.getFile()));
    }

    /// A required row disabled outside the launcher can be enabled but never switched back off.
    @Test
    void enableRequiredAndRejectStaleRow() throws Exception {
        Path file = archive("core.jar", "actual");
        store.saveInstalled(release(2, archiveEntry(file, "\"actual\"", true)));
        Files.move(file, file.resolveSibling("core.jar.disabled"));
        var core = scanned("core.jar.disabled");
        var access = PackModAccess.load(instance, List.of(core), trust);
        assertTrue(access.allows(core, Action.ENABLE));
        assertNull(access.toggleLockReason(core));
        core.setActive(true);
        assertFalse(access.allows(core, Action.DISABLE));
        assertNotNull(access.toggleLockReason(core));
        assertTrue(Files.exists(file));
        instance.getModManager().refresh();
        var refreshed = scanned("core.jar");
        assertNotSame(core, refreshed);
        assertFalse(access.allows(refreshed, Action.ENABLE));
        assertNotEquals(access.toggleLockReason(core), access.toggleLockReason(refreshed));
    }

    /// A normal UI toggle survives the full offline update and the next HMCL scan.
    @Test
    void optionalToggleAndRename() throws Exception {
        Path file = archive("before.jar", "extra");
        String entry = archiveEntry(file, "\"extra\"", false);
        store.saveInstalled(release(2, entry));
        var row = scanned("before.jar");
        var access = PackModAccess.load(instance, List.of(row), trust);
        assertTrue(access.allows(row, Action.DISABLE));
        row.setActive(false);
        assertFalse(access.canWrite(file));
        var update = service();
        update.apply(manager, update.plan(release(3, entry.replace("before.jar", "after.jar")))).run();
        instance.getModManager().refresh();
        var renamed = scanned("after.jar.disabled");
        assertFalse(renamed.isActive());
        var refreshed = PackModAccess.load(instance, List.of(renamed), trust);
        assertTrue(refreshed.allows(renamed, Action.ENABLE));
        assertFalse(refreshed.allows(renamed, Action.REMOVE_OR_REPLACE));
        renamed.setActive(true);
        assertTrue(Files.exists(root.resolve("mods/after.jar")));
    }

    /// An extra same-ID row may roll back unless its backup would overwrite a managed file.
    @Test
    void rollbackDestinations() throws Exception {
        Path file = archive("core.jar", "actual");
        archive("player.jar", "actual");
        archive("core.jar.old", "actual");
        archive("other.jar.old", "actual");
        store.saveInstalled(release(2, archiveEntry(file, "\"actual\"", true)));
        var core = scanned("core.jar");
        var player = scanned("player.jar");
        var access = PackModAccess.load(instance, List.of(core, player), trust);
        var backups = player.getMod().getOldFiles();
        assertEquals(2, backups.size());
        for (var backup : backups) {
            assertFalse(access.canRollback(core, backup));
            assertEquals(backup.getFile().endsWith("other.jar.old"), access.canRollback(player, backup));
        }
    }

    /// A foreign provider and a normal instance require no keys or management restrictions.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unmanagedMods(boolean otherProvider) throws Exception {
        Path file = archive("player.jar", "actual");
        if (otherProvider)
            Files.writeString(instance.getModpackConfigurationFile(), "{\"type\":\"Server\",\"manifest\":{}}");
        else
            Files.delete(instance.getModpackConfigurationFile());
        var row = scanned("player.jar");
        var access = PackModAccess.load(instance, List.of(row));
        assertNull(access.label(row));
        assertNull(access.toggleLockReason(row));
        assertTrue(access.canWrite(file));
        for (var action : Action.values())
            assertTrue(access.allows(row, action));
    }

    /// A metadata fallback that happens to equal a signed ID is not a recognized mod identity.
    @Test
    void unknownArchiveIsNotIdentifiedByName() throws Exception {
        Path file = Files.createDirectories(root.resolve("mods")).resolve("fixture.jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("README"));
        }
        store.saveInstalled(release(2, archiveEntry(file, "\"fixture\"", true)));
        var row = scanned("fixture.jar");
        assertEquals("fixture", row.getId());
        var access = PackModAccess.load(instance, List.of(row), trust);
        assertNull(access.label(row));
        assertTrue(access.allows(row, Action.REMOVE_OR_REPLACE));
    }

    /// Never derive edit permissions from a recognizable but unverified server record.
    @Test
    void unverifiedMods() throws Exception {
        Path file = archive("player.jar", "actual");
        var row = scanned("player.jar");
        Files.writeString(instance.getModpackConfigurationFile(), "{\"type\":\"YanyugeServer\",\"manifest\":{} }");
        var access = PackModAccess.load(instance, List.of(row), trust);
        assertNotNull(access.label(row));
        assertEquals(access.notice(), access.toggleLockReason(row));
        assertFalse(access.canWrite(file));
        for (var action : Action.values())
            assertFalse(access.allows(row, action));
    }

    /// Local cleanup must not cause a remote update or reapply the managed baseline.
    @Test
    void uncheckedRecovery() throws Exception {
        crash("verified-1", next);
        var game = new PackGame();
        var check = new PackCheck(instance, manager, () -> trust, game);
        assertTrue(check.pending());
        assertEquals(PackCheck.Result.LAUNCH, check.run(false).run());
        game.release();
        unchanged();
    }

    /// A damaged recovery journal must never show Continue, even with checks disabled.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void failedRecoveryBlocksLaunch(boolean enabled) throws Exception {
        crash("placed0", next);
        Files.writeString(home.resolve("active/journal.json"), "{}");
        var check = new PackCheck(instance, manager, () -> trust, new PackGame());
        assertEquals(PackCheck.Result.REPAIR, check.run(enabled).run());
        assertEquals("player", Files.readString(home.resolve("active/keep/edited")));
    }

    /// An independent JVM holding no game or account data. Closing stdin ends the simulated game.
    @NotNullByDefault
    public static final class Child {
        /// Block until the parent test ends this session.
        public static void main(String @Unmodifiable [] args) throws IOException {
            System.in.read();
        }
    }

    /// Releasing the launcher lease after process creation must still exclude updates until exit.
    @Test
    void gameLifetime() throws Exception {
        var game = new PackGame();
        var update = service();
        var plan = update.plan(next);
        game.reserve(instance);
        assertThrows(IOException.class, () -> update.apply(manager, plan).run());
        Path classes = Path.of(Child.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Process child = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(),
                "-cp", classes.toString(), Child.class.getName()).directory(root.toFile()).start();
        try {
            game.started(child.toHandle());
            game.release();
            assertTrue(child.isAlive());
            try (var storage = PackUpdate.gameLease(instance)) {
                assertThrows(IOException.class, () -> PackGame.checkIdle(storage));
            }
            assertThrows(IOException.class, () -> service().apply(manager, plan).run());
            unchanged();
        } finally {
            child.getOutputStream().close();
            if (!child.waitFor(10, TimeUnit.SECONDS))
                child.destroyForcibly();
        }
        assertEquals(0, child.exitValue());
        service().apply(manager, plan).run();
        committed();
    }
}
