package cn.qwaecd.publisher.core;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.SignatureException;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/// 只在本机保留的构建选择。实际文件、来源和安装策略以对应版本的已验签清单为准。
@NotNullByDefault
public record ProjectSnapshot(@Unmodifiable Map<String, String> defaults, @Unmodifiable Set<String> omitted,
                              @Unmodifiable Map<String, Policy> policies) {
    /// 纯核心调用者未指定配置覆盖时保持原有扫描语义。
    public static final ProjectSnapshot EMPTY = new ProjectSnapshot(Map.of(), Set.of(), Map.of());

    /// 选择本地文件时也保留当时生效的安装方式。它可能来自更早的同步，和原始 TOML 不同。
    @NotNullByDefault
    public record Policy(String kind, String policy, @Nullable @Unmodifiable List<String> modIds, @Nullable Boolean required) {
        /// 不从工作记录中接受模式、来源或任意配置值。
        public Policy {
            if (!kind.matches("mod|config|resourcepack|shaderpack|script|other") || !policy.matches("managed|preserve|once")
                    || kind.equals("mod") != (required != null) || (modIds == null) != (required == null))
                throw new IllegalArgumentException("INVALID_SETTINGS");
            if (modIds != null) {
                modIds = List.copyOf(modIds);
                if (modIds.isEmpty() || modIds.stream().anyMatch(String::isBlank) || !policy.equals("managed"))
                    throw new IllegalArgumentException("INVALID_SETTINGS");
            }
        }
    }

    /// 配置只保留受限字段的摘要，绝不写入配置原文、凭据或私钥路径。
    public ProjectSnapshot {
        defaults = Map.copyOf(defaults);
        omitted = Set.copyOf(omitted);
        policies = Map.copyOf(policies);
        for (var entry : defaults.entrySet())
            if (!Set.of("loader", "version", "name", "notes", "mods", "rules", "sources").contains(entry.getKey())
                    || !entry.getValue().matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("INVALID_SETTINGS");
        for (var group : List.of(omitted, policies.keySet()))
            for (String path : group)
                if (!ScanPaths.valid(path) || ScanPaths.privateTarget(path))
                    throw new IllegalArgumentException("INVALID_SETTINGS");
    }

    /// 可验证的发布内容与本地选择，只提供给当前操作，不直接序列化给客户端。
    @NotNullByDefault
    public record Active(ProjectSnapshot settings, JsonObject manifest, String receiptDigest) {
    }

    /// 历史中的清单及签名是恢复实际设置的唯一来源，拒绝用孤立的回执替代。
    public static @Nullable Active load(Path work, String url, Path input, List<Path> trusted)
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
            return new Active(new Gson().fromJson(record.get("settings"), ProjectSnapshot.class), manifest,
                    SignedManifest.digest(record.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (RuntimeException e) {
            throw new SignatureException("INVALID_SETTINGS");
        }
    }

    /// 本地选择只保留确实存在策略差异的文件。远端新增或重新引入的路径重新参与打包。
    ProjectSnapshot merged(SyncPlan plan, List<SyncPlan.Item> selected, List<String> include) {
        var retained = new HashMap<>(defaults);
        var local = new TreeMap<String, Policy>();
        var skip = new HashSet<>(omitted);
        for (var item : selected) {
            if (item.theirs() != null)
                skip.remove(item.path());
            else if (item.setting() == null && include.contains(item.path()))
                skip.add(item.path());
        }
        var accepted = new HashSet<>(selected);
        for (var item : plan.items()) {
            if (accepted.contains(item))
                continue;
            if (item.setting() != null) {
                retained.remove(item.setting().field());
            } else if (item.mine() != null && (item.theirs() == null || !item.mine().samePolicy(item.theirs()))) {
                var file = item.mine();
                local.put(file.path(), new Policy(Objects.requireNonNull(file.kind()), Objects.requireNonNull(file.policy()),
                        file.modIds(), file.required()));
            }
        }
        return new ProjectSnapshot(retained, skip, local);
    }
}
