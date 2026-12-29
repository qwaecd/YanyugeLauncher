package cn.qwaecd.publisher.core.publish;

import cn.qwaecd.publisher.core.MetadataPair;
import cn.qwaecd.publisher.core.history.PublicationHistory;
import cn.qwaecd.publisher.core.scan.ScanPaths;
import cn.qwaecd.publisher.core.snapshot.BoundedFiles;
import cn.qwaecd.publisher.core.snapshot.SignedManifest;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/// 用目标、实际后端位置及原始签名对限定恢复范围。任何不明状态都保留现场。
@NotNullByDefault
record PublishJournal(Path work, String url, String target, String destination,
                      @Unmodifiable List<PublicKey> keys, SignedManifest candidate) {
    /// 存在同目标事务时，仅允许之前、已切换签名、已切换整对三种状态。
    @Nullable Path resume(MetadataPair remote) throws IOException {
        Path root = work.resolve("transactions");
        if (Files.notExists(root, NOFOLLOW_LINKS))
            return null;
        @Nullable Path match = null;
        try {
            ScanPaths.check(root);
            try (var entries = Files.newDirectoryStream(root)) {
                for (Path entry : entries) {
                    var state = JsonParser.parseString(new String(BoundedFiles.read(entry.resolve("state.json"), 65536), UTF_8)).getAsJsonObject();
                    boolean sameUrl = url.equals(state.get("url").getAsString());
                    boolean sameTarget = target.equals(state.get("target").getAsString());
                    if (!sameUrl && !sameTarget)
                        continue;
                    if (match != null || !sameUrl || !sameTarget || !destination.equals(state.get("destination").getAsString()))
                        throw new IOException();
                    var next = MetadataPair.of(SignedManifest.load(entry.resolve("candidate"), keys, url));
                    var old = state.get("first").getAsBoolean() ? new MetadataPair(null, null)
                            : MetadataPair.of(SignedManifest.load(entry.resolve("previous"), keys, url));
                    if (!old.absent())
                        new PublicationHistory.Baseline(old.verified(keys, url), null).check(candidate);
                    if (!next.same(MetadataPair.of(candidate)) || !remote.same(old) && !remote.same(next)
                            && !remote.same(new MetadataPair(old.raw(), next.signature())))
                        throw new IOException();
                    match = entry;
                }
            }
        } catch (GeneralSecurityException | RuntimeException | IOException e) {
            throw new VersionConflict("TRANSACTION_PENDING");
        }
        return match;
    }

    /// 完整落盘后一次移动到事务目录，随后才能写远端元数据。
    Path begin(MetadataPair previous) throws IOException {
        Path root = work.resolve("transactions");
        ScanPaths.createDirectory(root);
        Path staging = Files.createTempDirectory(work, ".preparing-");
        MetadataPair.of(candidate).save(staging.resolve("candidate"));
        previous.save(staging.resolve("previous"));
        var state = new JsonObject();
        state.addProperty("url", url);
        state.addProperty("target", target);
        state.addProperty("destination", destination);
        state.addProperty("first", previous.absent());
        Files.writeString(staging.resolve("state.json"), state.toString());
        return Files.move(staging, root.resolve(UUID.randomUUID().toString()), StandardCopyOption.ATOMIC_MOVE);
    }

    /// STORED 登记后解除阻塞，并长期保留切换依据。
    void finish(Path transaction) throws IOException {
        Path root = work.resolve("reports/publish");
        ScanPaths.createDirectory(root);
        Files.move(transaction, root.resolve(transaction.getFileName()), StandardCopyOption.ATOMIC_MOVE);
    }
}
