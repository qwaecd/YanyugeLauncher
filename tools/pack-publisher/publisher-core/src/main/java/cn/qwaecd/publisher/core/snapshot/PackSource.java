package cn.qwaecd.publisher.core.snapshot;

import org.jetbrains.annotations.NotNullByDefault;

import java.net.URI;

/// 经精确匹配的公共直链。平台标识在写入 v1 时转换为对应类型。
@NotNullByDefault
public record PackSource(String type, String projectId, String fileId, String url) {
    /// 所有来源（含缓存命中）必须为不含凭据和私有参数的 HTTPS 地址。
    public PackSource {
        URI uri = URI.create(url);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getPort() == 0
                || uri.getPort() > 65535 || url.contains("\\") || !uri.normalize().equals(uri))
            throw new IllegalArgumentException();
        if (type.equals("curseforge")) {
            if (Integer.parseInt(projectId) <= 0 || Integer.parseInt(fileId) <= 0)
                throw new IllegalArgumentException();
        } else if (!type.equals("modrinth") || !projectId.matches("[A-Za-z0-9_-]+")
                || !fileId.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException();
        }
    }
}
