package dev.leadlight.sodium;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/**
 * Handles the region push-constant layout change between Sodium 0.9.2 and 0.9.3 on Minecraft 26.3.
 * <p>
 * Sodium 0.9.2 subtracted {@code camera.fracXYZ} directly inside
 * {@code DefaultChunkRenderer.getCameraTranslation(int, int, float)}, so the 20-byte
 * {@code OfSodiumRegion} push constant carried the full camera-relative region offset. Sodium 0.9.3
 * changed {@code getCameraTranslation(int, int)} to emit integer block deltas only and moved the
 * fractional offset into {@code u_Globals.u_CameraOffset}, which Leadlight's chunk vertex prologue
 * does not read. When running on Sodium 0.9.3+, this helper restores the fractional subtraction in
 * the push-constant buffer for Leadlight's own terrain pipelines while leaving Sodium's own chunk
 * shader passes untouched.
 */
public final class SodiumRegionOffset {

	private static final String GLOBAL_UNIFORMS_CLASS =
			"net.caffeinemc.mods.sodium.client.render.chunk.UniformBufferManager$GlobalUniforms";

	private static final boolean SPLIT_CAMERA_OFFSET = detectSplitCameraOffset();

	/** Added to {@code ShaderChunkRenderer} so {@code MixinDefaultChunkRenderer} can read its active pipeline. */
	public interface ActiveProgram {
		@Nullable RenderPipeline leadlight$activeProgram();
	}

	private SodiumRegionOffset() {
	}

	/** Whether the installed Sodium splits the fractional camera offset out of {@code u_RegionOffset}. */
	public static boolean splitCameraOffset() {
		return SPLIT_CAMERA_OFFSET;
	}

	/**
	 * Subtracts {@code (fracX, fracY, fracZ)} from the leading {@code vec3} region offset of
	 * Sodium's 20-byte push-constant buffer in place, leaving the trailing region age and id intact.
	 */
	public static void subtractFractionalOffset(ByteBuffer data, float fracX, float fracY,
			float fracZ) {
		if (data == null || data.remaining() < 12) {
			return;
		}
		if (data.isDirect()) {
			long address = MemoryUtil.memAddress(data);
			MemoryUtil.memPutFloat(address, MemoryUtil.memGetFloat(address) - fracX);
			MemoryUtil.memPutFloat(address + 4L, MemoryUtil.memGetFloat(address + 4L) - fracY);
			MemoryUtil.memPutFloat(address + 8L, MemoryUtil.memGetFloat(address + 8L) - fracZ);
			return;
		}
		int base = data.position();
		data.putFloat(base, data.getFloat(base) - fracX);
		data.putFloat(base + 4, data.getFloat(base + 4) - fracY);
		data.putFloat(base + 8, data.getFloat(base + 8) - fracZ);
	}

	private static boolean detectSplitCameraOffset() {
		Class<?> globalUniforms = null;
		try {
			globalUniforms = Class.forName(GLOBAL_UNIFORMS_CLASS, false,
					DefaultChunkRenderer.class.getClassLoader());
		} catch (ClassNotFoundException ignored) {
		}
		return detectSplitCameraOffset(globalUniforms, DefaultChunkRenderer.class);
	}

	static boolean detectSplitCameraOffset(@Nullable Class<?> globalUniformsClass,
			@Nullable Class<?> chunkRendererClass) {
		if (globalUniformsClass != null && hasMethod(globalUniformsClass, "cameraOffsetX")) {
			return true;
		}
		if (chunkRendererClass != null
				&& hasMethod(chunkRendererClass, "getCameraTranslation", int.class, int.class)
				&& !hasMethod(chunkRendererClass, "getCameraTranslation", int.class, int.class,
						float.class)) {
			return true;
		}
		return false;
	}

	private static boolean hasMethod(Class<?> owner, String name, Class<?>... params) {
		try {
			owner.getDeclaredMethod(name, params);
			return true;
		} catch (NoSuchMethodException e) {
			return false;
		}
	}
}
