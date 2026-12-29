package cn.qwaecd.publisher.cli.project;

import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;

import java.io.PrintWriter;

/// 面向终端的同步摘要。只使用与网页相同的受限视图，完整字段由 --json 提供。
@NotNullByDefault
public final class SyncReport {
    /// 不保留上次计划。
    private SyncReport() {
    }

    /// 为旧版 JSON 消费者补齐展示标签，不把设置名称传回文件操作。
    static JsonObject display(JsonObject data) {
        if (data.has("entries")) {
            for (var entry : data.getAsJsonArray("entries")) {
                var row = entry.getAsJsonObject();
                if (row.has("field"))
                    row.addProperty("path", switch (row.get("field").getAsString()) {
                        case "loader" -> "加载器版本";
                        case "name" -> "整合包名称";
                        case "version" -> "版本名称";
                        default -> throw new IllegalArgumentException("Unknown project setting");
                    });
            }
        }
        return data;
    }

    /// 需要保留的目标和目录参数由用户自行沿用，命令提示不拼接原始参数或任意文件名。
    public static void print(PrintWriter out, JsonObject data) {
        String state = data.get("state").getAsString();
        switch (state) {
            case "EMPTY" -> out.println("所选目标暂无发布记录，可以准备首版。");
            case "RECOVERY" -> out.println("上次同步中断。请先恢复同步前的工作文件。");
            case "RESTORED" -> out.println("已恢复同步前的文件。请重新运行 sync，核对更新后再打包。");
            case "SYNCED" -> out.printf("已同步到团队版本 %s，本地文件变动 %d 项。请核对并重新打包。%n",
                    data.get("remoteVersion").getAsString(), data.get("updated").getAsInt());
            case "DETAIL" -> {
                out.println(data.get("path").getAsString() + "　仅比较可识别的开关和数值，选择会应用整份文件。");
                if (data.getAsJsonArray("differences").isEmpty())
                    out.println("没有可展示的配置项差异。请向修改人确认其他内容。");
                for (var element : data.getAsJsonArray("differences")) {
                    var row = element.getAsJsonObject();
                    out.printf("  %s (%s)　本地 %s　团队 %s%n", row.get("label").getAsString(),
                            row.get("key").getAsString(), row.get("local").getAsString(), row.get("remote").getAsString());
                }
            }
            default -> preview(out, data, state);
        }
        if (data.has("backup"))
            out.println("恢复本地文件可用 sync --restore " + data.get("backup").getAsString());
    }

    /// 保持输出序号与同次只读计划一致，不自动替用户决定冲突选项。
    private static void preview(PrintWriter out, JsonObject data, String state) {
        String base = data.has("baseVersion") ? data.get("baseVersion").getAsString()
                + "（序号 " + data.get("baseRevision").getAsString() + "）" : "首次接手，尚未确认";
        out.printf("本地基于 %s　团队版本 %s（序号 %s）%n", base, data.get("remoteVersion").getAsString(),
                data.get("remoteRevision").getAsString());
        boolean detail = false;
        for (var element : data.getAsJsonArray("entries")) {
            var row = element.getAsJsonObject();
            String action = row.get("action").getAsString();
            String label = switch (action) {
                case "ADD" -> "新增";
                case "UPDATE" -> "更新";
                case "REMOVE" -> "移除";
                case "BOTH" -> "双方一致";
                case "LOCAL" -> "保留本地";
                default -> "需要选择";
            };
            out.printf("[%d] %s　%s%s%n", row.get("index").getAsInt(), label, row.get("path").getAsString(),
                    row.has("canCompare") ? "　可对比" : "");
            detail |= row.has("canCompare");
            if (row.has("field") || action.equals("CONFLICT"))
                out.printf("    local  %s%n    remote %s%n", side(row, "local"), side(row, "remote"));
        }
        if (state.equals("CURRENT")) {
            out.println("已基于最新团队版本。可以继续准备下一版。");
            return;
        }
        String token = data.get("plan").getAsString();
        int count = data.get("conflicts").getAsInt();
        if (detail)
            out.println("只读对比可用 sync --detail <编号> --plan " + token);
        if (count > 0)
            out.printf("还有 %d 项需要选择。local 保留本地，remote 采用团队版本。只填写需要选择的编号。%n", count);
        out.println("请沿用相同的项目、目标和输入目录参数。确认后会自动备份，并只修改本机项目。");
        out.println("sync --apply --plan " + token + (count == 0 ? "" : " --resolve <编号=选择,…>"));
    }

    /// 缺少一侧明确表示移除，避免把操作误读为下载失败。
    private static String side(JsonObject row, String which) {
        if (row.has("field"))
            return row.get(which + "Value").getAsString();
        if (!row.has(which))
            return "不保留这个文件";
        if (which.equals("local") && row.has("localOmitted"))
            return "保留本地文件，继续不打包";
        var file = row.getAsJsonObject(which);
        String policy = file.has("required") ? file.get("required").getAsBoolean() ? "必须启用" : "可以停用"
                : file.get("policy").getAsString();
        return file.get("path").getAsString() + "　" + file.get("size").getAsLong() + " B　" + policy
                + "　SHA-256 " + file.get("sha256").getAsString().substring(0, 12) + "…";
    }
}
