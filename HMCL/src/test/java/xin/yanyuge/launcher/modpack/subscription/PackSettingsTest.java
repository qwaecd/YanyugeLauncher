// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jackhuang.hmcl.setting.LauncherSettings;
import org.jackhuang.hmcl.util.DigestUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;
import xin.yanyuge.launcher.modpack.subscription.PackSettings.Subscription;

import java.io.IOException;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/// Local settings validation uses a public vector without creating a key pair or HTTP server.
@NotNullByDefault
class PackSettingsTest {
    /// Loopback address for a test subscription. No request is needed to validate these settings.
    private static final URI TEST = URI.create("http://127.0.0.1:18080/main/");

    /// Invalid input never selects a fallback, contacts a host or accepts a private-key envelope.
    @Test
    void developmentInput() throws Exception {
        for (String url : List.of("", "http://example.com/main/", "http://127.0.0.1/test/", "https://test.invalid:/pack/",
                "https://example.com/main", "https://example.com/../test/", "https://example.com/test/?q",
                "https://user@example.com/test/", "https://example.com/test/#part", PackSettings.MAIN.toString()))
            assertThrows(IllegalArgumentException.class, () -> Subscription.parse(url, PackFixture.VECTOR_KEY));
        for (String key : List.of("", "invalid", PackFixture.VECTOR_KEY + "suffix", "-----BEGIN PRIVATE KEY-----"))
            assertThrows(GeneralSecurityException.class, () -> Subscription.parse(TEST.toString(), key));
        String url = "https://example.com:443/test-2.0/";
        var source = Subscription.parse(" " + url + " ", "-----BEGIN PUBLIC KEY-----\n"
                + PackFixture.VECTOR_KEY + "\n-----END PUBLIC KEY-----");
        assertEquals(url, source.uri().toString());
        assertEquals(PackFixture.VECTOR_KEY, source.publicKey());
        assertEquals(DigestUtils.digestToString("SHA-256", Base64.getDecoder().decode(PackFixture.VECTOR_KEY)),
                source.fingerprint());
    }

    /// Preserve unrecognized workspace data until an explicit reset and isolate a damaged historical key.
    @Test
    void unknownWorkspaceSettings() throws Exception {
        var json = new JsonObject();
        json.addProperty("yanyugeDevelopmentPacks", "unsupported");
        var settings = LauncherSettings.fromJson(json);
        var property = settings.developmentPacksProperty();
        assertNotNull(property.getRawJson());
        assertEquals(json.get("yanyugeDevelopmentPacks"),
                JsonParser.parseString(settings.toJson()).getAsJsonObject().get("yanyugeDevelopmentPacks"));
        property.set(PackSettings.DEFAULT);
        assertNull(property.getRawJson());
        var damaged = new Subscription(TEST.toString(), "invalid");
        var installed = PackTrust.installed(PackSettings.DEFAULT.approve(damaged));
        installed.checkDirectory(PackSettings.MAIN);
        assertThrows(IOException.class, () -> installed.checkDirectory(TEST));
    }
}
