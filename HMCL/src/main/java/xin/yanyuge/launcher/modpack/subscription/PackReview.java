// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher.modpack.subscription;

import org.jackhuang.hmcl.download.DefaultDependencyManager;
import org.jackhuang.hmcl.game.DefaultGameInstance;
import org.jetbrains.annotations.NotNullByDefault;
import xin.yanyuge.launcher.modpack.publication.PackPublication;

import java.util.Objects;

import static xin.yanyuge.launcher.Distribution.text;

/// Manual review and completion messages. No launch lease or launch preferences are used.
@NotNullByDefault
final class PackReview {
    /// Do not retain an approval after the dialog closes.
    private PackReview() {
    }

    /// A file-only commit also changes the version badge. A busy repository cannot undo this commit.
    static String updated(DefaultDependencyManager manager, DefaultGameInstance instance, PackPlan plan) {
        String message = instance.getId() + " · " + version(plan.target()) + "\n"
                + (plan.installed().equals(plan.target()) ? text("整合包修复完成。", "Pack repair complete.")
                : text("整合包更新完成。", "Pack update complete."));
        try {
            manager.getGameRepository().refresh();
        } catch (IllegalStateException busy) {
            message += "\n" + text("请稍后刷新实例列表。", "Please refresh the instance list later.");
        }
        return message;
    }

    /// Display the signed sequence as well as the label, which may be reused by the publisher.
    private static String version(PackPublication publication) {
        return publication.manifest().version() + " (#" + publication.manifest().revision() + ")";
    }

    /// Present a read-only comparison. Even a same-revision repair needs the player's consent.
    static String describe(DefaultGameInstance instance, PackPlan plan) {
        boolean same = plan.installed().equals(plan.target());
        String message = instance.getId() + " · " + version(plan.installed());
        if (same && plan.changes().isEmpty() && !plan.changesLoader()) {
            message += "\n" + text("整合包已是最新版本。", "The pack is up to date.");
            return message;
        }
        if (same)
            message += "\n" + text("已是最新版本，部分本地文件或组件需要修复。",
                    "The pack is current, but local files or components need repair.");
        else
            message += " → " + version(plan.target());
        if (!plan.changes().isEmpty()) {
            long removed = plan.changes().stream().filter(change -> change.target() == null).count();
            message += "\n" + text("新增或替换 %d 个文件，移除 %d 个文件。", "The update will add or replace %d files and remove %d.")
                    .formatted(plan.changes().size() - removed, removed);
        }
        if (plan.changesLoader() || plan.needsConfirmation()) {
            var component = plan.target().manifest().game();
            String actual = Objects.requireNonNullElse(Objects.requireNonNull(plan.loader()).actual(),
                    text("未安装或组件信息不一致", "Missing or inconsistent"));
            if (plan.needsConfirmation())
                message += "\n" + text("本地加载器与上次安装记录不一致。", "Local loader differs from the installed pack.");
            message += "\n" + component.loader().getPatchId() + " " + actual + " → " + component.loaderVersion();
        }
        return message;
    }

    /// A working copy is compared with the team version but never installed by this flow.
    static String editing(DefaultGameInstance instance, PackPublication target) {
        return instance.getId() + " · " + text("组包模式", "Editing mode") + "\n"
                + text("团队最新版本 ", "Latest team release ") + version(target) + "\n"
                + text("已保留你的本地修改。请在发布工具中查看差异并同步。",
                        "Your edits are preserved. Review changes and sync in the publisher.");
    }
}
