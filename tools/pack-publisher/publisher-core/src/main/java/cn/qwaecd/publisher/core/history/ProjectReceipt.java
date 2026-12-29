package cn.qwaecd.publisher.core.history;

import cn.qwaecd.publisher.core.snapshot.PackKeys;
import cn.qwaecd.publisher.core.snapshot.SignedManifest;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.SignatureException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/// 可验证的发布内容与本地选择，只提供给当前操作，不直接序列化给客户端。
@NotNullByDefault
public record ProjectReceipt(ProjectSnapshot settings, JsonObject manifest, String receiptDigest) {
    /// 历史中的清单及签名是恢复实际设置的唯一来源，拒绝用孤立的回执替代。
    public static @Nullable ProjectReceipt load(Path work, String url, Path input, List<Path> trusted)
            throws IOException, GeneralSecurityException {
        var copy = WorkingCopy.at(work, url, input);
        @Nullable var record = WorkingCopy.read(copy.file());
        if (record == null || !record.has("settings"))
            return null;
        if (!copy.key().equals(record.get("input").getAsString()))
            throw new SignatureException("INVALID_BASE");
        String hash = record.get("manifest").getAsString();
        var keys = new ArrayList<PublicKey>();
        for (var key : trusted)
            keys.add(PackKeys.trusted(key));
        var found = new AtomicReference<@Nullable JsonObject>();
        new PublicationHistory(work, url, keys).read((signed, receipt) -> {
            if (signed.hash().equals(hash))
                found.set(signed.json());
        });
        @Nullable JsonObject manifest = found.get();
        if (manifest == null)
            throw new SignatureException("INVALID_BASE");
        try {
            return new ProjectReceipt(new Gson().fromJson(record.get("settings"), ProjectSnapshot.class), manifest,
                    SignedManifest.digest(record.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (RuntimeException e) {
            throw new SignatureException("INVALID_SETTINGS");
        }
    }
}
