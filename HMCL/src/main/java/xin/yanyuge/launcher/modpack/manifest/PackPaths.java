// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.manifest;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Unmodifiable;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/// Lexical checks only. Installation must separately verify the real filesystem targets.
@NotNullByDefault
final class PackPaths {
    /// Reserved personal data and launcher-owned locations under the game directory.
    private static final @Unmodifiable Set<String> PROTECTED = Set.of(
            "saves", "screenshots", "logs", "crash-reports", "backups", "backup",
            "journeymap", "xaero", "xaeroworldmap", "xaerominimap", "voxelmap", "waypoints",
            "modpack.json", "hmclversion.cfg", "hmcl.json", "accounts.json", "launcher_profiles.json",
            "launcher_accounts.json", "versions", "libraries", "assets", "natives", ".hmcl", ".minecraft");

    /// Windows device names are reserved even when followed by an extension.
    private static final Pattern DEVICE = Pattern.compile(
            "(?i)(con|prn|aux|nul|com[1-9¹²³]|lpt[1-9¹²³])(?:\\..*)?");

    /// No instances.
    private PackPaths() {
    }

    /// Rejects aliases, traversal and Windows-invalid names on every host platform.
    static boolean validTarget(String path) {
        String @Unmodifiable [] parts = path.split("/", -1);
        if (PROTECTED.contains(parts[0].toLowerCase(Locale.ROOT)))
            return false;
        for (String part : parts) {
            if (part.isEmpty() || part.endsWith(".") || part.endsWith(" ") || DEVICE.matcher(part).matches()
                    || part.chars().anyMatch(c -> c < 32 || "<>:\"\\|?*".indexOf(c) >= 0))
                return false;
        }
        return true;
    }

    /// Checks transport and relative path confinement without resolving a host or exposing URL secrets.
    static URI source(String value, boolean allowRelative, String field) {
        try {
            URI uri = new URI(value);
            if (uri.getFragment() == null && uri.getUserInfo() == null) {
                if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                        && uri.getPort() != 0 && uri.getPort() <= 65535)
                    return uri;
                if (allowRelative && !uri.isAbsolute() && uri.getRawAuthority() == null
                        && !value.startsWith("/") && validRelative(uri))
                    return uri;
            }
        } catch (URISyntaxException ignored) {
            // Do not include the original URL or query in diagnostics.
        }
        throw new IllegalArgumentException(field + ": invalid source URL");
    }

    /// Rejects encoded separators, dot segments and nested escaping before base-URI resolution.
    private static boolean validRelative(URI uri) {
        String raw = uri.getRawPath().toLowerCase(Locale.ROOT);
        String path = uri.getPath();
        if (raw.contains("%2f") || path.contains("%") || path.contains("\\") || path.contains(":")
                || path.chars().anyMatch(Character::isISOControl))
            return false;
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals(".."))
                return false;
        }
        return true;
    }
}
