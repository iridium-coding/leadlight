package dev.leadlight.mixin.dh;

import dev.leadlight.dh.DhLods;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Stands in front of Distant Horizons 3.4's render-definition singletons (terrain, meta, and
 * far-fade) while Leadlight draws the far terrain.
 * <p>
 * DH 3.4 asks its render definition for each renderer on every pass instead of holding mutable
 * fields on {@code LodRenderer}. Under DH 3.3 or when DH is absent, {@link Pseudo} and
 * {@code require = 0} leave these hooks inactive.
 */
@Pseudo
@Mixin(targets = "com.seibel.distanthorizons.common.render.blaze.BlazeDhRenderApiDefinition",
		remap = false)
public abstract class DhTerrainRendererMixin {

	@Inject(method = "getTerrainRenderer", require = 0, at = @At("RETURN"), cancellable = true)
	private void leadlight$standInFrontOfTerrain(CallbackInfoReturnable<Object> cir) {
		Object standing = cir.getReturnValue();
		Object chosen = DhLods.terrainRenderer(standing);
		if (chosen != standing) {
			cir.setReturnValue(chosen);
		}
	}

	@Inject(method = "getMetaRenderer", require = 0, at = @At("RETURN"), cancellable = true)
	private void leadlight$standInFrontOfMeta(CallbackInfoReturnable<Object> cir) {
		Object standing = cir.getReturnValue();
		Object chosen = DhLods.metaRenderer(standing);
		if (chosen != standing) {
			cir.setReturnValue(chosen);
		}
	}

	@Inject(method = "getFarFadeRenderer", require = 0, at = @At("RETURN"), cancellable = true)
	private void leadlight$standInFrontOfFarFade(CallbackInfoReturnable<Object> cir) {
		Object standing = cir.getReturnValue();
		Object chosen = DhLods.farFadeRenderer(standing);
		if (chosen != standing) {
			cir.setReturnValue(chosen);
		}
	}
}
