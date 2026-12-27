// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.download.*;
import org.jackhuang.hmcl.game.*;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.util.versioning.GameVersionNumber;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import xin.yanyuge.launcher.modpack.manifest.PackManifest.Game;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.jackhuang.hmcl.game.GameComponentType.*;
import static org.junit.jupiter.api.Assertions.*;

/// Exercise HMCL's patch removal, reconstruction and completion without an external provider.
@NotNullByDefault
final class PackLoaderTest {
    /// The installer can return a malformed patch independently from the advertised pin.
    @NotNullByDefault
    private static final class Release extends ComponentRemoteVersion {
        /// Synthetic installation result.
        private final GameInstancePatch patch;

        /// Advertise one version for one game.
        Release(Game game, GameInstancePatch patch) {
            super(game.loader(), GameVersionNumber.asGameVersion(game.minecraft()), game.loaderVersion(),
                    null, Type.RELEASE, List.of());
            this.patch = patch;
        }

        /// Only supply the new patch after HMCL has removed the old one.
        @Override
        public Task<GameInstancePatch> getInstallTask(DefaultDependencyManager manager, GameInstanceManifest base, Path mods) {
            assertFalse(base.hasPatch(getComponentType()));
            return Task.completed(patch);
        }
    }

    /// A stale version list on the first call simulates a launcher open across a new publication.
    @NotNullByDefault
    private static final class Provider extends DownloadProvider {
        /// The only available version after a refresh.
        private final Release release;

        /// Never download real metadata.
        Provider(Release release) {
            this.release = release;
        }

        /// Keep library checks offline even when a synthetic artifact is missing.
        @Override
        public DownloadCandidates getDownloadCandidates(String url) {
            return DownloadCandidates.of(List.of());
        }

        /// The adapter must check the returned component and Minecraft coordinates itself.
        @Override
        public @Unmodifiable Task<ComponentRemoteVersionList<?>> getVersionsAsync(
                GameComponentType type, @Nullable GameVersionNumber minecraft, boolean refresh) {
            return Task.completed(refresh ? ComponentRemoteVersionList.of(type, new TreeSet<>(List.of(release)))
                    : ComponentRemoteVersionList.of(type));
        }
    }

    /// A synthetic, modifiable game with no dependencies or player files.
    private static GameInstanceManifest base(String minecraft) {
        return new GameInstanceManifest(new GameInstanceID("Fixture"))
                .withMainClass(GameComponentAnalyzer.VANILLA_MAIN).withBaseGamePatch(minecraft);
    }

    /// Fabric declares both runtime coordinates even in the offline fixture.
    private static GameInstancePatch patch(Game game) {
        return new GameInstancePatch(game.loader().getPatchId(), game.loaderVersion(),
                GameInstancePatch.PRIORITY_LOADER, null, "fixture.Main", game.loader() == FABRIC ? List.of(
                        new Library("net.fabricmc", "fabric-loader", game.loaderVersion()),
                        new Library("net.fabricmc", "intermediary", game.minecraft())) : List.of());
    }

    /// Prepopulate only the isolated instance's dependency cache with valid ZIP fixtures.
    private static void cacheLibraries(DefaultGameInstance instance, @Unmodifiable List<Library> libraries) throws IOException {
        for (var library : libraries) {
            Path jar = instance.getLayout().getLibraryFile(instance.getId(), library);
            Files.createDirectories(jar.getParent());
            try (var output = new ZipOutputStream(Files.newOutputStream(jar))) {
                output.putNextEntry(new ZipEntry("fixture"));
            }
        }
    }

    /// Build a private snapshot. Leave the primary JAR missing so HMCL can repair it at launch.
    private static DefaultGameInstance instance(Path root, Game current) throws IOException {
        var repository = new PackWorkspace(root.resolve("versions"));
        repository.refresh();
        var manifest = base(current.minecraft()).addPatch(patch(current)).reconstructByPatches();
        repository.save(manifest);
        return repository.getInstance(manifest.id());
    }

    /// Offline manager also used by the transaction tests.
    static DefaultDependencyManager manager(DefaultGameInstance instance, Game target) {
        return manager(instance, new Release(target, patch(target)));
    }

    /// Keep synthetic component metadata and the cache local to the repository.
    private static DefaultDependencyManager manager(DefaultGameInstance instance, Release release) {
        var repository = instance.getRepository();
        return new DefaultDependencyManager(repository, new Provider(release),
                new DefaultCacheRepository(repository.getBaseDirectory().resolve("cache")));
    }

    /// Ascending and descending pins both replace exactly one patch without a live write.
    @ParameterizedTest
    @CsvSource({
            "NEO_FORGE,1.21.1,21.1.233,21.1.234",
            "NEO_FORGE,1.21.1,21.1.234,21.1.233",
            "FORGE,1.20.1,47.3.0,47.3.1",
            "FORGE,1.20.1,47.3.1,47.3.0",
            "FABRIC,1.21.1,0.16.0,0.16.1",
            "FABRIC,1.21.1,0.16.1,0.16.0"
    })
    void replace(GameComponentType type, String minecraft, String from, String to, @TempDir Path root) throws Exception {
        var current = new Game(minecraft, type, from);
        var target = new Game(minecraft, type, to);
        var instance = instance(root, current);
        cacheLibraries(instance, patch(target).getLibraries());
        String before = Files.readString(instance.getManifestFile());
        var prepared = PackLoader.prepare(manager(instance, target), instance, target).run();
        assertEquals(to, PackLoader.installed(prepared, target));
        assertEquals(2, prepared.getPatches().size());
        assertEquals(from, PackLoader.installed(instance, current));
        assertEquals(before, Files.readString(instance.getManifestFile()));
        assertTrue(Files.notExists(instance.getInstanceJarFile()));
    }

    /// Only zero or one explicit loader of the signed family can be repaired.
    @Test
    void restricted() throws IOException {
        var current = new Game("1.21.1", NEO_FORGE, "21.1.233");
        var base = base(current.minecraft());
        assertNull(PackLoader.installed(base, current));
        var installed = base.addPatch(patch(current));
        for (var invalid : List.of(
                base("1.21"),
                base.withInheritsFrom(new GameInstanceID("parent")),
                base.withRoot(false),
                base.withPatches(List.of(patch(current))),
                base.withLibraries(List.of(new Library("net.fabricmc", "fabric-loader", "0.16.0"))),
                installed.addPatch(new GameInstancePatch("fabric").withVersion("0.16.0")),
                installed.withPatches(List.of(base.getPatches().get(0), patch(current), patch(current)))))
            assertThrows(IOException.class, () -> PackLoader.installed(invalid, current));
        assertFalse(PackLoader.supported(QUILT));
        assertFalse(PackLoader.supported(LEGACY_FABRIC));
        assertFalse(PackLoader.supported(GAME));
    }

    /// An explicit game patch does not hide a detectable replacement client.
    @Test
    void changedClient(@TempDir Path root) throws IOException {
        var game = new Game("1.21.1", FABRIC, "0.16.0");
        var instance = instance(root, game);
        try (var output = new ZipOutputStream(Files.newOutputStream(instance.getInstanceJarFile()))) {
            output.putNextEntry(new ZipEntry("version.json"));
            output.write("{\"id\":\"1.21.2\"}".getBytes(UTF_8));
        }
        assertThrows(IOException.class, () -> PackLoader.installed(instance, game));
    }

    /// Reject provider drift, an installer reporting another pin and a changed client download.
    @Test
    void rejectWrongResult(@TempDir Path root) throws Exception {
        var current = new Game("1.21.1", NEO_FORGE, "21.1.233");
        var target = new Game("1.21.1", NEO_FORGE, "21.1.234");
        var instance = instance(root, current);
        for (var invalid : List.of(
                new Release(new Game("1.21.2", NEO_FORGE, target.loaderVersion()), patch(target)),
                new Release(new Game("1.21.1", FABRIC, target.loaderVersion()), patch(target)),
                new Release(current, patch(target)),
                new Release(target, patch(current)),
                new Release(target, patch(target).withDownload(Map.of(DownloadType.CLIENT,
                        new DownloadInfo("https://example.invalid/other.jar")))))) {
            assertThrows(IOException.class, () -> PackLoader.prepare(manager(instance, invalid), instance, target).run());
            assertEquals(current.loaderVersion(), PackLoader.installed(instance, current));
        }
    }

    /// Exercise the two actual Fabric dependency coordinates. A matching patch label alone
    /// cannot authorize an unrelated loader JAR or mappings from another Minecraft version.
    @ParameterizedTest
    @CsvSource({"0.16.1,1.21.1,true", "0.16.0,1.21.1,false", "0.16.1,1.21.2,false"})
    void fabricLibraries(String loader, String intermediary, boolean valid, @TempDir Path root) throws Exception {
        var instance = instance(root, new Game("1.21.1", FABRIC, "0.16.0"));
        var target = new Game("1.21.1", FABRIC, "0.16.1");
        @Unmodifiable List<Library> libraries = List.of(new Library("net.fabricmc", "fabric-loader", loader),
                new Library("net.fabricmc", "intermediary", intermediary));
        cacheLibraries(instance, libraries);
        var release = new Release(target, patch(target).withLibraries(libraries));
        var task = PackLoader.prepare(manager(instance, release), instance, target);
        if (valid)
            assertEquals(loader, PackLoader.installed(task.run(), target));
        else
            assertEquals("Server pack loader mismatch", assertThrows(IOException.class, task::run).getMessage());
    }

    /// Launch resolves patch libraries even when the top-level JSON still lists the expected version.
    @Test
    void changedFabricLibrary(@TempDir Path root) throws Exception {
        var pin = new Game("1.21.1", FABRIC, "0.16.1");
        var initial = instance(root, pin);
        var changed = patch(pin).withLibraries(List.of(new Library("net.fabricmc", "fabric-loader", "0.16.0"),
                new Library("net.fabricmc", "intermediary", pin.minecraft())));
        var repository = initial.getRepository();
        repository.save(base(pin.minecraft()).addPatch(changed));
        assertNull(PackLoader.installed(repository.getInstance(initial.getId()), pin));
    }

    /// An incomplete Fabric patch must prompt for repair and cannot be published by an installer.
    @Test
    void incompleteFabric(@TempDir Path root) throws Exception {
        var pin = new Game("1.21.1", FABRIC, "0.16.1");
        var initial = instance(root, pin);
        var repository = initial.getRepository();
        for (var library : patch(pin).getLibraries()) {
            var incomplete = patch(pin).withLibraries(List.of(library));
            repository.save(base(pin.minecraft()).addPatch(incomplete).reconstructByPatches());
            var instance = repository.getInstance(initial.getId());
            assertNull(PackLoader.installed(instance, pin));
            var task = PackLoader.prepare(manager(instance, new Release(pin, incomplete)), instance, pin);
            assertEquals("Server pack loader mismatch", assertThrows(IOException.class, task::run).getMessage());
        }
    }

    /// Preserve qualifiers while supporting the exact long coordinates HMCL recognizes.
    @Test
    void coordinates() {
        assertTrue(PackLoader.matches(new Game("1.20.1", FORGE, "1.20.1-47.3.0"), "47.3.0"));
        assertTrue(PackLoader.matches(new Game("1.20.1", FORGE, "forge-47.3.0"), "47.3.0"));
        assertTrue(PackLoader.matches(new Game("1.20.1", NEO_FORGE, "1.20.1-forge-47.1.2"), "47.1.2"));
        assertFalse(PackLoader.matches(new Game("1.20.1", FORGE, "1.20.2-47.3.0"), "47.3.0"));
        assertFalse(PackLoader.matches(new Game("1.21.1", NEO_FORGE, "21.1.233"), "21.1.233-beta"));
        assertFalse(PackLoader.matches(new Game("1.21.1", FABRIC, "0.16.0"), null));
    }
}
