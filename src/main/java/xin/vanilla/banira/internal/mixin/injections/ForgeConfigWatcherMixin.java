package xin.vanilla.banira.internal.mixin.injections;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import net.minecraftforge.common.ForgeConfigSpec;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import xin.vanilla.banira.internal.forge.config.ForgeConfigFile;

@Mixin(targets = "net.minecraftforge.fml.config.ConfigFileTypeHandler$ConfigWatcher", remap = false)
public abstract class ForgeConfigWatcherMixin {
    @Shadow
    @Final
    private CommentedFileConfig commentedFileConfig;

    @Redirect(method = "run", at = @At(value = "INVOKE",
            target = "Lnet/minecraftforge/common/ForgeConfigSpec;isCorrect(Lcom/electronwill/nightconfig/core/CommentedConfig;)Z"))
    private boolean banira$checkReload(ForgeConfigSpec spec, CommentedConfig file) {
        // 受管文件已在 load 中校验注册项，保留同一 TOML 中的其他内容。
        return (file instanceof ForgeConfigFile && ((ForgeConfigFile) file).belongsTo(spec)) || spec.isCorrect(file);
    }

    @Redirect(method = "run", at = @At(value = "INVOKE",
            target = "Lnet/minecraftforge/common/ForgeConfigSpec;afterReload()V"))
    private void banira$watcherReload(ForgeConfigSpec spec) {
        // Managed load already invalidated caches under its monitor; leave other mods untouched.
        if (commentedFileConfig instanceof ForgeConfigFile
                && ((ForgeConfigFile) commentedFileConfig).belongsTo(spec)) return;
        spec.afterReload();
    }
}
