// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import xin.yanyuge.launcher.modpack.manifest.PackManifest;
import xin.yanyuge.launcher.modpack.manifest.PackManifest.Entry;
import xin.yanyuge.launcher.modpack.manifest.PackManifest.Kind;
import xin.yanyuge.launcher.modpack.manifest.PackManifest.Policy;
import xin.yanyuge.launcher.modpack.subscription.PackPlan.Change;
import xin.yanyuge.launcher.modpack.subscription.PackPlan.Content;
import xin.yanyuge.launcher.modpack.subscription.PackPlan.State;
import xin.yanyuge.launcher.modpack.subscription.PackTrust.Publication;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static org.jackhuang.hmcl.addon.LocalAddonManager.DISABLED_EXTENSION;

/// Blocking, read-only comparison of signed paths, their mod variants and managed loader metadata.
@NotNullByDefault
public final class PackPlanner {
    /// Canonical isolated run directory.
    private final Path root;

    /// Physical paths owned by the last successful installation.
    private final Map<String, Entry> owned = new LinkedHashMap<>();

    /// Only occupied paths are present. Missing paths are never inferred from failed reads.
    private final Map<String, Content> local = new HashMap<>();

    /// Optional state observed in the old installation, keyed by business identity.
    private final Set<String> disabled = new HashSet<>();

    /// Prior once paths survive removal from the publication.
    private final Set<String> initialized = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

    /// One private comparison per installation.
    private PackPlanner(Path root, State previous) {
        this.root = root;
        initialized.addAll(previous.initialized());
    }

    /// Load the actual binding and reverify the supplied publication before reading payloads.
    /// Throws on unsafe paths, conflicts or incompatible publications without returning a partial plan.
    public static PackPlan plan(DefaultGameInstance instance, PackTrust trust, Publication candidate,
                                State previous) throws IOException {
        Path directory = checkedRoot(instance);
        Publication installed = new PackSubscriptions(instance, trust).load()
                .orElseThrow(() -> new IOException("Missing server pack subscription"));
        Publication target = trust.reverify(candidate);
        installed.checkSuccessor(target);
        var planner = new PackPlanner(directory, previous);
        for (String path : checkedPaths(instance, installed.manifest(), target.manifest()))
            planner.inspectFile(path);
        planner.indexInstalled(installed.manifest(), previous);
        var game = installed.manifest().game();
        return planner.compare(installed, target, PackLoader.supported(game.loader())
                ? PackMetadata.inspect(instance, game) : null);
    }

    /// Resolve the desktop instance without following redirected versions or instance roots.
    static Path checkedRoot(DefaultGameInstance instance) throws IOException {
        Path root = instance.getInstanceRoot().toAbsolutePath().normalize();
        // HMCL forces modpack.cfg instances into their root. getRunDirectory() may migrate legacy settings.
        if (!root.resolve("modpack.cfg").equals(instance.getModpackConfigurationFile().toAbsolutePath().normalize()))
            throw new IOException("Unexpected server pack configuration path");
        Path versions = root.getParent();
        Path canonical = versions.getParent().toRealPath().resolve(versions.getFileName());
        PackWorkspace.check(canonical);
        Path directory = canonical.resolve(root.getFileName());
        PackWorkspace.check(directory);
        return directory;
    }

    /// Include disabled aliases in collision checks across both manifests, even when absent on disk.
    static @Unmodifiable List<String> checkedPaths(DefaultGameInstance instance, PackManifest installed, PackManifest target) throws IOException {
        String manifestName = instance.getManifestFile().getFileName().toString();
        Path root = instance.getInstanceRoot();
        var paths = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        var aliases = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for (var pack : List.of(installed, target)) {
            for (var entry : pack.files()) {
                if (aliases.contains(entry.path()))
                    throw conflict(entry.path());
                reserve(paths, entry.path(), manifestName, root);
                if (entry.kind() == Kind.MOD) {
                    String alias = entry.path() + DISABLED_EXTENSION;
                    if (entry.path().endsWith(DISABLED_EXTENSION) || paths.containsKey(alias) && !aliases.contains(alias))
                        throw conflict(entry.path());
                    aliases.add(alias);
                    reserve(paths, alias, manifestName, root);
                }
            }
        }
        for (String path : paths.values()) {
            for (int i = path.indexOf('/'); i >= 0; i = path.indexOf('/', i + 1)) {
                if (paths.containsKey(path.substring(0, i)))
                    throw conflict(path);
            }
        }
        return List.copyOf(paths.values());
    }

    /// Reserve desktop metadata as well as the static protected locations already enforced by P1.
    private static void reserve(Map<String, String> paths, String path, String manifestName, Path root) throws IOException {
        String first = path.split("/", 2)[0];
        if (first.equalsIgnoreCase("modpack.cfg") || first.equalsIgnoreCase(manifestName)
                || first.equalsIgnoreCase(root.getFileName() + ".json")
                || first.equalsIgnoreCase(root.getFileName() + ".jar"))
            throw conflict(path);
        @Nullable String existing = paths.putIfAbsent(path, path);
        if (existing != null && !existing.equals(path))
            throw conflict(path);
    }

    /// Reject redirects, non-files, inaccessible parents and ambiguous directory layouts before hashing.
    private void inspectFile(String path) throws IOException {
        Path current = root;
        Path file = root.resolve(path);
        for (Path part : Path.of(path)) {
            current = current.resolve(part);
            if (Files.notExists(current, NOFOLLOW_LINKS))
                return;
            var attributes = Files.readAttributes(current, BasicFileAttributes.class, NOFOLLOW_LINKS);
            if (attributes.isOther() || attributes.isSymbolicLink() || !current.equals(current.toRealPath()))
                throw conflict(path);
            if (current.equals(file)) {
                if (!attributes.isRegularFile())
                    throw conflict(path);
                try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
                    local.put(path, new Content(attributes.size(), DigestUtils.digestToString("SHA-256", input)));
                }
            } else if (!attributes.isDirectory()) {
                throw conflict(path);
            }
        }
    }

    /// Resolve ownership from exact old paths only. Disk state takes priority over saved preferences.
    private void indexInstalled(PackManifest pack, State previous) throws IOException {
        for (var entry : pack.files()) {
            String path = entry.path();
            if (entry.policy() == Policy.ONCE)
                initialized.add(path);
            if (entry.kind() == Kind.MOD) {
                String inactive = path + DISABLED_EXTENSION;
                if (local.containsKey(inactive)) {
                    if (local.containsKey(path))
                        throw conflict(inactive);
                    path = inactive;
                }
                if (!entry.required() && (local.containsKey(inactive)
                        || !local.containsKey(path) && !Collections.disjoint(entry.modIds(), previous.disabledIds())))
                    disabled.addAll(entry.modIds());
            }
            owned.put(path, entry);
        }
    }

    /// Determine physical destinations first so an enabled/disabled transition can reuse the old bytes.
    private PackPlan compare(Publication installed, Publication target, PackPlan.@Nullable Loader loader) throws IOException {
        var changes = new ArrayList<Change>();
        var nextDisabled = new HashSet<String>();
        var reusable = new HashMap<Content, String>();
        for (String path : owned.keySet()) {
            @Nullable Content content = local.get(path);
            if (content != null)
                reusable.putIfAbsent(content, path);
        }
        for (var entry : target.manifest().files()) {
            String path = entry.path();
            if (entry.kind() == Kind.MOD) {
                String inactive = path + DISABLED_EXTENSION;
                // An enabled archive at its original path takes priority over a shared ID in another JAR.
                @Nullable Entry samePath = owned.get(path);
                boolean enabled = local.containsKey(path) && samePath != null && samePath.kind() == Kind.MOD
                        && !Collections.disjoint(samePath.modIds(), entry.modIds());
                boolean keepDisabled = !entry.required() && !enabled && !Collections.disjoint(disabled, entry.modIds());
                String alternate = keepDisabled ? path : inactive;
                if (local.containsKey(alternate) && !owned.containsKey(alternate))
                    throw conflict(alternate);
                if (keepDisabled) {
                    nextDisabled.addAll(entry.modIds());
                    path = inactive;
                }
            }
            @Nullable Entry old = owned.remove(path);
            @Nullable Content actual = local.get(path);
            if (entry.policy() == Policy.ONCE && (!initialized.add(path) || actual != null))
                continue;
            if (actual != null && actual.matches(entry))
                continue;
            boolean modified = actual != null && old != null && !actual.matches(old);
            if (actual != null && (old == null || old.policy() == Policy.ONCE))
                throw conflict(path);
            if (modified && entry.policy() == Policy.PRESERVE)
                continue;
            changes.add(new Change(path, actual, entry, reusable.get(new Content(entry.size(), entry.sha256())), modified));
        }

        for (var remaining : owned.entrySet()) {
            String path = remaining.getKey();
            Entry old = remaining.getValue();
            @Nullable Content actual = local.get(path);
            if (actual == null || old.policy() == Policy.ONCE)
                continue;
            boolean modified = !actual.matches(old);
            if (!modified || old.policy() == Policy.MANAGED)
                changes.add(new Change(path, actual, null, null, modified));
        }
        return new PackPlan(installed, target, changes, new State(initialized, nextDisabled), loader);
    }

    /// Only the signed relative path may reach the conflict dialog.
    private static IOException conflict(String path) {
        return new IOException("Server pack path conflict: " + path);
    }
}
