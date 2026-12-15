package dev.leadlight.sodium;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@link SodiumRegionOffset} detection of Sodium's split fractional camera offset and
 * in-place push-constant adjustment for both direct and heap buffers.
 */
class SodiumRegionOffsetTest {

	@SuppressWarnings("unused")
	private static final class LegacyGlobalUniforms {
	}

	@SuppressWarnings("unused")
	private static final class SplitGlobalUniforms {
		float cameraOffsetX() {
			return 0.0f;
		}
	}

	@SuppressWarnings("unused")
	private static final class LegacyChunkRenderer {
		static float getCameraTranslation(int chunkBlockPos, int cameraBlockPos, float cameraPos) {
			return (float) (chunkBlockPos - cameraBlockPos) - cameraPos;
		}
	}

	@SuppressWarnings("unused")
	private static final class SplitChunkRenderer {
		static float getCameraTranslation(int chunkBlockPos, int cameraBlockPos) {
			return (float) (chunkBlockPos - cameraBlockPos);
		}
	}

	@Test
	void detectsSplitCameraOffsetAcrossSodiumShapes() {
		assertFalse(SodiumRegionOffset.detectSplitCameraOffset(LegacyGlobalUniforms.class,
				LegacyChunkRenderer.class));
		assertTrue(SodiumRegionOffset.detectSplitCameraOffset(SplitGlobalUniforms.class,
				SplitChunkRenderer.class));
		// Even if a future Sodium inlines getCameraTranslation, GlobalUniforms.cameraOffsetX wins.
		assertTrue(SodiumRegionOffset.detectSplitCameraOffset(SplitGlobalUniforms.class,
				LegacyGlobalUniforms.class));
		// Fallback to 2-arg getCameraTranslation when GlobalUniforms class is absent.
		assertTrue(SodiumRegionOffset.detectSplitCameraOffset(null, SplitChunkRenderer.class));
		assertFalse(SodiumRegionOffset.detectSplitCameraOffset(null, LegacyChunkRenderer.class));
	}

	@Test
	void detectsLiveClasspathSodiumVersion() {
		boolean expectedSplit = false;
		try {
			Class<?> renderer = Class.forName(
					"net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer");
			renderer.getDeclaredMethod("getCameraTranslation", int.class, int.class);
			expectedSplit = true;
		} catch (ReflectiveOperationException ignored) {
		}
		assertEquals(expectedSplit, SodiumRegionOffset.splitCameraOffset());
	}

	@Test
	void subtractsFractionalOffsetFromDirectPushConstantsAndPreservesTrailingFields() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			ByteBuffer buf = stack.malloc(20);
			long addr = MemoryUtil.memAddress(buf);
			// Positive camera example: originX=0, camera.x=100.3 -> intX=100, fracX=0.3
			// Negative camera example: originZ=-128, camera.z=-100.3 -> intZ=-100, fracZ=-0.3
			MemoryUtil.memPutFloat(addr, -100.0f);
			MemoryUtil.memPutFloat(addr + 4L, 64.0f);
			MemoryUtil.memPutFloat(addr + 8L, -28.0f);
			MemoryUtil.memPutInt(addr + 12L, 12345);
			MemoryUtil.memPutInt(addr + 16L, 67890);

			SodiumRegionOffset.subtractFractionalOffset(buf, 0.3f, 0.75f, -0.3f);

			assertEquals(0, buf.position());
			assertEquals(20, buf.limit());
			assertEquals(-100.3f, MemoryUtil.memGetFloat(addr), 1e-5f);
			assertEquals(63.25f, MemoryUtil.memGetFloat(addr + 4L), 1e-5f);
			assertEquals(-27.7f, MemoryUtil.memGetFloat(addr + 8L), 1e-5f);
			assertEquals(12345, MemoryUtil.memGetInt(addr + 12L));
			assertEquals(67890, MemoryUtil.memGetInt(addr + 16L));
		}
	}

	@Test
	void subtractsFractionalOffsetFromHeapBufferAndIgnoresShortBuffers() {
		ByteBuffer buf = ByteBuffer.allocate(24).order(ByteOrder.nativeOrder());
		buf.position(4);
		buf.putFloat(4, 16.0f);
		buf.putFloat(8, -32.0f);
		buf.putFloat(12, 0.0f);
		buf.putInt(16, 42);
		buf.putInt(20, 99);

		SodiumRegionOffset.subtractFractionalOffset(buf, 0.25f, -0.5f, 0.125f);

		assertEquals(4, buf.position());
		assertEquals(15.75f, buf.getFloat(4), 1e-6f);
		assertEquals(-31.5f, buf.getFloat(8), 1e-6f);
		assertEquals(-0.125f, buf.getFloat(12), 1e-6f);
		assertEquals(42, buf.getInt(16));
		assertEquals(99, buf.getInt(20));

		// Short buffers (< 12 bytes) must be ignored cleanly.
		ByteBuffer shortBuf = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder());
		shortBuf.putFloat(0, 7.0f);
		SodiumRegionOffset.subtractFractionalOffset(shortBuf, 0.5f, 0.5f, 0.5f);
		assertEquals(7.0f, shortBuf.getFloat(0), 1e-6f);
	}
}
