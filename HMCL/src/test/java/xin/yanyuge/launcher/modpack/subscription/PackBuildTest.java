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
    @ValueSource(strings = {"development", "ci", "release"})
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
        }
    }

    /// The isolated loader has no dependency on JUnit, Gradle, a production endpoint or a key file.
    @NotNullByDefault
    public static final class Probe {
        /// Confirm the resource was read instead of accepting the launcher's fallback value.
        public static String identity() {
            return JarUtils.getAttribute("yanyuge.build", "missing");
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
