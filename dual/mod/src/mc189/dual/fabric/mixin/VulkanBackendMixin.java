package mc189.dual.fabric.mixin;

import mc189.dual.lw3.Hook26;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Vulkan в общем окне (оно с OpenGL) не поднять, а своё окно ему открывать нельзя: в режиме — только OpenGL. */
@Mixin(targets = "com.mojang.renderpearl.backend.vulkan.VulkanBackend", priority = 1500) // выше других модов (Sodium тоже правит окно): при споре правок побеждает наша
public class VulkanBackendMixin {
    @Redirect(method = "createWindow", at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_CreateWindow(Ljava/lang/CharSequence;IIJ)J"))
    private long honoka$window(CharSequence title, int w, int h, long flags) {
        return Hook26.vulkanWindow(title, w, h, flags);
    }
}
