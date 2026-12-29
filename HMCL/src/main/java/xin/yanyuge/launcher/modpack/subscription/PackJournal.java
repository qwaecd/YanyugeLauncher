// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;
import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import xin.yanyuge.launcher.modpack.manifest.PackManifest;
import xin.yanyuge.launcher.modpack.manifest.PackManifest.Entry;
import xin.yanyuge.launcher.modpack.subscription.PackPlan.Content;
import xin.yanyuge.launcher.modpack.subscription.PackSubscriptions.Installed;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.SYNC;
import static org.jackhuang.hmcl.addon.LocalAddonManager.DISABLED_EXTENSION;
import static xin.yanyuge.launcher.modpack.subscription.PackStorage.*;

/// The active directory is the write-ahead record. Only a matching atomic subscription commits it.
@NotNullByDefault
record PackJournal(UUID id, Content original, @Unmodifiable List<Item> items, @Nullable PackMetadata metadata) {
    /// Strict decoder for local, potentially damaged records.
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).disableHtmlEscaping().create();

    /// Upper bound for relative paths and per-change fingerprints.
    private static final int LIMIT = 32 * 1024 * 1024;

    /// Reject incomplete records before any recovery operation.
    PackJournal {
        Objects.requireNonNull(id);
        Objects.requireNonNull(original);
        items = List.copyOf(items);
    }

    /// Each item consumes at most one staging file and one rollback file.
    @NotNullByDefault
    record Item(String path, @Nullable Content before, @Nullable Content after, boolean protect) {
        /// Modified player files keep their relative name for recovery after a successful update.
        String backup(int index) {
            return protect ? "keep/" + path : "old-" + index;
        }
    }

    /// Drop all remote URLs and credentials from the operation list.
    static PackJournal create(PackPlan plan, Content original) {
        return new PackJournal(UUID.randomUUID(), original, plan.changes().stream().map(change -> {
            @Nullable Entry entry = change.target();
            return new Item(change.path(), change.before(),
                    entry == null ? null : new Content(entry.size(), entry.sha256()), change.protect());
        }).toList(), null);
    }

    /// Bind only the locally staged HMCL metadata to the same transaction as the payloads.
    PackJournal withMetadata(PackMetadata staged) {
        return new PackJournal(id, original, items, staged);
    }

    /// Publish the complete record only after all staged files and the candidate envelope exist.
    void activate(PackStorage storage) throws IOException {
        storage.checkHome();
        Path record = storage.metadata("scratch/journal.json", false);
        Files.writeString(record, JSON.toJson(this), CREATE_NEW, SYNC);
        if (Files.size(record) > LIMIT)
            throw new IOException("Pack transaction too large");
        Files.writeString(storage.metadata("scratch/journal.sha256", false),
                DigestUtils.digestToString("SHA-256", record), CREATE_NEW, SYNC);
        Files.move(storage.home.resolve("scratch"), storage.home.resolve("active"), ATOMIC_MOVE);
    }

    /// Resolve a transaction using only local files, without a remote check or a full payload scan.
    static void recover(PackStorage storage, DefaultGameInstance instance, PackTrust trust,
                        PackUpdate.Checkpoint checkpoint) throws IOException {
        storage.checkHome();
        Path active = storage.home.resolve("active");
        if (!Files.notExists(active, NOFOLLOW_LINKS)) {
            PackWorkspace.check(active);
            PackJournal journal = read(storage);
            Installed current = new PackSubscriptions(instance, trust).read().orElseThrow(
                    () -> new IOException("Missing transaction subscription"));
            if (journal.id.equals(current.transaction())) {
                if (journal.metadata != null)
                    journal.metadata.verify(storage, instance, current.publication().manifest().game());
                journal.retain(storage);
            } else {
                require(storage.root.resolve("modpack.cfg"), journal.original);
                Installed candidate = new PackSubscriptions(storage.metadata("active/next.cfg", false), trust)
                        .read().orElseThrow(() -> new IOException("Missing transaction target"));
                journal.validate(instance, current, candidate);
                if (journal.metadata != null) {
                    journal.metadata.restore(storage, instance);
                    checkpoint.reached("loader-restored", -1);
                }
                for (int i = journal.items.size() - 1; i >= 0; i--) {
                    journal.restore(storage, i);
                    checkpoint.reached("restored", i);
                }
            }
            // A crash during recursive cleanup must never restart rollback.
            storage.checkHome();
            Files.move(active, storage.home.resolve("scratch"), ATOMIC_MOVE);
        }
        storage.discardScratch();
    }

    /// A corrupt journal must leave its backups in place.
    private static PackJournal read(PackStorage storage) throws IOException {
        Path file = storage.metadata("active/journal.json", false);
        Path digest = storage.metadata("active/journal.sha256", false);
        // Detect accidental truncation even if the remaining JSON still parses.
        if (Files.size(file) > LIMIT || Files.size(digest) != 64
                || !DigestUtils.digestToString("SHA-256", file).equals(Files.readString(digest)))
            throw new IOException("Damaged pack journal");
        try (var reader = Files.newBufferedReader(file)) {
            return Objects.requireNonNull(JSON.fromJson(reader, PackJournal.class));
        } catch (RuntimeException e) {
            throw new IOException("Invalid pack journal", e);
        }
    }

    /// Only the signed physical paths, including HMCL's disabled variants, authorize recovery.
    private static Map<String, Entry> index(PackManifest manifest) {
        var result = new HashMap<String, Entry>();
        for (Entry entry : manifest.files()) {
            result.put(entry.path(), entry);
            if (entry.kind() == PackManifest.Kind.MOD)
                result.put(entry.path() + DISABLED_EXTENSION, entry);
        }
        return result;
    }

    /// Treat paths and digests in the local journal as untrusted until checked against both signatures.
    private void validate(DefaultGameInstance instance, Installed current, Installed candidate) throws IOException {
        PackTrust.checkSuccessor(current.publication(), candidate.publication());
        if (!id.equals(candidate.transaction()))
            throw new IOException("Pack transaction mismatch");
        var installed = current.publication().manifest();
        var target = candidate.publication().manifest();
        if (metadata == null ? !installed.game().equals(target.game()) : !PackLoader.supported(target.game().loader()))
            throw new IOException("Invalid loader recovery operation");
        PackPlanner.checkedPaths(instance, installed, target);
        var old = index(installed);
        var next = index(target);
        var seen = new HashSet<String>();
        for (Item item : items) {
            @Nullable Entry entry = next.get(item.path);
            if (!seen.add(item.path) || item.before == null && item.after == null
                    || item.before != null && !old.containsKey(item.path)
                    || item.after != null && (entry == null || !item.after.matches(entry))
                    || item.protect && item.before == null)
                throw new IOException("Invalid pack recovery operation");
        }
    }

    /// Staging and backup presence act as per-file progress markers, including after a second interruption.
    private void restore(PackStorage storage, int index) throws IOException {
        Item item = items.get(index);
        Path backup = storage.metadata("active/" + item.backup(index), false);
        Path staged = storage.metadata("active/new-" + index, false);
        if (item.before != null && Files.notExists(backup, NOFOLLOW_LINKS)) {
            if (item.after == null || Files.notExists(staged, NOFOLLOW_LINKS))
                require(resolve(storage.root, item.path, false), item.before);
            return; // Never moved, or already restored.
        }
        if (item.before == null && !Files.notExists(staged, NOFOLLOW_LINKS))
            return; // Never created, or already withdrawn.
        require(backup, item.before);
        Path live = resolve(storage.root, item.path, false);
        if (!Files.notExists(live, NOFOLLOW_LINKS)) {
            if (item.after == null)
                throw new IOException("Removed file was recreated during recovery");
            require(live, item.after);
            Files.move(live, staged);
        }
        if (item.before != null)
            Files.move(backup, resolve(storage.root, item.path, true));
    }

    /// Move all protected originals together. Ordinary backups are discarded only afterwards.
    private void retain(PackStorage storage) throws IOException {
        Path keep = storage.home.resolve("active/keep");
        if (!Files.notExists(keep, NOFOLLOW_LINKS)) {
            PackWorkspace.check(keep);
            Path recovery = PackWorkspace.directory(storage.home, "recovery");
            Files.move(keep, recovery.resolve(id.toString()));
        }
        for (Item item : items) {
            if (item.protect)
                require(storage.metadata("recovery/" + id + "/" + item.path, false), item.before);
        }
    }
}
