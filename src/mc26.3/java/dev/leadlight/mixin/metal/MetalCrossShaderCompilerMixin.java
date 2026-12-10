package dev.leadlight.mixin.metal;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.leadlight.metal.SamplerSlots;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.spvc.Spvc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;


/**
 * What Metallum's SPIR-V to MSL step is given beyond its own options, for the same two reasons
 * as on 26.2: fragment outputs padded to the components of their target, which Metal requires and
 * packs do not write, and constexpr-sampler baking when a stage reads more than sixteen active
 * textures (see {@link SamplerSlots}).
 * <p>
 * Metallum natively compacts per-stage sampler slots into {@code 0..K-1}; when a stage still
 * exceeds Metal's sixteen sampler slots, {@link SamplerSlots#remapCompacted} bakes {@code colortexN}
 * samplers into MSL constexpr samplers and re-compacts the remaining active samplers after
 * Metallum's placement (since SPIRV-Cross keeps the last placement of a binding). Pipelines whose
 * stages fit within sixteen samplers attach no table and use Metallum's native per-stage indices
 * directly.
 */
@Mixin(targets = "com.metallum.render.MetalCrossShaderCompiler", remap = false)
public abstract class MetalCrossShaderCompilerMixin {

	@Inject(method = "compile", at = @At("HEAD"), require = 1)
	private static void leadlight$begin(CallbackInfoReturnable<?> callback) {
		SamplerSlots.begin();
	}

	@Inject(method = "compile", at = @At("RETURN"), require = 1)
	private static void leadlight$keep(CallbackInfoReturnable<Object> callback) {
		byte[] slots = SamplerSlots.takeIfBaked();
		if (callback.getReturnValue() != null) {
			SamplerSlots.attach(callback.getReturnValue(), slots);
		}
	}

	@WrapOperation(method = "spirvToMsl", require = 1,
			at = @At(value = "INVOKE",
					target = "Lorg/lwjgl/util/spvc/Spvc;spvc_compiler_install_compiler_options(JJ)I"))
	private static int leadlight$options(long compiler, long options, Operation<Integer> original) {
		Spvc.spvc_compiler_options_set_bool(options,
				Spvc.SPVC_COMPILER_OPTION_MSL_PAD_FRAGMENT_OUTPUT_COMPONENTS, true);
		return original.call(compiler, options);
	}

	@WrapOperation(method = "spirvToMsl", require = 1,
			at = @At(value = "INVOKE",
					target = "Lcom/metallum/render/MetalCrossShaderCompiler;remapResourceBindings("
							+ "Lorg/lwjgl/system/MemoryStack;JJ[I)[I"))
	private static int[] leadlight$slots(MemoryStack stack, long compiler, long activeSet,
			int[] metalIndices, Operation<int[]> original) {
		int[] slots = original.call(stack, compiler, activeSet, metalIndices);
		return SamplerSlots.remapCompacted(compiler, activeSet, metalIndices, slots);
	}
}
