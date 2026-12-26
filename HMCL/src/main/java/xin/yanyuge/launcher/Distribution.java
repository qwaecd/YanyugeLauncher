// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher;

import org.jackhuang.hmcl.upgrade.IntegrityChecker;
import org.jackhuang.hmcl.util.i18n.I18n;
import org.jackhuang.hmcl.util.io.JarUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

/// Team build identity. No release trust is inferred from a Git commit or CI environment.
@NotNullByDefault
public final class Distribution {
    /// Build classification from the packaged metadata.
    private static final String BUILD = JarUtils.getAttribute("yanyuge.build", "");
    /// Only an explicit development marker enables custom pack subscriptions, including in shared workspaces.
    public static final boolean DEVELOPMENT = BUILD.equals("development");
    /// Whether this build requires a valid team signature.
    public static final boolean RELEASE = BUILD.equals("release");
    /// Team repository and fallback support page.
    public static final String REPOSITORY = JarUtils.getAttribute("yanyuge.repository", "https://github.com/qwaecd/YanyugeLauncher");
    /// Public static launcher objects, independent of the pack subscription root.
    public static final String UPDATE_ROOT = "https://content.yanyuge.qwaecd.cn/launcher/";
    /// Only release builds contact this stable channel.
    public static final String UPDATE_URL = UPDATE_ROOT + "stable.json";
    /// First installs resolve main/ here. Existing instances keep their signed subscription URL.
    public static final String PACK_ROOT = "https://content.yanyuge.qwaecd.cn/packs/";

    /// Only static access is supported.
    private Distribution() {
    }

    /// Selects text using the launcher's display language.
    public static String text(String chinese, String english) {
        return I18n.isUseChinese() ? chinese : english;
    }

    /// Returns the player-facing name.
    public static String name() {
        return text("烟雨阁启动器", JarUtils.getAttribute("yanyuge.displayName", "Yanyuge Launcher"));
    }

    /// Returns the maintenance team and exact upstream baseline for support.
    public static String attribution() {
        return text("烟雨阁服务器运维团队 · 基于 ", "Yanyuge Server Operations · Based on ")
                + "HMCL " + JarUtils.getAttribute("yanyuge.upstream", "unknown");
    }

    /// Formats pending, failed and verified releases separately from unsigned builds.
    public static String title(String version, @Nullable Boolean verified) {
        String base = name() + " " + version;
        if (!RELEASE) {
            return base + (BUILD.equals("ci") ? text(" (测试构建)", " (CI)") : text(" (开发构建)", " (Development)"));
        }
        if (verified == null) {
            return base + text(" (正在验证)", " (Verifying)");
        }
        return verified ? base : base + text(" (完整性异常)", " (Invalid signature)");
    }

    /// Returns a warning for unsigned or damaged builds without changing account availability.
    public static String warning() {
        return RELEASE ? text("启动器签名验证失败，请勿输入账号凭据。", "Invalid launcher signature. Do not enter credentials.")
                : text("此构建未经烟雨阁签名，请确认来源可信。", "Unsigned Yanyuge build. Verify its source before signing in.");
    }

    /// Explains the missing application registration independently of signature status.
    public static String missingClientId() {
        return text("此构建未配置微软登录应用 ID。", "Microsoft sign-in is unavailable without a configured client ID.");
    }

    /// Only team-signed release builds are trusted. May read the launcher archive on first use.
    public static boolean trusted() {
        return RELEASE && IntegrityChecker.isSelfVerified();
    }

}
