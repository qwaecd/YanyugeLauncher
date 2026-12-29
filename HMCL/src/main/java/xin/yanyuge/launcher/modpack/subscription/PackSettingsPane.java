// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import xin.yanyuge.launcher.MetadataRequest;

import com.jfoenix.controls.JFXTextField;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.WeakChangeListener;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.jackhuang.hmcl.setting.LauncherSettings;
import org.jackhuang.hmcl.task.Schedulers;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.ui.construct.ComponentList;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import xin.yanyuge.launcher.Distribution;
import xin.yanyuge.launcher.modpack.subscription.PackSettings.Subscription;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.security.GeneralSecurityException;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

import static xin.yanyuge.launcher.Distribution.text;

/// Development-only editor. Drafts and verification results never enter the workspace automatically.
@NotNullByDefault
public final class PackSettingsPane extends VBox {
    /// Identifies the rejected input and its explanation until the draft changes.
    private static final PseudoClass INVALID = PseudoClass.getPseudoClass("pack-invalid");

    /// The current workspace, shared by test installation and the empty-repository shortcut.
    private final LauncherSettings settings;

    /// Full public directory, including the final slash.
    private final JFXTextField address = new JFXTextField();

    /// Public key input, normalized only on explicit save.
    private final JFXTextField key = new JFXTextField();

    /// Always shows the saved destination, independently of the editable draft.
    private final Label current = new Label();

    /// Plain text only, including values from a verified publication.
    private final Label result = new Label();

    /// The home dialog may save a different subscription while the preloaded settings page is detached.
    private final ChangeListener<@Nullable PackSettings> changed = (observable, before, after) -> {
        @Nullable var previous = before == null ? null : before.custom();
        @Nullable var next = after == null ? null : after.custom();
        if (!Objects.equals(previous, next)) {
            display(next);
            clearResult();
        }
    };

    /// Builds a workspace-local editor using the surrounding launcher settings controls.
    public PackSettingsPane(LauncherSettings settings) {
        this(settings, null);
    }

    /// The installation dialog can continue after the user saves a complete test subscription.
    PackSettingsPane(LauncherSettings settings, @Nullable Runnable onSave) {
        super(8);
        if (!Distribution.DEVELOPMENT)
            throw new IllegalStateException("Custom pack subscriptions disabled");
        this.settings = settings;
        if (onSave == null)
            settings.developmentPacksProperty().addListener(new WeakChangeListener<>(changed));
        getStyleClass().add("yanyuge-pack-settings");
        getStylesheets().add("/yanyuge/css/pack.css");
        current.getStyleClass().add("pack-target");
        current.setWrapText(true);
        result.setWrapText(true);
        result.setId("pack-result");
        result.visibleProperty().bind(result.textProperty().isNotEmpty());
        result.managedProperty().bind(result.visibleProperty());

        var fields = new GridPane();
        fields.setHgap(14);
        fields.setVgap(10);
        address.setId("pack-address");
        address.setPromptText("https://packs.example.com/test/");
        key.setId("pack-key");
        key.setPromptText(text("粘贴 Ed25519 公钥（Base64 或公钥 PEM）", "Paste an Ed25519 public key (Base64 or public PEM)"));
        fields.addRow(0, fieldLabel(text("订阅地址", "Directory URL"), address), address);
        fields.addRow(1, fieldLabel(text("测试公钥", "Test public key"), key), key);

        var help = new Label(text("粘贴团队提供的测试地址和公钥，保留地址末尾的 /。已有实例继续使用原订阅。",
                "Paste the team's test URL including its final / and the public key. Existing instances keep their subscriptions."));
        help.setWrapText(true);
        help.getStyleClass().add("subtitle");
        var verify = FXUtils.newBorderButton(text("验证订阅", "Verify subscription"));
        var save = FXUtils.newRaisedButton(text("保存订阅", "Save subscription"));
        var reset = FXUtils.newBorderButton(text("恢复默认", "Restore default"));
        verify.setId("pack-verify");
        save.setId("pack-save");
        reset.setId("pack-reset");
        var actions = new FlowPane(10, 8, verify, save);
        if (onSave == null)
            actions.getChildren().add(reset);
        else
            save.setText(text("保存并继续", "Save and continue"));
        actions.setAlignment(Pos.CENTER_LEFT);
        save.setDisable(!settings.isSavable());
        reset.setDisable(!settings.isSavable());
        verify.setOnAction(event -> {
            @Nullable Subscription draft = input();
            if (draft == null)
                return;
            fields.setDisable(true);
            actions.setDisable(true);
            result.setText(text("正在获取清单并验签…", "Fetching and verifying the manifest…"));
            CompletableFuture.supplyAsync(() -> preview(draft), Schedulers.io()).whenCompleteAsync((message, error) -> {
                fields.setDisable(false);
                actions.setDisable(false);
                result.setText(error == null ? message : text("验证失败。", "Verification failed."));
            }, Schedulers.javafx());
        });
        save.setOnAction(event -> {
            @Nullable Subscription draft = input();
            if (draft != null) {
                save(draft);
                if (onSave != null)
                    onSave.run();
            }
        });
        reset.setOnAction(event -> save(null));
        address.textProperty().addListener(observable -> clearResult());
        key.textProperty().addListener(observable -> clearResult());
        display(saved().custom());
        if (settings.developmentPacksProperty().getRawJson() != null)
            current.setText(text("订阅配置无法读取，请重新设置或恢复默认。", "Unreadable subscription. Save a new one or restore defaults."));
        if (!settings.isSavable())
            result.setText(text("当前工作区只读，只能验证订阅。", "This workspace is read-only. You can still verify a subscription."));
        var list = new ComponentList();
        list.getContent().add(new VBox(10, current, fields, help, actions, result));
        getChildren().addAll(ComponentList.createComponentListTitle(
                text("服务器整合包 · 开发测试", "Server pack · Development")), list);
    }

    /// Keep labels visible after pasting and let long URLs scroll inside their fields.
    private static Label fieldLabel(String caption, JFXTextField field) {
        var label = new Label(caption);
        label.setLabelFor(field);
        field.setMinWidth(0);
        field.setMaxWidth(Double.MAX_VALUE);
        GridPane.setHgrow(field, Priority.ALWAYS);
        return label;
    }

    /// Read the latest approvals, including any made since this page was constructed.
    private PackSettings saved() {
        return Objects.requireNonNullElse(settings.developmentPacksProperty().get(), PackSettings.DEFAULT);
    }

    /// The previous result no longer describes the current draft.
    private void clearResult() {
        address.pseudoClassStateChanged(INVALID, false);
        key.pseudoClassStateChanged(INVALID, false);
        result.pseudoClassStateChanged(INVALID, false);
        result.setText("");
    }

    /// Validate both fields before starting a request or changing any setting.
    private @Nullable Subscription input() {
        try {
            return Subscription.parse(address.getText(), key.getText());
        } catch (IllegalArgumentException e) {
            address.pseudoClassStateChanged(INVALID, true);
            result.setText(text("请填写以 / 结尾的 HTTPS 测试目录，或 http://127.0.0.1:端口/目录/。正式目录不可覆盖。",
                    "Use an HTTPS test directory ending in / or http://127.0.0.1:port/path/. The release directory is reserved."));
        } catch (GeneralSecurityException e) {
            key.pseudoClassStateChanged(INVALID, true);
            result.setText(text("测试公钥无效。请粘贴 CLI 的 publicKey 或 public-key.pem 内容，切勿输入私钥。",
                    "Invalid Ed25519 key. Paste the CLI publicKey or public-key.pem contents. Never paste a private key."));
        }
        result.pseudoClassStateChanged(INVALID, true);
        return null;
    }

    /// Commit a complete pair or restore the built-in first-install target in one HMCL property change.
    private void save(@Nullable Subscription source) {
        settings.developmentPacksProperty().set(saved().select(source));
        clearResult();
        display(source);
        result.setText(source == null ? text("已恢复默认订阅。", "Default subscription restored.")
                : text("已保存测试订阅。安装时会重新验签。", "Test subscription saved. Installation verifies the signature again."));
    }

    /// Reset the draft to the active choice and distinguish default from test installations.
    private void display(@Nullable Subscription source) {
        address.setText(source == null ? "" : source.directory());
        key.setText(source == null ? "" : source.publicKey());
        current.setText(source == null ? text("尚未配置测试订阅", "No test subscription configured")
                : text("测试订阅  ", "Test subscription  ") + source.directory()
                + text("\n空仓库首次启动时也会使用此订阅。", "\nThe first launch in an empty directory uses this subscription too."));
    }

    /// Fetch just the two metadata files using the installation client and return a sanitized summary.
    static String preview(Subscription source) {
        try {
            var pack = new PackClient(PackTrust.custom(source)).fetch(source.uri()).manifest();
            var game = pack.game();
            return text("验签通过  ", "Signature verified  ") + pack.name() + " (" + pack.id() + ")  ·  "
                    + pack.version() + "  ·  revision " + pack.revision()
                    + "\nMinecraft " + game.minecraft() + "  ·  " + game.loader().getPatchId() + " " + game.loaderVersion()
                    + "  ·  " + pack.files().size() + text(" 个文件", " files") + "\nSHA-256  " + source.fingerprint();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return text("验证已取消。", "Verification cancelled.");
        } catch (HttpTimeoutException e) {
            return text("获取清单或签名超时。", "The manifest or signature request timed out.");
        } catch (IOException e) {
            if (e instanceof MetadataRequest.HttpFailure http)
                return text("无法获取清单或签名  ", "Cannot fetch manifest or signature  ") + "HTTP " + http.status;
            if (e instanceof PackFailure failure && failure.kind == PackFailure.Kind.FORMAT)
                return text("已验签，但清单格式不符合协议。", "Signature verified, but the manifest format is invalid.");
            if (e instanceof PackFailure failure && failure.kind == PackFailure.Kind.SIGNATURE)
                return text("验签失败，请核对 public_url、测试公钥和清单签名。", "Check the public_url, test key and manifest signature.");
            return text("无法读取清单或签名，请检查网络和发布目录。", "Cannot read metadata. Check the network and publication directory.");
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return text("测试订阅地址或公钥无效。", "Invalid test directory or public key.");
        }
    }
}
