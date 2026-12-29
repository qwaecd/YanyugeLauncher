package cn.qwaecd.publisher.cli;

import cn.qwaecd.publisher.core.ScanResult;
import cn.qwaecd.publisher.core.SnapshotChecks;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// 将勾选结果投影到本次构建的内存配置。页面只能选择本次扫描给出的文件序号，不能提交文件系统路径。
@NotNullByDefault
final class WebSelection implements ScanCommand.Progress {
    /// 选择时的文件身份与用户确认的最终安装方式。
    @NotNullByDefault
    private record Choice(ScanResult.Entry entry, @Nullable Boolean required) {
    }

    /// 以已验证相对路径去重，用于工作锁内的第二次扫描。
    private final @Unmodifiable Map<String, Choice> selected;
    /// 可选择的来源策略对应到既有扫描选项。
    final @Unmodifiable Set<String> flags;
    /// 真实扫描和签名进度。
    private final WebFlow.Progress progress;
    /// 界面展示的候选目录，由项目目标决定。
    private final Path output;
    /// 用户准备替换的原清单摘要。尚无签名包时必须仍为空。
    private final @Nullable String expected;
    /// 已重新读取的候选文件数。
    private int checked;

    /// 只修改本次请求新加载的配置，保留原始 TOML 及所有排除和路径保护规则。
    WebSelection(JsonObject request, ScanResult scan, WebProject project, @Nullable String expected,
                 WebFlow.Progress progress) throws WebProblem {
        this.progress = progress;
        this.output = project.target.output;
        this.expected = expected;
        JsonObject config = project.config;
        if (!scan.errors().isEmpty())
            throw new WebProblem("SCAN_FAILED", "请先解决扫描问题并重新扫描。");
        if (!request.has("files") || !request.get("files").isJsonArray())
            throw WebProblem.invalid();
        var choices = new LinkedHashMap<String, Choice>();
        var policies = new HashMap<String, Boolean>();
        for (var element : request.getAsJsonArray("files")) {
            if (!element.isJsonObject())
                throw WebProblem.invalid();
            var item = element.getAsJsonObject();
            @Nullable var value = item.get("index");
            if (value == null || !value.toString().matches("0|[1-9][0-9]{0,8}"))
                throw WebProblem.invalid();
            int index = value.getAsInt();
            if (index >= scan.files().size())
                throw WebProblem.invalid();
            var file = scan.files().get(index);
            if (!file.status().equals("candidate") || choices.containsKey(file.path()))
                throw WebProblem.invalid();
            @Nullable Boolean required = file.required();
            if (item.has("required")) {
                var option = item.get("required");
                if (required == null || !option.isJsonPrimitive() || !option.getAsJsonPrimitive().isBoolean())
                    throw WebProblem.invalid();
                required = option.getAsBoolean();
            }
            choices.put(file.path(), new Choice(file, required));
            if (required != null) {
                for (String id : Objects.requireNonNull(file.modIds())) {
                    @Nullable Boolean old = policies.put(id, required);
                    if (old != null && !old.equals(required))
                        throw new WebProblem("MOD_POLICY_CONFLICT", "相同模组 ID 的安装方式必须一致，请检查重复的模组。");
                }
            }
        }
        if (choices.isEmpty())
            throw new WebProblem("EMPTY_SCAN", "请至少选择一个要打包的文件。");
        selected = Map.copyOf(choices);
        var omitted = project.connections.settings.omitted;
        for (var entry : scan.files()) {
            if (choices.containsKey(entry.path()))
                omitted.remove(entry.path());
            else if (entry.status().equals("candidate"))
                omitted.add(entry.path());
        }
        var paths = new JsonArray();
        choices.keySet().forEach(paths::add);
        config.getAsJsonObject("input").add("include", paths);
        // 策略按顶层 ID 生效。仅为所选模组生成规则，避免对未选文件产生虚假的缺失警告。
        var optional = new JsonArray();
        var required = new JsonArray();
        policies.forEach((id, mandatory) -> (mandatory ? required : optional).add(id));
        var mods = config.getAsJsonObject("mods");
        mods.add("required", required);
        mods.add("optional", optional);

        var pack = config.getAsJsonObject("pack");
        String version = WebProblem.text(request, "version").strip();
        if (version.isBlank() || version.chars().anyMatch(Character::isISOControl))
            throw new WebProblem("VERSION_INVALID", "请填写单行版本名称。");
        pack.addProperty("version", version);
        if (request.has("notes")) {
            String notes = WebProblem.text(request, "notes");
            pack.remove("changelog_file");
            pack.remove("changelog");
            if (!notes.isBlank())
                pack.addProperty("changelog", notes);
        }
        flags = switch (WebProblem.text(request, "mode")) {
            case "online" -> Set.of();
            case "refresh" -> Set.of("--refresh");
            case "offline" -> Set.of("--offline");
            case "local" -> {
                config.getAsJsonObject("sources").getAsJsonArray("force_local").add("**");
                yield Set.of("--no-external");
            }
            default -> throw WebProblem.invalid();
        };
    }

    /// 将来源确定前的扫描进度与用户确认的数量对齐。目录被替换时不报告超出总数的进度。
    @Override
    public void accept(String path) {
        checked++;
        progress.update("recheck", path, checked, checked <= selected.size() ? selected.size() : 0);
    }

    /// 禁止文件替换为目录后扩大发行范围，也拒绝勾选之后内容、身份或策略发生变化。
    @Override
    public void reviewed(ScanResult scan) throws IOException, GeneralSecurityException {
        if (!Objects.equals(expected, SnapshotChecks.localDigest(output)))
            throw new WebProblem("OUTPUT_CHANGED", "本地签名包已被其他任务更改。请重新打开项目，核对已有产物后再决定是否替换。");
        var remaining = new HashSet<>(selected.keySet());
        for (var entry : scan.files()) {
            @Nullable Choice choice = selected.get(entry.path());
            if (choice == null || !remaining.remove(entry.path()) || !entry.status().equals("candidate")
                    || !Objects.equals(choice.entry().sha256(), entry.sha256())
                    || !Objects.equals(choice.entry().kind(), entry.kind())
                    || !Objects.equals(choice.entry().policy(), entry.policy())
                    || !Objects.equals(choice.entry().modIds(), entry.modIds())
                    || !Objects.equals(choice.required(), entry.required()))
                throw changed();
        }
        if (!remaining.isEmpty() || !scan.errors().isEmpty())
            throw changed();
    }

    /// 当前模组尚未完成，进度只含之前已结束的查询。
    @Override
    public void resolving(String path, int completed, int total) {
        progress.update("sources", path, completed, total);
    }

    /// 重新选取之前不进行签名。
    private static WebProblem changed() {
        return new WebProblem("INPUT_CHANGED", "选中的文件或安装方式已变化。请重新扫描，核对范围后再打包。");
    }

    /// 所有文件的来源已确定。
    @Override
    public void signing() {
        progress.update("signing", "", 0, 0);
    }
}
