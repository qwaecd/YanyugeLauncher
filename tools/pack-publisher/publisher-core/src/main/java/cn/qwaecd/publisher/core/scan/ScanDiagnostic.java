package cn.qwaecd.publisher.core.scan;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

/// 业务判断只使用原因码和相对路径。私有路径在创建诊断前就被移除。
@NotNullByDefault
public record ScanDiagnostic(String code, @Nullable String path, @Nullable String detail)
        implements Comparable<ScanDiagnostic> {
    /// 无可公开路径的全局问题。
    public ScanDiagnostic(String code) {
        this(code, null, null);
    }

    /// 仅接收已校验的路径。受保护文件不保留路径或其他细节。
    static ScanDiagnostic file(String code, String path) {
        if (code.equals("PRIVATE") || code.equals("SENSITIVE"))
            return new ScanDiagnostic(code);
        return new ScanDiagnostic(code, path, null);
    }

    /// 保留原因、路径和 Mod 身份的稳定排序，不依赖本地化。
    @Override
    public int compareTo(ScanDiagnostic other) {
        var order = java.util.Comparator.nullsFirst(String::compareTo);
        int result = code.compareTo(other.code);
        if (result == 0)
            result = order.compare(path, other.path);
        return result == 0 ? order.compare(detail, other.detail) : result;
    }
}
