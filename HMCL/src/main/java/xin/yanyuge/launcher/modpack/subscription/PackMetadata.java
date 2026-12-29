// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import com.google.gson.JsonObject;
import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jackhuang.hmcl.game.GameInstanceManifest;
import org.jackhuang.hmcl.util.gson.JsonUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.modpack.manifest.PackManifest.Game;
import xin.yanyuge.launcher.modpack.subscription.PackPlan.Content;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.SYNC;
import static xin.yanyuge.launcher.modpack.subscription.PackStorage.*;

/// A loader replacement has one fixed, local HMCL metadata target, never a path from files[].
/// Keep a complete JSON at the live path even if the process dies during installation or rollback.
@NotNullByDefault
record PackMetadata(String name, Content before, Content after) {
    /// Incomplete recovery records must fail before touching the instance.
    PackMetadata {
        Objects.requireNonNull(name);
        Objects.requireNonNull(before);
        Objects.requireNonNull(after);
    }

    /// Only the immediate child selected by HMCL may be replaced, including a renamed instance's JSON.
    private static Path file(Path root, DefaultGameInstance instance) throws IOException {
        Path path = instance.getManifestFile().toAbsolutePath().normalize();
        if (!path.getParent().equals(instance.getInstanceRoot().toAbsolutePath().normalize())
                || !path.getFileName().toString().endsWith(".json"))
            throw new IOException("Unsafe instance manifest");
        return resolve(root, path.getFileName().toString(), false);
    }

    /// Compare the same directory-derived ID as HMCL uses when reading a renamed instance.
    private static boolean matchesSnapshot(DefaultGameInstance instance, Path file) throws IOException {
        try {
            @Nullable JsonObject json = JsonUtils.fromJsonFile(file, JsonObject.class);
            if (json == null)
                throw new IOException("Missing instance manifest");
            json.addProperty("id", instance.getId().toString());
            return json.equals(instance.getManifest().toJsonObject());
        } catch (RuntimeException error) {
            throw new IOException("Invalid instance manifest", error);
        }
    }

    /// Capture the bytes being authorized by the plan, including any player edits to unrelated options.
    static PackPlan.Loader inspect(DefaultGameInstance instance, Game expected) throws IOException {
        Path path = file(PackPlanner.checkedRoot(instance), instance);
        @Nullable Content bytes = content(path);
        if (bytes == null || !matchesSnapshot(instance, path))
            throw new PackFailure(PackFailure.Kind.LOADER, "Stale instance manifest");
        return new PackPlan.Loader(bytes, PackLoader.installed(instance, expected));
    }

    /// Reload changed external metadata and return the original ID only, never a newly selected instance.
    static DefaultGameInstance current(DefaultGameInstance instance) throws IOException {
        Path path = file(PackPlanner.checkedRoot(instance), instance);
        var repository = instance.getRepository();
        try {
            @Nullable DefaultGameInstance current = repository.getSnapshot().get(instance.getId());
            if (current == null || !path.equals(file(PackPlanner.checkedRoot(current), current)) || !matchesSnapshot(current, path)) {
                repository.refresh();
                current = repository.getInstance(instance.getId());
                if (!path.equals(file(PackPlanner.checkedRoot(current), current)) || !matchesSnapshot(current, path))
                    throw new PackFailure(PackFailure.Kind.LOADER, "Stale instance manifest");
            }
            return current;
        } catch (RuntimeException error) {
            throw new PackFailure(PackFailure.Kind.LOADER, "Stale instance manifest", error);
        }
    }

    /// Stage the HMCL-produced replacement and an exact copy of the original before activating the journal.
    static PackMetadata stage(PackStorage storage, DefaultGameInstance instance, Content before,
                              GameInstanceManifest prepared) throws IOException {
        Path live = file(storage.root, instance);
        require(live, before);
        Path old = storage.metadata("scratch/old-instance.json", false);
        Files.copy(live, old);
        require(old, before);
        Path next = storage.metadata("scratch/new-instance.json", false);
        var json = prepared.toJsonObject();
        // HMCL reconstructs the launch fields from patches, which do not include instance visibility.
        if (instance.getManifest().hidden() != null)
            json.addProperty("hidden", instance.getManifest().hidden());
        Files.writeString(next, JsonUtils.GSON.toJson(json), CREATE_NEW, SYNC);
        return new PackMetadata(live.getFileName().toString(), before, Objects.requireNonNull(content(next)));
    }

    /// The journal name is a consistency assertion, not a destination.
    private Path live(PackStorage storage, DefaultGameInstance instance) throws IOException {
        Path path = file(storage.root, instance);
        if (!name.equals(path.getFileName().toString()))
            throw new IOException("Instance manifest path changed");
        return path;
    }

    /// Exclude HMCL edits while swapping files. Its normal draft commit moves the original away first.
    private void replace(DefaultGameInstance instance, Path source, Path target,
                         Content original, Content replacement) throws IOException {
        try (var draft = instance.getRepository().openDraft()) {
            @Nullable DefaultGameInstance current = draft.getBaseSnapshot().get(instance.getId());
            if (current != null && !current.getManifestFile().equals(instance.getManifestFile()))
                throw new IOException("Instance manifest path changed");
            require(source, replacement);
            require(target, original);
            Files.move(source, target, ATOMIC_MOVE, REPLACE_EXISTING);
        } catch (RuntimeException error) {
            throw new IOException("Cannot replace instance manifest", error);
        }
    }

    /// Recheck the backup immediately before changing the only live instance manifest.
    void apply(PackStorage storage, DefaultGameInstance instance) throws IOException {
        require(storage.metadata("active/old-instance.json", false), before);
        replace(instance, storage.metadata("active/new-instance.json", false), live(storage, instance), before, after);
    }

    /// A verified new snapshot must be discoverable by HMCL before publishing the subscription.
    void verify(PackStorage storage, DefaultGameInstance instance, Game target) throws IOException {
        require(live(storage, instance), after);
        if (!PackLoader.matches(target, PackLoader.installed(current(instance), target)))
            throw new PackFailure(PackFailure.Kind.LOADER, "Server pack loader mismatch");
    }

    /// Undo only our own replacement. Preserve later player edits and the journal on conflict.
    void restore(PackStorage storage, DefaultGameInstance instance) throws IOException {
        Path target = live(storage, instance);
        if (!before.equals(content(target)))
            replace(instance, storage.metadata("active/old-instance.json", false), target, after, before);
        require(target, before);
        current(instance);
    }
}
