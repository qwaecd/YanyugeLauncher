// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import javafx.application.Platform;
import javafx.beans.InvalidationListener;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.Scene;
import org.jackhuang.hmcl.download.DefaultCacheRepository;
import org.jackhuang.hmcl.download.DefaultDependencyManager;
import org.jackhuang.hmcl.download.DownloadProvider;
import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jackhuang.hmcl.game.GameComponentType;
import org.jackhuang.hmcl.game.GameInstanceID;
import org.jackhuang.hmcl.game.HMCLGameInstance;
import org.jackhuang.hmcl.game.HMCLGameRepository;
import org.jackhuang.hmcl.setting.GameDirectory;
import org.jackhuang.hmcl.setting.GameDirectoryID;
import org.jackhuang.hmcl.setting.LauncherSettings;
import org.jackhuang.hmcl.setting.SettingsManager;
import org.jackhuang.hmcl.ui.InstallerItem;
import org.jackhuang.hmcl.ui.instances.InstallerListPage;
import org.jackhuang.hmcl.util.PortablePath;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/// Local manual-edit restrictions use the repository's current instance and never require a network request.
@NotNullByDefault
class PackComponentAccessTest {
    /// An isolated registered instance with a recognizable vanilla JAR and a loader patch.
    private final DefaultGameInstance instance;

    /// The real repository draft implementation, without any remote installation.
    private final DefaultDependencyManager manager;

    /// Create an editable instance in a temporary game directory.
    PackComponentAccessTest(@TempDir Path base) throws IOException {
        Path root = Files.createDirectories(base.resolve("versions/Test"));
        Files.writeString(root.resolve("Test.json"), """
                {"id":"Test","root":true,"mainClass":"net.minecraft.client.main.Main",
                 "patches":[{"id":"game","version":"1.21.1"},{"id":"neoforge","version":"21.1.233"}]}
                """);
        try (var zip = new ZipOutputStream(Files.newOutputStream(root.resolve("Test.jar")))) {
            zip.putNextEntry(new ZipEntry("version.json"));
            zip.write("{\"id\":\"1.21.1\"}".getBytes(UTF_8));
        }
        var repository = new PackWorkspace(base.resolve("versions"));
        repository.refresh();
        instance = repository.getInstance(new GameInstanceID("Test"));
        manager = new DefaultDependencyManager(repository, new DownloadProvider(), new DefaultCacheRepository(base.resolve("cache")));
    }

    /// A damaged recognizable binding still locks all loader choices and the base-game wizard.
    @Test
    void componentSelection() throws IOException {
        var config = instance.getModpackConfigurationFile();
        assertEquals(PackComponentAccess.PLAYER, PackComponentAccess.read(instance));
        Files.writeString(config, "{\"type\":\"Server\"}");
        for (GameComponentType type : GameComponentType.ALL)
            PackComponentAccess.read(instance).check(type);

        Files.writeString(config, "{\"type\":\"YanyugeServer\",");
        var access = PackComponentAccess.read(instance);
        assertThrows(PackComponentAccess.LockedException.class, () -> access.check(GameComponentType.GAME));
        for (GameComponentType type : GameComponentType.MOD_LOADERS)
            assertThrows(PackComponentAccess.LockedException.class, () -> access.check(type));
        access.check(GameComponentType.OPTIFINE);
        access.check(GameComponentType.FABRIC_API);
    }

    /// Exercise the actual page before and after binding the same temporary instance. Never open a window.
    @Test
    @EnabledIf("org.jackhuang.hmcl.JavaFXLauncher#isStarted")
    void installerPage() throws Exception {
        var settings = SettingsManager.class.getDeclaredField("launcherSettings");
        settings.setAccessible(true);
        @Nullable Object previous = settings.get(null);
        try {
            settings.set(null, new LauncherSettings());
            var directory = new GameDirectory(GameDirectoryID.generate(), null,
                    PortablePath.of(instance.getLayout().getBaseDirectory().toString()));
            var repository = new HMCLGameRepository(directory);
            repository.refresh();
            var selected = HMCLGameInstance.Optional.of(repository.getInstance(instance.getId()));
            var page = CompletableFuture.supplyAsync(() -> {
                var list = new InstallerListPage(new SimpleObjectProperty<>(selected));
                new Scene(list, 800, 600);
                list.applyCss();
                list.layout();
                var loader = row(list, GameComponentType.NEO_FORGE);
                assertFalse(loader.isDisabled());
                assertNotNull(loader.getOnInstall());
                assertNotNull(loader.getOnRemove());
                return list;
            }, Platform::runLater).get(10, TimeUnit.SECONDS);

            Files.writeString(instance.getModpackConfigurationFile(), "{\"type\":\"YanyugeServer\"}");
            var ready = new CountDownLatch(1);
            CompletableFuture.runAsync(() -> {
                page.getItems().addListener((InvalidationListener) observable -> {
                    if (!page.getItems().isEmpty())
                        ready.countDown();
                });
                page.loadInstance(selected);
            }, Platform::runLater).get(10, TimeUnit.SECONDS);
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            CompletableFuture.runAsync(() -> {
                page.applyCss();
                page.layout();
                var loader = row(page, GameComponentType.NEO_FORGE);
                assertTrue(loader.isDisabled());
                assertNull(loader.getOnInstall());
                assertNull(loader.getOnRemove());
                assertTrue(row(page, GameComponentType.GAME).isDisabled());
                assertFalse(row(page, GameComponentType.OPTIFINE).isDisabled());
            }, Platform::runLater).get(10, TimeUnit.SECONDS);
        } finally {
            settings.set(null, previous);
        }
    }

    /// Find a real component row on the FX thread without depending on display order or locale.
    private static InstallerItem row(InstallerListPage page, GameComponentType type) {
        return page.getItems().stream().filter(item -> item.getComponentType() == type).findFirst().orElseThrow();
    }

    /// A pending transaction still owns the components if the outer subscription record is temporarily absent.
    @Test
    void pending() throws IOException {
        Files.createDirectories(instance.getInstanceRoot().resolve(".hmcl/state/yanyuge-pack/active"));
        var access = PackComponentAccess.read(instance);
        assertEquals(PackComponentAccess.READ_ONLY, access);
        assertThrows(PackComponentAccess.LockedException.class, () -> access.check(GameComponentType.OPTIFINE));
        assertThrows(PackComponentAccess.LockedException.class,
                () -> PackComponentAccess.installLocal(manager, instance, instance.getInstanceJarFile()));
    }

    /// Picker and drag-and-drop share the local installer path. A rejected loader leaves the original JSON intact.
    @Test
    void renamedInstaller() throws Exception {
        Path file = instance.getInstanceRoot().resolve("OptiFine.jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("install_profile.json"));
            zip.write("{\"profile\":\"NeoForge\"}".getBytes(UTF_8));
        }
        var update = manager.updateInstanceAsync(instance.getId(),
                published -> PackComponentAccess.installLocal(manager, published, file));
        String original = Files.readString(instance.getManifestFile());
        // The published instance became managed after the user opened the component page.
        Files.writeString(instance.getModpackConfigurationFile(), "{\"type\":\"YanyugeServer\"}");
        assertThrows(PackComponentAccess.LockedException.class, update::run);
        assertEquals(original, Files.readString(instance.getManifestFile()));
        assertSame(instance, manager.getGameRepository().getInstance(instance.getId()));
    }

    /// A fixture for HMCL's class-file metadata reader. No executable installer is invoked.
    @NotNullByDefault
    private static final class Config {
        /// Minecraft target.
        static final String MC_VERSION = "1.21.1";
        /// Synthetic edition field.
        static final String OF_EDITION = "test";
        /// Synthetic release field.
        static final String OF_RELEASE = "1";
    }

    /// A distinct OptiFine installer can still be selected. Recognition uses its class fields, not its filename.
    @Test
    void optiFine() throws Exception {
        Files.writeString(instance.getModpackConfigurationFile(), "{\"type\":\"YanyugeServer\"}");
        Path file = instance.getInstanceRoot().resolve("other.jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(file));
             var fixture = Objects.requireNonNull(Config.class.getResourceAsStream("PackComponentAccessTest$Config.class"))) {
            zip.putNextEntry(new ZipEntry("Config.class"));
            fixture.transferTo(zip);
        }
        assertNotNull(PackComponentAccess.installLocal(manager, instance, file));
    }
}
