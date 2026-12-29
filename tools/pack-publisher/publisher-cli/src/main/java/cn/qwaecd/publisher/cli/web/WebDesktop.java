package cn.qwaecd.publisher.cli.web;

import cn.qwaecd.publisher.core.scan.ScanPaths;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.AWTError;
import java.awt.Desktop;
import java.awt.Dialog;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/// 本机的浏览器、文件选择器和文件夹入口。页面不能提交任意绝对路径或可执行命令。
@NotNullByDefault
final class WebDesktop {
    /// 仅提供当前桌面会话的能力。
    private WebDesktop() {
    }

    /// 无桌面支持时可继续使用终端已经指定的文件。
    static boolean available() {
        return !GraphicsEnvironment.isHeadless();
    }

    /// 默认浏览器不可用时由终端提供地址和一次启动内的配对码。
    static boolean browse(URI url) {
        try {
            if (available() && Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(url);
                return true;
            }
        } catch (IOException | UnsupportedOperationException | SecurityException ignored) {
            // 没有关联浏览器或系统拒绝自动启动。
        }
        return false;
    }

    /// 每次选择独立持有一个窗口。取消和确认以先完成者为准，不会误关下一次选择的窗口。
    @NotNullByDefault
    static final class Picker {
        /// 只有本机文件窗口可提交文件。用户取消或关闭窗口时返回空值。
        private final CompletableFuture<@Nullable File> answer = new CompletableFuture<>();
        /// 只在 AWT 事件线程读写。窗口尚未创建时也允许从网页取消。
        private @Nullable JDialog window;

        /// 取消只结束本次文件选择，不中断工作线程，也不影响项目或已生成的产物。
        boolean cancel() {
            if (!answer.complete(null))
                return false;
            SwingUtilities.invokeLater(() -> {
                if (window != null)
                    window.dispose();
            });
            return true;
        }

        /// 在后台等待本机选择或网页取消，返回前按用途检查选中对象及其所有父目录。
        @Nullable Path choose(String action, Path current) throws IOException, InterruptedException {
            if (!available())
                throw new IOException("HEADLESS");
            boolean instance = action.equals("choose-instance");
            boolean destination = action.equals("choose-output") || instance;
            boolean archive = action.equals("choose-archive");
            SwingUtilities.invokeLater(() -> show(current, destination, archive, instance));
            @Nullable File file;
            try {
                file = answer.get();
            } catch (ExecutionException e) {
                throw new IOException("PICKER_FAILED");
            } catch (InterruptedException e) {
                cancel();
                throw e;
            }
            if (file == null)
                return null;
            Path path = file.toPath().toAbsolutePath().normalize();
            if (destination ? !ScanPaths.check(path).isDirectory() : !ScanPaths.check(path).isRegularFile())
                throw new IOException("INVALID_FILE");
            return path;
        }

        /// 使用无父窗口的系统外观对话框，避免默认共享隐藏窗口使用户无法从任务栏找回选择器。
        private void show(Path current, boolean destination, boolean archive, boolean instance) {
            if (answer.isDone())
                return;
            try {
                try {
                    UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
                } catch (ReflectiveOperationException | UnsupportedLookAndFeelException ignored) {
                    // 系统外观不可用时仍可使用 Swing 默认选择器。
                }
                var chooser = new JFileChooser(current.toFile().getParentFile());
                if (destination) {
                    chooser.setDialogTitle(instance ? "选择组包实例文件夹，或选择包含 versions 的游戏目录"
                            : "选择存放项目的文件夹，将在其中新建 project 目录");
                    chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                } else {
                    chooser.setDialogTitle(archive ? "选择项目交接包" : "选择发布项目的 TOML 配置");
                    chooser.setAcceptAllFileFilterUsed(false);
                    chooser.setFileFilter(archive ? new FileNameExtensionFilter("项目交接包 (*.zip)", "zip")
                            : new FileNameExtensionFilter("项目配置 (*.toml)", "toml"));
                }
                chooser.setApproveButtonText("选择");
                var dialog = new JDialog((@Nullable Window) null, chooser.getDialogTitle(), Dialog.ModalityType.APPLICATION_MODAL);
                window = dialog;
                chooser.addActionListener(event -> {
                    if (JFileChooser.APPROVE_SELECTION.equals(event.getActionCommand()))
                        answer.complete(chooser.getSelectedFile());
                    dialog.dispose();
                });
                dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
                dialog.setContentPane(chooser);
                dialog.pack();
                dialog.setLocationRelativeTo(null);
                if (!answer.isDone())
                    dialog.setVisible(true);
                answer.complete(null);
            } catch (RuntimeException | AWTError failure) {
                answer.completeExceptionally(failure);
            } finally {
                if (window != null)
                    window.dispose();
                window = null;
            }
        }
    }

    /// 仅打开当前项目已声明且通过普通目录检查的游戏输入目录。
    static void openInput(Path root) throws IOException {
        if (!available() || !ScanPaths.check(root).isDirectory() || !Desktop.isDesktopSupported()
                || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN))
            throw new IOException("NO_DESKTOP");
        Desktop.getDesktop().open(root.toFile());
    }
}
