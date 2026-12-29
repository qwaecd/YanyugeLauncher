package cn.qwaecd.publisher.cli.web;

import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;

/// 界面可直接显示的诊断。底层文件和网络异常必须先转换为安全提示。
@NotNullByDefault
final class WebProblem extends IOException {
    /// 稳定的原因，便于界面给出下一步操作。
    final String code;

    /// 消息只来自本地常量、配置校验器或经过保护的扫描结果。
    WebProblem(String code, String message) {
        super(message);
        this.code = code;
    }

    /// 不将来自浏览器的非法参数或口令回显至页面。
    static WebProblem invalid() {
        return new WebProblem("INVALID_ARGUMENT", "提交的选项无效，请刷新页面并重新检查。");
    }

    /// 严格读取文本，禁止自动转换数字、布尔值和嵌套结构。
    static String text(JsonObject request, String key) throws WebProblem {
        @Nullable var value = request.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw invalid();
        return value.getAsString();
    }
}
