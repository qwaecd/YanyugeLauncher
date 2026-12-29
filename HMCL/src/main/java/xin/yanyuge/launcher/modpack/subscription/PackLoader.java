// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.download.ComponentRemoteVersion;
import org.jackhuang.hmcl.download.DefaultDependencyManager;
import org.jackhuang.hmcl.download.DownloadProvider;
import org.jackhuang.hmcl.download.InstallStage;
import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jackhuang.hmcl.game.GameComponentAnalyzer;
import org.jackhuang.hmcl.game.GameComponentType;
import org.jackhuang.hmcl.game.GameInstanceManifest;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.util.versioning.GameVersionNumber;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.modpack.manifest.PackManifest.Game;

import java.io.IOException;
import java.util.Objects;

/// Resolves signed loader pins through HMCL without committing a repository draft.
@NotNullByDefault
final class PackLoader {
    /// Only static operations on the caller's repository are provided.
    private PackLoader() {
    }

    /// These installers produce an instance patch without installing a mod in the run directory.
    static boolean supported(GameComponentType type) {
        return type == GameComponentType.NEO_FORGE || type == GameComponentType.FORGE || type == GameComponentType.FABRIC;
    }

    /// HMCL stores short Forge versions and strips the old 1.20.1 NeoForge Maven prefix.
    /// Never remove an unrelated Minecraft version or a qualifier such as `-beta`.
    private static String shortVersion(Game game, String version) {
        if (game.loader() == GameComponentType.FORGE && version.startsWith("forge-"))
            return version.substring("forge-".length());
        boolean legacyNeoForge = game.loader() == GameComponentType.NEO_FORGE && "1.20.1".equals(game.minecraft());
        String prefix = game.minecraft() + "-";
        if ((game.loader() == GameComponentType.FORGE || legacyNeoForge) && version.startsWith(prefix)) {
            String suffix = version.substring(prefix.length());
            return legacyNeoForge && suffix.startsWith("forge-") ? suffix.substring("forge-".length()) : suffix;
        }
        return version;
    }

    /// Compare pinned and installed versions without assuming that versions increase.
    static boolean matches(Game expected, @Nullable String actual) {
        return actual != null && shortVersion(expected, expected.loaderVersion()).equals(shortVersion(expected, actual));
    }

    /// Check the registered game as well as its patches. A missing client JAR can be repaired by HMCL
    /// at launch when the base game patch still identifies the correct version. Return null for
    /// a missing loader or a Fabric patch whose required library coordinates are absent or inconsistent.
    static @Nullable String installed(DefaultGameInstance instance, Game expected) throws IOException {
        @Nullable String version = installed(instance.getManifest(), expected);
        GameVersionNumber detected = instance.getVersion();
        if (!detected.equals(GameVersionNumber.unknown()) && !expected.minecraft().equals(detected.toString()))
            throw new PackFailure(PackFailure.Kind.COMPONENT, "Server pack component change unsupported");
        if (version != null && expected.loader() == GameComponentType.FABRIC
                && !fabricLibrariesMatch(instance.getResolvedManifest(), expected.minecraft(), version))
            return null;
        return version;
    }

    /// Inspect a stored or staged standalone manifest. A missing loader can be repaired, but
    /// ambiguous patches and library-only loaders cannot be safely removed by HMCL.
    static @Nullable String installed(GameInstanceManifest manifest, Game expected) throws IOException {
        if (!supported(expected.loader()) || !manifest.isModifiable() || !manifest.isRoot())
            throw new PackFailure(PackFailure.Kind.COMPONENT, "Server pack component change unsupported");
        boolean game = false;
        @Nullable String version = null;
        for (var patch : manifest.getPatches()) {
            @Nullable GameComponentType type = patch.id() == null ? null : GameComponentType.fromPatchId(patch.id());
            if (type == GameComponentType.GAME) {
                if (game || patch.isHidden() || !expected.minecraft().equals(patch.version()))
                    throw new PackFailure(PackFailure.Kind.COMPONENT, "Server pack component change unsupported");
                game = true;
            } else if (type != null && type.isModLoader()) {
                if (type != expected.loader() || version != null || patch.isHidden()
                        || patch.version() == null || patch.version().isBlank())
                    throw new PackFailure(PackFailure.Kind.COMPONENT, "Server pack component change unsupported");
                version = patch.version();
            }
        }
        if (!game)
            throw new PackFailure(PackFailure.Kind.COMPONENT, "Server pack component change unsupported");
        for (var mark : GameComponentAnalyzer.analyze(manifest, null)) {
            if (mark.componentType().isModLoader() && !mark.clear())
                throw new PackFailure(PackFailure.Kind.COMPONENT, "Server pack component change unsupported");
        }
        return version;
    }

    /// Retry a missing pin once with a refreshed list, since the launcher can outlive a new release.
    private static Task<ComponentRemoteVersion> resolve(DownloadProvider provider, Game target, boolean refresh) {
        var minecraft = GameVersionNumber.asGameVersion(target.minecraft());
        return provider.getVersionsAsync(target.loader(), minecraft, refresh).thenComposeAsync(versions -> {
            for (ComponentRemoteVersion candidate : versions) {
                if (candidate.getComponentType() == target.loader() && minecraft.equals(candidate.getGameVersion())
                        && matches(target, candidate.getSelfVersion()))
                    return Task.completed(candidate);
            }
            if (!refresh)
                return resolve(provider, target, true);
            throw new PackFailure(PackFailure.Kind.UNAVAILABLE, "Server pack loader unavailable");
        });
    }

    /// Fabric's patch version comes from the request, while the actual libraries come from a
    /// separate metadata response. HMCL's Fabric installer adds both libraries to each patch.
    private static boolean fabricLibrariesMatch(GameInstanceManifest manifest, String minecraft, String version) {
        boolean loader = false;
        boolean intermediary = false;
        for (var library : manifest.getLibraries()) {
            if (library.is("net.fabricmc", "fabric-loader")) {
                if (!version.equals(library.version()))
                    return false;
                loader = true;
            } else if (library.is("net.fabricmc", "intermediary")) {
                if (!GameVersionNumber.asGameVersion(minecraft).equals(GameVersionNumber.asGameVersion(library.version())))
                    return false;
                intermediary = true;
            }
        }
        return loader && intermediary;
    }

    /// Prepare a replacement and complete the resolved libraries, even for installers such as
    /// Fabric that tolerate library download failures. Only HMCL's shared libraries and caches
    /// may change here. The pack transaction owns publication of the returned manifest.
    static Task<GameInstanceManifest> prepare(DefaultDependencyManager manager, DefaultGameInstance instance, Game target) {
        return Task.composeAsync(() -> {
            installed(instance, target);
            return resolve(manager.getDownloadProvider(), target, false);
        }).thenComposeAsync(remote -> manager.installComponentRemoteAsync(instance, instance.getManifest(), remote)
                        .withStageHints(new InstallStage.Component(target.loader(), remote.getSelfVersion()), InstallStage.LIBRARIES))
                .thenComposeAsync(updated -> {
                    if (!updated.id().equals(instance.getId()) || !matches(target, installed(updated, target)))
                        throw new PackFailure(PackFailure.Kind.LOADER, "Server pack loader mismatch");
                    var before = instance.getResolvedManifest();
                    var after = instance.getSnapshot().resolve(updated);
                    if (target.loader() == GameComponentType.FABRIC
                            && !fabricLibrariesMatch(after, target.minecraft(), target.loaderVersion()))
                        throw new PackFailure(PackFailure.Kind.LOADER, "Server pack loader mismatch");
                    // A loader-only transaction never replaces the primary client or redirects its downloads.
                    var oldClient = before.getDownloadInfo();
                    var newClient = after.getDownloadInfo();
                    if (!Objects.equals(before.jar(), after.jar())
                            || !Objects.equals(oldClient.getSha1(), newClient.getSha1())
                            || !Objects.equals(oldClient.getUrl(), newClient.getUrl())
                            || oldClient.getSize() != newClient.getSize())
                        throw new PackFailure(PackFailure.Kind.LOADER, "Server pack loader mismatch");
                    return manager.checkComponentCompletionAsync(after, true).thenSupplyAsync(() -> updated);
                });
    }
}
