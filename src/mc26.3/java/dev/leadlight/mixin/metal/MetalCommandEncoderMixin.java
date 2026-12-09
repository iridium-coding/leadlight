package dev.leadlight.mixin.metal;

import com.metallum.render.LeadlightMetalBridge;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import dev.leadlight.metal.MetalEncoderAccess;
import dev.leadlight.metal.MetalViewport;
import dev.leadlight.render.MipmapCommands;
import io.github.kokodio.metaljvm.metal.MTLBlitCommandEncoder;
import io.github.kokodio.metaljvm.metal.MTLCommandBuffer;
import io.github.kokodio.metaljvm.metal.MTLFence;
import io.github.kokodio.metaljvm.metal.MTLTexture;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.foreign.MemorySegment;

/**
 * What the engine's dispatches, blits and mip chains need of Metallum 0.0.25's command encoder, as
 * native pointers ({@link MetalEncoderAccess}). Metallum 0.0.25 draws into several colour targets
 * itself, so the encoder half of the 26.2 build's multiple target support has no counterpart here.
 */
@Mixin(targets = "com.metallum.render.MetalCommandEncoder", remap = false)
public abstract class MetalCommandEncoderMixin
		implements MetalEncoderAccess, MipmapCommands, MetalViewport.Encoder {

	@Shadow
	@Final
	private MTLFence fence;

	@Unique
	private MetalViewport.@Nullable Pass leadlight$openPass;

	@Unique
	private boolean leadlight$viewportModified;

	@Shadow
	abstract void endEncoder();

	@Shadow
	abstract MTLCommandBuffer commandBuffer();

	@Shadow
	abstract MTLBlitCommandEncoder blitCommandEncoder();

	@Inject(method = "createRenderPass", at = @At("RETURN"), require = 1)
	private void leadlight$trackRenderPass(RenderPassDescriptor descriptor,
			CallbackInfoReturnable<RenderPassBackend> callback) {
		if (callback.getReturnValue() instanceof MetalViewport.Pass viewportPass) {
			viewportPass.leadlight$viewportEncoder(this);
			this.leadlight$openPass = viewportPass;
		}
	}

	@Inject(method = "submitRenderPass", at = @At("TAIL"), require = 1)
	private void leadlight$passSubmitted(CallbackInfo callback) {
		this.leadlight$openPass = null;
	}

	@Inject(method = "endEncoder", at = @At("TAIL"), require = 1)
	private void leadlight$ended(CallbackInfo callback) {
		this.leadlight$viewportModified = false;
	}

	@Override
	public MemorySegment leadlight$fence() {
		return MemorySegment.ofAddress(this.fence.handle());
	}

	@Override
	public MemorySegment leadlight$commandBuffer() {
		return MemorySegment.ofAddress(this.commandBuffer().handle());
	}

	@Override
	public void leadlight$endEncoder() {
		this.endEncoder();
	}

	@Override
	public MemorySegment leadlight$blit() {
		return MemorySegment.ofAddress(this.blitCommandEncoder().handle());
	}

	/**
	 * Fills a mip chain the way {@code glGenerateMipmap} does, which on Metal is one blit command.
	 * A depth format is refused, as Metal refuses it, and the caller then keeps its readers on the
	 * base level.
	 */
	@Override
	public boolean leadlight$generateMipmaps(GpuTexture texture) {
		if (texture.getMipLevels() <= 1 || texture.isClosed() || texture.getFormat().hasDepthAspect()) {
			return false;
		}

		LeadlightMetalBridge.flushPendingClear(this, texture);
		this.blitCommandEncoder().generateMipmapsForTexture(
				new MTLTexture(LeadlightMetalBridge.nativeHandle(texture).address()));
		this.endEncoder();
		LeadlightMetalBridge.markContentsDirty(texture);
		return true;
	}

	@Override
	public boolean leadlight$viewport(int x, int y, int width, int height) {
		if (this.leadlight$openPass == null || width <= 0 || height <= 0) {
			return false;
		}

		this.leadlight$openPass.leadlight$setViewport(x, y, width, height);
		return true;
	}

	@Override
	public boolean leadlight$viewportModified() {
		return this.leadlight$viewportModified;
	}

	@Override
	public void leadlight$markViewportModified(boolean modified) {
		this.leadlight$viewportModified = modified;
	}
}
