package cn.qwaecd.publisher.cli.project;

import cn.qwaecd.publisher.core.snapshot.VersionConflict;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.Map;

/// 两个入口共享同一套只读检查、应用确认和本地恢复参数。
@NotNullByDefault
public record SyncRequest(boolean summary, @Nullable String plan, @Unmodifiable Map<Integer, String> choices,
                   @Nullable String backup, @Nullable Integer detail) {
    /// 打开项目时仅读取签名元数据，无需扫描输入或构建候选。
    public static final SyncRequest SUMMARY = new SyncRequest(true, null, Map.of(), null, null);
    /// 明确查看差异时才扫描本地文件。
    public static final SyncRequest INSPECT = new SyncRequest(false, null, Map.of(), null, null);

    /// 立即固定冲突选择，后续只能引用本次计划中已知的文件编号。
    public SyncRequest {
        choices = Map.copyOf(choices);
    }

    /// 文件问题附上允许对外显示的相对位置，避免成员猜测是哪一项失败。
    public static String message(VersionConflict conflict) {
        String detail = message(java.util.Objects.requireNonNull(conflict.getMessage()));
        return conflict.path() == null ? detail : conflict.path() + "　" + detail;
    }

    /// 诊断同时供终端与页面展示，不输出底层系统路径。
    public static String message(String code) {
        return switch (code) {
            case "SYNC_REQUIRED" -> "签名包没有基于团队当前版本。请先检查项目更新，同步后重新打包。";
            case "SYNC_INSTANCE_OFF" -> "请选择已开启组包模式的测试实例。请在开发版启动器的实例设置中开启，或解除绑定后使用原项目。";
            case "SYNC_INSTANCE_INVALID" -> "组包实例或安装签名无法验证。请检查实例位置、测试公钥和启动器订阅，必要时解除绑定并重新选择。";
            case "SYNC_INSTANCE_TARGET" -> "实例订阅、整合包或游戏组件与当前目标不符。请切换到匹配的测试项目和目标，正式订阅无法绑定。";
            case "SYNC_INSTANCE_KEY" -> "团队签名与实例的测试公钥不符。请核对测试签名配置。更换公钥时，请在启动器重新验证和安装。";
            case "SYNC_INSTANCE_BUSY" -> "实例正在游玩、更新或同步。请先关闭游戏，等待其他操作完成后再试。";
            case "SYNC_INSTANCE_LOADER" -> "加载器版本有变化。请先另存修改，在启动器退出组包模式并完成更新，再开启组包模式并重新同步。";
            case "SYNC_CONFLICT" -> "还有分歧没有处理。请逐项选择保留本地或采用团队版本。";
            case "SYNC_MOD_CONFLICT" -> "同一模组有多份文件，无法判断要更新哪一份。请检查扫描中的重复模组，先将多余版本另存到项目外。";
            case "SYNC_MOD_METADATA" -> "本机识别的模组与团队记录不一致。请与发布人核对模组目录设置和工具版本，再检查更新。";
            case "SYNC_VOLUME" -> "无法在输入目录与备份之间安全移动文件。请将项目和输入目录放在同一个支持原子移动的磁盘分区。";
            case "SYNC_CHANGED" -> "文件、目标或团队版本已变动。请重新检查更新，再核对要保留的版本。";
            case "SYNC_DETAIL" -> "这项内容不支持配置对比。请选择标有可对比的小型 TOML 或 JSON 配置冲突。";
            case "SYNC_BACKUP_CHANGED" -> "同步后文件或版本已变动，已停止撤销。请先另存新的修改，并检查本地备份。";
            case "SYNC_RECOVERY" -> "上次同步没有完成。请在原项目和目标中恢复同步前的文件。";
            case "SYNC_PATH" -> "无法安全写入此位置。请检查是否有同名文件夹、路径被排除或文件受到保护。";
            case "SYNC_SCAN" -> "本地文件未通过扫描。请先检查文件夹、访问权限和扫描提示，再检查更新。";
            default -> "项目同步未完成，请核对项目文件和备份。";
        };
    }
}
