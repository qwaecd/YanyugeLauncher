// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.download;

import com.google.gson.JsonParseException;
import org.jackhuang.hmcl.addon.repository.CurseForgeRemoteAddonRepository;
import org.jackhuang.hmcl.addon.repository.ModrinthRemoteAddonRepository;
import org.jackhuang.hmcl.download.DownloadCandidate;
import org.jackhuang.hmcl.download.DownloadProvider;
import org.jackhuang.hmcl.util.gson.JsonUtils;
import org.jackhuang.hmcl.util.io.HttpRequest;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import xin.yanyuge.launcher.modpack.manifest.PackManifest.CurseForge;
import xin.yanyuge.launcher.modpack.manifest.PackManifest.Entry;
import xin.yanyuge.launcher.modpack.manifest.PackManifest.Modrinth;
import xin.yanyuge.launcher.modpack.manifest.PackManifest.Source;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.List;

/// Lazy platform resolution, invoked only after local, cache and direct candidates have missed.
@NotNullByDefault
@FunctionalInterface
interface PlatformFiles {
    /// Returns exact-version candidates, leaving final content identification to the signed hash.
    @Unmodifiable List<String> resolve(DownloadProvider provider, Source source, Entry entry) throws IOException;

    /// Uses HMCL platform APIs without asking for the latest release or guessing CDN paths.
    static @Unmodifiable List<String> lookup(DownloadProvider provider, Source source, Entry entry) throws IOException {
        if (source instanceof Modrinth modrinth)
            return modrinth(provider, modrinth, entry);
        if (source instanceof CurseForge curse && CurseForgeRemoteAddonRepository.isAvailable()) {
            String endpoint = CurseForgeRemoteAddonRepository.getInstance().getApiBaseUrl()
                    + "/v1/mods/" + curse.projectId() + "/files/" + curse.fileId();
            var request = HttpRequest.GET(endpoint).header("X-API-KEY", CurseForgeRemoteAddonRepository.API_KEY);
            return curseFiles(metadata(request), curse);
        }
        return List.of();
    }

    /// Raw file fields avoid HMCL LatestFile.downloadUrl() guessing a CDN URL for a null response.
    @NotNullByDefault
    record CurseFile(int modId, int id, @Nullable String downloadUrl) {
    }

    /// Nullable when the API did not return a file.
    @NotNullByDefault
    record CurseResponse(@Nullable CurseFile data) {
    }

    /// Only a platform-provided URL for the requested project and file may be used.
    static @Unmodifiable List<String> curseFiles(String json, CurseForge pin) {
        @Nullable CurseFile file = JsonUtils.fromNonNullJson(json, CurseResponse.class).data();
        if (file == null || pin.projectId() != file.modId() || pin.fileId() != file.id()
                || file.downloadUrl() == null || file.downloadUrl().isBlank())
            return List.of();
        return List.of(file.downloadUrl());
    }

    /// Do not forward metadata request credentials through a redirect.
    private static String metadata(HttpRequest request) throws IOException {
        HttpURLConnection connection = request.createConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            if (connection.getResponseCode() != 200)
                throw new IOException("Platform metadata unavailable");
            try (var input = connection.getInputStream()) {
                int limit = 4 * 1024 * 1024;
                byte[] bytes = input.readNBytes(limit + 1);
                if (bytes.length > limit)
                    throw new IOException("Platform metadata too large");
                return new String(bytes, StandardCharsets.UTF_8);
            }
        } finally {
            connection.disconnect();
        }
    }

    /// HMCL's Modrinth getAddonFile is unsupported and its version list retains only the first file.
    /// Use its version endpoint, mirror candidates and full DTO so secondary artifacts also work.
    private static @Unmodifiable List<String> modrinth(DownloadProvider provider, Modrinth pin, Entry entry)
            throws IOException {
        if (!pin.versionId().matches("[a-zA-Z0-9_-]+"))
            throw new IOException("Invalid Modrinth version ID");
        String endpoint = ModrinthRemoteAddonRepository.getInstance().getApiBaseUrl() + "/v2/version/" + pin.versionId();
        for (DownloadCandidate candidate : provider.getVersionListCandidates(endpoint).getCandidates()) {
            if (candidate.url() == null || !candidate.displayUrl().startsWith("https://"))
                continue;
            try {
                var version = JsonUtils.fromNonNullJson(metadata(HttpRequest.GET(candidate.displayUrl())),
                        ModrinthRemoteAddonRepository.ProjectVersion.class);
                var urls = matching(version, pin, entry);
                if (!urls.isEmpty())
                    return urls;
            } catch (IOException | JsonParseException ignored) {
                // A failed metadata mirror must not suppress the next configured source.
            }
        }
        throw new IOException("No matching Modrinth version file");
    }

    /// Rejects wrong projects, wrong versions and obviously unrelated artifacts before downloading.
    static @Unmodifiable List<String> matching(@Nullable ModrinthRemoteAddonRepository.ProjectVersion version,
                                               Modrinth pin, Entry entry) {
        if (version == null || !pin.projectId().equals(version.projectId()) || !pin.versionId().equals(version.id())
                || version.files() == null)
            return List.of();
        return version.files().stream()
                .filter(file -> file != null && file.size() == entry.size() && file.url() != null)
                .filter(file -> file.hashes() == null || !file.hashes().containsKey("sha256")
                        || entry.sha256().equalsIgnoreCase(file.hashes().get("sha256")))
                .map(ModrinthRemoteAddonRepository.ProjectVersionFile::url)
                .distinct().toList();
    }
}
