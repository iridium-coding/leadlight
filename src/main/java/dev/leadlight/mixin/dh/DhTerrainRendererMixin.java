package dev.leadlight.mixin.dh;

import dev.leadlight.dh.DhLods;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Puts this engine in front of Distant Horizons 3.4's terrain renderer.
 * <p>
 * DH 3.4 asks its render definition for the terrain renderer on every pass, and the definition
 * answers with its own singleton instead of reading a field on {@code LodRenderer}. This mixin
 * intercepts that getter when DH 3.4 is present and delegates to {@link DhLods#terrainRenderer};
 * under DH 3.3 or when DH is absent, {@link Pseudo} and {@code require = 0} leave it inactive.
 */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.render.blaze.BlazeDhRenderApiDefinition",
		remap = false)
public abstract class DhTerrainRendererMixin {

	@Inject(method = "getTerrainRenderer", require = 0, at = @At("RETURN"), cancellable = true)
	private void leadlight$standInFront(CallbackInfoReturnable<Object> cir) {
		Object standing = cir.getReturnValue();
		Object chosen = DhLods.terrainRenderer(standing);
		if (chosen != standing) {
			cir.setReturnValue(chosen);
		}
	}
}
