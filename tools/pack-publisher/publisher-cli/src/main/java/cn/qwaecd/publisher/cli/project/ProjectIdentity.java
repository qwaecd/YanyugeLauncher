package cn.qwaecd.publisher.cli.project;

import cn.qwaecd.publisher.core.AuthoringInstance;
import cn.qwaecd.publisher.core.snapshot.PackKeys;
import cn.qwaecd.publisher.core.snapshot.VersionConflict;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.List;

/// 仅加载目标身份和公钥。实例检测与绑定不需要配置存储或创建发布操作。
@NotNullByDefault
final class ProjectIdentity {
    /// 目标实例必须匹配当前项目的游戏与包标识。
    private final JsonObject config;
    /// 精确的签名绑定目录。
    final String url;
    /// 仅来自项目声明的公钥。
    final @Unmodifiable List<PublicKey> keys;

    /// 解析当前目标并加载公钥。
    ProjectIdentity(Path file, JsonObject config) throws GeneralSecurityException {
        this.config = config;
        String name = config.getAsJsonObject("publish").get("target").getAsString();
        url = config.getAsJsonObject("targets").getAsJsonObject(name).get("public_url").getAsString();
        var loaded = new ArrayList<PublicKey>();
        for (Path path : ProjectInputs.read(file, config).trustedKeys())
            loaded.add(PackKeys.trusted(path));
        keys = List.copyOf(loaded);
    }

    /// 发布目标的可信公钥独立核验实例，不接受标记或浏览器提供的新公钥。
    @Nullable AuthoringInstance instance(Path root, boolean required) throws VersionConflict {
        @Nullable var instance = AuthoringInstance.inspect(root, url, keys, required);
        if (instance != null)
            instance.checkProject(config);
        return instance;
    }
}
