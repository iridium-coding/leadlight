package dev.leadlight.mixin.dh;

import dev.leadlight.HostReport;
import dev.leadlight.dh.DhLods;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Ensures Distant Horizons treats Metallum's Metal backend as Vulkan rather than OpenGL or
 * unknown across both DH 3.3 and DH 3.4.
 * <p>
 * DH 3.3 checks {@code backendName.equalsIgnoreCase("Vulkan")} and falls back to OpenGL, while
 * DH 3.4 checks {@code "OpenGL"} before {@code "Vulkan"} and falls back to {@code UNKNOWN} (and
 * Metallum 0.0.25's redirect on {@code equalsIgnoreCase} matches {@code "OpenGL"} first on Metal).
 * Injecting at {@code RETURN} coexists cleanly with Metallum's redirect without a mixin conflict
 * and corrects both the return value and DH's cached {@code renderApi} field on Metal.
 */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.wrappers.minecraft.MinecraftRenderWrapper",
		remap = false)
public abstract class DhRenderingApiMixin {

	@Inject(method = "getMcRenderingApi", require = 0, at = @At("RETURN"), cancellable = true)
	private void leadlight$metalUsesVulkanApi(CallbackInfoReturnable<Object> cir) {
		Object current = cir.getReturnValue();
		if (DhLods.isVulkanApi(current)) {
			return;
		}
		if (!"Metal".equalsIgnoreCase(HostReport.backend())) {
			return;
		}

		Object fixed = DhLods.fixMetalRenderingApi(this, current);
		if (fixed != current) {
			cir.setReturnValue(fixed);
		}
	}
}
