// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.jackhuang.hmcl.task.FileDownloadTask.IntegrityCheck;
import org.jackhuang.hmcl.upgrade.RemoteVersion;
import org.jackhuang.hmcl.upgrade.UpdateChannel;
import org.jackhuang.hmcl.util.versioning.VersionNumber;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/// Reads the team's static stable channel and binds downloads to signed build metadata.
@NotNullByDefault
public final class LauncherUpdates {
    /// Matches the numeric components of release tags without the leading v.
    private static final Pattern VERSION = Pattern.compile("(0|[1-9][0-9]*)(\\.(0|[1-9][0-9]*)){2}");

    /// Uses a fixed origin regardless of inherited HMCL settings.
    private LauncherUpdates() {
    }

    /// Retrieves a single descriptor without sending the installed version or account information.
    public static RemoteVersion fetch() throws IOException, InterruptedException {
        return fetch(URI.create(Distribution.UPDATE_URL), Duration.ofSeconds(8));
    }

    /// Allows isolated loopback checks without changing the packaged endpoint.
    static RemoteVersion fetch(URI endpoint, Duration timeout) throws IOException, InterruptedException {
        byte[] bytes = new MetadataRequest("Launcher update").read(endpoint, 16384, System.nanoTime() + timeout.toNanos());
        return parse(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
    }

    /// Rejects duplicate fields, forced updates and URLs outside the release layout.
    static RemoteVersion parse(String json) throws IOException {
        @Nullable String version = null;
        @Nullable String jar = null;
        @Nullable String digest = null;
        var seen = new HashSet<String>();
        try (var reader = new JsonReader(new StringReader(json))) {
            reader.setStrictness(Strictness.STRICT);
            reader.beginObject();
            while (reader.hasNext()) {
                String field = reader.nextName();
                if (!seen.add(field))
                    throw new IOException("Duplicate update field");
                if (field.equals("force")) {
                    if (reader.peek() != JsonToken.BOOLEAN || reader.nextBoolean())
                        throw new IOException("Forced updates are disabled");
                    continue;
                }
                if (reader.peek() != JsonToken.STRING)
                    throw new IOException("Expected an update string");
                switch (field) {
                    case "version" -> version = reader.nextString();
                    case "jar" -> jar = reader.nextString();
                    case "jarsha256" -> digest = reader.nextString();
                    default -> throw new IOException("Unknown update field");
                }
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT)
                throw new IOException("Trailing update data");
        } catch (IllegalStateException e) {
            throw new IOException("Invalid update document", e);
        }
        if (version == null || !VERSION.matcher(version).matches() || digest == null || !digest.matches("[0-9a-f]{64}"))
            throw new IOException("Invalid release version or SHA-256");
        String expected = Distribution.UPDATE_ROOT + "releases/" + version + "/YanyugeLauncher-" + version + ".jar";
        if (!expected.equals(jar))
            throw new IOException("Unexpected launcher download URL");
        return new RemoteVersion(UpdateChannel.STABLE, version, expected, RemoteVersion.Type.JAR,
                new IntegrityCheck("SHA-256", digest), false, false);
    }

    /// Allows only a forward step between stable releases, including at the download entry point.
    public static boolean newer(String current, RemoteVersion candidate) {
        return candidate.channel() == UpdateChannel.STABLE && !candidate.preview() && !candidate.force()
                && VERSION.matcher(current).matches() && VERSION.matcher(candidate.version()).matches()
                && VersionNumber.compare(current, candidate.version()) < 0;
    }

    /// Called after RSA verification so a stale signed archive cannot impersonate the advertised release.
    public static void checkBuild(Path archive, String expectedVersion) throws IOException {
        try (var zip = new ZipFile(archive.toFile())) {
            var entry = zip.getEntry("assets/hmcl.properties");
            if (entry == null)
                throw new IOException("Missing launcher metadata");
            var properties = new Properties();
            try (var input = zip.getInputStream(entry)) {
                properties.load(input);
            }
            if (!"release".equals(properties.getProperty("yanyuge.build"))
                    || !"stable".equals(properties.getProperty("hmcl.version.type"))
                    || !"xin.yanyuge.launcher".equals(properties.getProperty("yanyuge.appId"))
                    || !expectedVersion.equals(properties.getProperty("hmcl.version")))
                throw new IOException("Signed launcher does not match the advertised release");
        }
    }
}
