// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.download.DefaultDependencyManager;
import org.jackhuang.hmcl.game.*;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.modpack.download.PackDownloads;
import xin.yanyuge.launcher.modpack.manifest.PackManifest;
import xin.yanyuge.launcher.modpack.publication.PackPublication;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static xin.yanyuge.launcher.Distribution.text;
import static xin.yanyuge.launcher.modpack.subscription.PackWorkspace.*;

/// One first installation. The live repository sees only the complete, signed instance.
@NotNullByDefault
final class PackInstall {
    /// HMCL owns component resolution, libraries, assets and progress reporting.
    private static Task<?> buildGame(DefaultDependencyManager manager, GameInstanceID id, PackManifest.Game game) {
        try (var builder = manager.newGameBuilder(id)) {
            return builder.enableIsolation()
                    .component(GameComponentType.GAME, game.minecraft())
                    .component(game.loader(), game.loaderVersion())
                    .buildAsync();
        }
    }

    /// Selected repository and shared download context.
    private final DefaultDependencyManager target;

    /// Same anchors for fetch, staging and persistence.
    private final PackTrust trust;

    /// Exact snapshot moved into the live repository, retained through refresh retries.
    private @Nullable PackPublication installed;

    /// Do not launch a replacement or an unbound instance if the directory changed during refresh.
    DefaultGameInstance verifyInstalled(DefaultGameInstance instance) throws IOException {
        if (installed == null || !new PackSubscriptions(instance, trust).load().filter(installed::equals).isPresent())
            throw new IOException("Installed subscription changed");
        return instance;
    }

    /// Safe diagnostic for the active operation. Never display raw network or filesystem exceptions.
    private volatile String failure = "";

    /// Returns the last attempted step after the task has failed.
    String failure() {
        return failure;
    }

    /// Binds one installation to the initiating repository.
    PackInstall(DefaultDependencyManager target, PackTrust trust) {
        this.target = target;
        this.trust = trust;
    }

    /// Fetch once per attempt. No integrity-check setting applies to a new installation.
    Task<GameInstanceID> install(URI directory) {
        var repository = target.getGameRepository();
        var layout = repository.getLayout();
        var scratch = new AtomicReference<@Nullable Path>();
        failure = text("无法获取或验证整合包清单。", "Could not fetch or verify the pack manifest.");
        return Task.supplyAsync(() -> new PackClient(trust).fetch(directory)).thenComposeAsync(publication -> {
            failure = text("实例名称、文件路径或目录权限无效。", "Invalid instance name, file path or directory permissions.");
            if (!repository.isLoaded() || repository.getLayout() != layout)
                throw new IOException("Game directory changed");
            Path base = Files.createDirectories(layout.getBaseDirectory()).toRealPath();
            Path versions = directory(base, "versions");
            GameInstanceID id = allocate(repository, versions, publication.manifest().name());
            validateTargets(id, publication.manifest());
            Path workspace = Files.createTempDirectory(base, ".yanyuge-install-");
            scratch.set(workspace);
            return Task.composeAsync(() -> prepare(workspace, id, publication))
                    .thenApplyAsync(root -> {
                        failure = text("无法移入游戏目录，请检查同名实例和写入权限。",
                                "Could not move the instance. Check for a name conflict or missing write access.");
                        check(workspace);
                        check(root);
                        check(versions);
                        if (repository.getLayout() != layout || !layout.getBaseDirectory().toRealPath().equals(base))
                            throw new IOException("Game directory changed");
                        // No REPLACE_EXISTING or ATOMIC_MOVE: an intervening owner must win.
                        Files.move(root, versions.resolve(id.id()));
                        installed = publication;
                        return id;
                    });
        }).whenComplete((result, error) -> {
            // Register cleanup before allocating anything, including cancellation between subtasks.
            @Nullable Path workspace = scratch.get();
            if (workspace == null)
                return;
            try {
                discard(workspace);
            } catch (IOException cleanup) {
                if (error != null)
                    throw cleanup;
                // A published instance must never be retried as a fresh installation.
                org.jackhuang.hmcl.util.logging.Logger.LOG.warning("Could not remove empty pack workspace");
            }
        });
    }

    /// Account for unregistered directories, broken links and registered instances.
    private static GameInstanceID allocate(DefaultGameRepository repository, Path versions, String name) throws IOException {
        if (!HMCLGameRepository.isValidInstanceId(name) || name.endsWith(".") || name.endsWith(" "))
            throw new IOException("Invalid pack instance name");
        for (int suffix = 1; ; suffix++) {
            var id = new GameInstanceID(suffix == 1 ? name : name + "-" + suffix);
            Path path = versions.resolve(id.id());
            if (!repository.hasInstance(id) && !Files.exists(path, NOFOLLOW_LINKS)) {
                if (!Files.notExists(path, NOFOLLOW_LINKS))
                    throw new IOException("Cannot check instance name");
                return id;
            }
        }
    }

    /// P1 checks static protected locations. Reserve the actual desktop configuration and dynamic names too.
    private static void validateTargets(GameInstanceID id, PackManifest pack) throws IOException {
        for (var entry : pack.files()) {
            String first = entry.path().split("/", 2)[0];
            if (first.equalsIgnoreCase(id + ".json") || first.equalsIgnoreCase(id + ".jar")
                    || first.equalsIgnoreCase("modpack.cfg"))
                throw new IOException("Reserved instance metadata");
        }
    }

    /// Build privately, then stage every file, including optional mods in their enabled form.
    private Task<Path> prepare(Path workspace, GameInstanceID id, PackPublication publication) throws IOException {
        check(workspace);
        var repository = new PackWorkspace(workspace);
        var manager = new DefaultDependencyManager(repository, target.getDownloadProvider(), target.getCacheRepository());
        var downloads = new PackDownloads(manager.getDownloadProvider(), manager.getCacheRepository(), trust, publication);
        var pack = publication.manifest();
        failure = text("Minecraft 或加载器安装失败。", "Minecraft or loader installation failed.");
        return buildGame(manager, id, pack.game()).thenComposeAsync(() -> {
            failure = text("整合包文件下载或校验失败。", "Pack file download or verification failed.");
            var instance = repository.getInstance(id);
            Path root = instance.getInstanceRoot();
            check(root);
            List<Task<Path>> tasks = new ArrayList<>();
            for (var entry : pack.files())
                tasks.add(downloads.stage(entry, workspace, null));
            return Task.allOf(tasks).thenApplyAsync(files -> {
                failure = text("无法安全写入整合包文件或订阅。", "Could not safely write pack files or the subscription.");
                for (int i = 0; i < files.size(); i++)
                    place(root, pack.files().get(i), files.get(i));
                check(root);
                if (!Files.notExists(instance.getModpackConfigurationFile(), NOFOLLOW_LINKS))
                    throw new IOException("Unexpected existing subscription");
                new PackSubscriptions(instance, trust).saveInstalled(publication);
                return root;
            });
        });
    }

    /// Walk each real parent separately. Never overwrite a builder file or a link.
    private static void place(Path root, PackManifest.Entry entry, Path source) throws IOException {
        check(source.getParent());
        if (!Files.isRegularFile(source, NOFOLLOW_LINKS) || Files.size(source) != entry.size()
                || !entry.sha256().equals(DigestUtils.digestToString("SHA-256", source)))
            throw new IOException("Staged file changed");
        Path relative = Path.of(entry.path());
        Path parent = root;
        for (int i = 0; i < relative.getNameCount() - 1; i++)
            parent = directory(parent, relative.getName(i).toString());
        check(parent);
        Path destination = parent.resolve(relative.getFileName());
        if (!destination.normalize().startsWith(root) || !Files.notExists(destination, NOFOLLOW_LINKS))
            throw new IOException("Unsafe pack destination");
        Files.move(source, destination);
    }
}
