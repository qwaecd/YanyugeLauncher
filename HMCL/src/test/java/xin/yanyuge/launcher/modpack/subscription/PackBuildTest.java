// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.util.io.JarUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import xin.yanyuge.launcher.Distribution;

import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/// Read temporary build metadata through the real EntryPoint and JarUtils without changing the running JVM.
@NotNullByDefault
class PackBuildTest {
    /// A fresh loader avoids sharing cached build identity or trust anchors between test cases.
    @ParameterizedTest
    @ValueSource(strings = {"development", "ci", "release", "unknown", ""})
    void buildIsolation(String build, @TempDir Path root) throws Exception {
        Files.writeString(Files.createDirectory(root.resolve("assets")).resolve("hmcl.properties"),
                "yanyuge.build=" + build + "\n");
        try (var loader = new URLClassLoader(new URL[]{
                root.toUri().toURL(),
                Probe.class.getProtectionDomain().getCodeSource().getLocation(),
                PackTrust.class.getProtectionDomain().getCodeSource().getLocation(),
                JarUtils.class.getProtectionDomain().getCodeSource().getLocation()
        }, ClassLoader.getPlatformClassLoader())) {
            var probe = loader.loadClass(Probe.class.getName());
            assertEquals(build, probe.getMethod("identity").invoke(null));
            assertEquals("https://content.yanyuge.qwaecd.cn/packs/main/",
                    probe.getMethod("productionDirectory").invoke(null));
            assertEquals(!build.equals("release"), probe.getMethod("acceptsDevelopmentKey").invoke(null));
            assertEquals(build.equals("development"), probe.getMethod("customSubscription").invoke(null));
            assertEquals(build.equals("development"), probe.getMethod("authoring").invoke(null));
            Files.createFile(root.resolve("publisher.pending"));
            assertEquals(build.equals("development"), probe.getMethod("publisherInterrupted", Path.class).invoke(null, root));
        }
    }

    /// The isolated loader has no dependency on JUnit, Gradle, a production endpoint or a key file.
    @NotNullByDefault
    public static final class Probe {
        /// Confirm the resource was read instead of accepting the launcher's fallback value.
        public static String identity() {
            return JarUtils.getAttribute("yanyuge.build", "missing");
        }

        /// A publisher marker alone only blocks the development build, even with a shared workspace.
        public static boolean publisherInterrupted(Path home) {
            return PackMarkers.inspect(home).pending();
        }

        /// Neither production nor an unscoped signature may enter authoring, regardless of the build.
        public static boolean authoring() {
            URI directory = URI.create("https://example.com/test/");
            if (PackAuthoring.enabledFor(PackSettings.MAIN, true) || PackAuthoring.enabledFor(directory, false))
                throw new AssertionError();
            return PackAuthoring.enabledFor(directory, true);
        }

        /// Even an already populated workspace must not enable custom installs or updates in CI or release builds.
        public static boolean customSubscription() throws Exception {
            var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic();
            var source = PackSettings.Subscription.parse("http://127.0.0.1:18961/test/",
                    Base64.getEncoder().encodeToString(key.getEncoded()));
            var configured = PackSettings.DEFAULT.select(source).approve(source);
            var installed = PackTrust.installed(configured);
            installed.checkDirectory(PackSettings.MAIN);
            if (!Distribution.DEVELOPMENT) {
                if (PackSettings.current().custom() != null)
                    throw new AssertionError();
                try {
                    installed.checkDirectory(source.uri());
                    throw new AssertionError();
                } catch (java.io.IOException ignored) {
                    // The workspace key cannot enable HTTP in a production context.
                }
                try {
                    PackTrust.custom(source);
                    throw new AssertionError();
                } catch (GeneralSecurityException expected) {
                    return false;
                }
            }
            PackTrust.custom(source).checkDirectory(source.uri());
            installed.checkDirectory(source.uri());
            return true;
        }

        /// Decode the configured production keys and check the first-install URL without network access.
        public static String productionDirectory() throws Exception {
            URI directory = URI.create(Distribution.PACK_ROOT).resolve("main/");
            PackTrust.production().checkDirectory(directory);
            return directory.toString();
        }

        /// Only the release marker may prevent a valid ephemeral key from entering the test factory.
        public static boolean acceptsDevelopmentKey() throws Exception {
            var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic();
            try {
                PackTrust.development(List.of(Base64.getEncoder().encodeToString(key.getEncoded())), true);
                return true;
            } catch (GeneralSecurityException e) {
                if (!Distribution.RELEASE || !"Development pack keys disabled".equals(e.getMessage()))
                    throw e;
                return false;
            }
        }
    }
}
