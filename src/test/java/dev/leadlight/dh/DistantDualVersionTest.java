package dev.leadlight.dh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.leadlight.glsl.DistantVertex;
import dev.leadlight.render.DistantMesh;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Self-contained tests verifying dual Distant Horizons 3.3 and 3.4 support across vertex layouts,
 * Metal rendering API correction, and 3-arg/4-arg terrain proxy dispatch.
 */
class DistantDualVersionTest {

	enum FakeApi {
		VULKAN,
		OPEN_GL,
		UNKNOWN
	}

	static final class FakeRenderWrapper {
		private FakeApi renderApi;
	}

	enum FakePass {
		OPAQUE,
		OPAQUE_WITHOUT_SSAO,
		TRANSPARENT
	}

	public interface FakeV34Renderer {
		void render(Object params, FakePass pass, FakeList containers);
	}

	public interface FakeV33Renderer {
		void render(Object params, boolean opaque, FakeList containers, Object profiler);
	}

	public static final class FakeList {
		private final List<Object> items;

		FakeList(List<Object> items) {
			this.items = items;
		}

		public int size() {
			return this.items.size();
		}

		public Object get(int index) {
			return this.items.get(index);
		}
	}

	public static final class FakeWrapper {
		public Object vertexGpuBuffer;
		public int indexCount;
		public int vertexCount;
		public boolean uploaded;

		public Object getIndexGpuBuffer() {
			return null;
		}
	}

	public static final class FakeVec3i {
		public final int x;
		public final int y;
		public final int z;

		FakeVec3i(int x, int y, int z) {
			this.x = x;
			this.y = y;
			this.z = z;
		}
	}

	public static final class FakeBlockPos {
		private final int x;
		private final int y;
		private final int z;

		FakeBlockPos(int x, int y, int z) {
			this.x = x;
			this.y = y;
			this.z = z;
		}

		public int getX() {
			return this.x;
		}

		public int getY() {
			return this.y;
		}

		public int getZ() {
			return this.z;
		}
	}

	public static final class FakeV34Container {
		private final Object[] opaque;
		private final Object[] withoutSsao;
		private final Object[] transparent;
		private final FakeVec3i corner;

		FakeV34Container(Object[] opaque, Object[] withoutSsao, Object[] transparent,
				FakeVec3i corner) {
			this.opaque = opaque;
			this.withoutSsao = withoutSsao;
			this.transparent = transparent;
			this.corner = corner;
		}

		public Object[] getVboOpaqueWrappers() {
			return this.opaque;
		}

		public Object[] getVboWithoutSsaoWrappers() {
			return this.withoutSsao;
		}

		public Object[] getVboTransparentWrappers() {
			return this.transparent;
		}

		public FakeVec3i getMinCornerBlockPos() {
			return this.corner;
		}
	}

	public static final class FakeV33Container {
		public final Object[] vboOpaqueWrappers;
		public final Object[] vboTransparentWrappers;
		public final FakeBlockPos minCornerBlockPos;

		FakeV33Container(Object[] opaque, Object[] transparent, FakeBlockPos corner) {
			this.vboOpaqueWrappers = opaque;
			this.vboTransparentWrappers = transparent;
			this.minCornerBlockPos = corner;
		}
	}

	@AfterEach
	void tearDown() {
		DhLods.resetForTest();
	}

	@Test
	void distantVertexAndMeshSupportBothV33AndV34Layouts() throws ReflectiveOperationException {
		Set<String> reads = DistantVertex.reads(Set.of("of_Color", "of_Normal"),
				Map.of("dhMaterialId", "int"));

		List<String> v33Carried = DistantVertex.carried(reads, false);
		List<String> v34Carried = DistantVertex.carried(reads, true);

		assertFalse(v33Carried.contains(DistantVertex.OFFSET));
		assertTrue(v34Carried.contains(DistantVertex.OFFSET));
		assertEquals(DistantVertex.OFFSET, v34Carried.getLast());

		assertEquals(DistantMesh.STRIDE, DistantMesh.stride(v33Carried));
		assertEquals(DistantMesh.STRIDE_V34, DistantMesh.stride(v34Carried));

		String v33Prologue = String.join("\n",
				DistantVertex.prologue(v33Carried, Set.of("of_Color", "of_Normal"),
						Map.of("dhMaterialId", "int")));
		assertFalse(v33Prologue.contains("in uvec4 offsetData;"));
		assertFalse(v33Prologue.contains("ofDistantPosition"));
		assertTrue(v33Prologue.contains("of_Vertex = vec4(vec3(vPosition) + of_SectionOffset"));

		String v34Prologue = String.join("\n",
				DistantVertex.prologue(v34Carried, Set.of("of_Color", "of_Normal"),
						Map.of("dhMaterialId", "int")));
		assertTrue(v34Prologue.contains("in uvec4 offsetData;"));
		assertTrue(v34Prologue.contains("vec3 ofDistantPosition()"));
		assertTrue(v34Prologue.contains("(offsetData.w & 1u) != 0u"));
		assertTrue(v34Prologue.contains("(offsetData.w & 2u) != 0u"));

		// Verify actual VertexFormat construction for both full and minimal attribute subsets.
		Method formatMethod = DistantMesh.class.getDeclaredMethod("format", List.class);
		formatMethod.setAccessible(true);
		Object v33Full = formatMethod.invoke(null, v33Carried);
		Object v34Full = formatMethod.invoke(null, v34Carried);
		Object v33Minimal = formatMethod.invoke(null,
				List.of(DistantVertex.POSITION, DistantVertex.META));
		Object v34Minimal = formatMethod.invoke(null,
				List.of(DistantVertex.POSITION, DistantVertex.META, DistantVertex.OFFSET));

		assertEquals(16, vertexSize(v33Full));
		assertEquals(24, vertexSize(v34Full));
		assertEquals(16, vertexSize(v33Minimal));
		assertEquals(24, vertexSize(v34Minimal));
	}

	private static int vertexSize(Object vertexFormat) throws ReflectiveOperationException {
		for (String name : List.of("getVertexSize", "vertexSize")) {
			try {
				return (Integer) vertexFormat.getClass().getMethod(name).invoke(vertexFormat);
			} catch (NoSuchMethodException ignored) {
				// Try alternate MC 26.2/26.3 accessor name.
			}
		}
		throw new AssertionError("No vertex size getter on " + vertexFormat.getClass());
	}

	@Test
	void fixMetalRenderingApiCorrectsOpenGlAndUnknownAndUpdatesCachedField() {
		assertTrue(DhLods.isVulkanApi(FakeApi.VULKAN));
		assertFalse(DhLods.isVulkanApi(FakeApi.OPEN_GL));
		assertFalse(DhLods.isVulkanApi(FakeApi.UNKNOWN));
		assertFalse(DhLods.isVulkanApi(null));

		FakeRenderWrapper wrapper = new FakeRenderWrapper();
		wrapper.renderApi = FakeApi.OPEN_GL;
		assertSame(FakeApi.VULKAN, DhLods.fixMetalRenderingApi(wrapper, FakeApi.OPEN_GL));
		assertSame(FakeApi.VULKAN, wrapper.renderApi);

		wrapper.renderApi = FakeApi.UNKNOWN;
		assertSame(FakeApi.VULKAN, DhLods.fixMetalRenderingApi(wrapper, FakeApi.UNKNOWN));
		assertSame(FakeApi.VULKAN, wrapper.renderApi);

		assertSame(FakeApi.VULKAN, DhLods.fixMetalRenderingApi(wrapper, FakeApi.VULKAN));
		assertNull(DhLods.fixMetalRenderingApi(wrapper, null));
		assertEquals("plain", DhLods.fixMetalRenderingApi(wrapper, "plain"));
	}

	@Test
	void v34ProxySuppressesOpaqueWithoutSsaoWhenTakenAndRestoresOnHandBack()
			throws ReflectiveOperationException {
		List<FakePass> fallbackCalls = new ArrayList<>();
		FakeV34Renderer fallback = (params, pass, containers) -> fallbackCalls.add(pass);

		List<Boolean> drawCalls = new ArrayList<>();
		FakeV34Renderer proxy = (FakeV34Renderer) DhLods.bindForTest(true, FakeV34Renderer.class,
				fallback, FakeV34Container.class, FakeList.class, FakeWrapper.class,
				(opaque, sections) -> {
					drawCalls.add(opaque);
					return true;
				});

		assertSame(proxy, DhLods.terrainRenderer(fallback));
		assertNotSame(fallback, DhLods.terrainRenderer(fallback));

		FakeList list = new FakeList(List.of(new FakeV34Container(
				new Object[0], new Object[0], new Object[0], new FakeVec3i(0, 0, 0))));

		proxy.render(new Object(), FakePass.OPAQUE, list);
		proxy.render(new Object(), FakePass.OPAQUE_WITHOUT_SSAO, list);
		proxy.render(new Object(), FakePass.TRANSPARENT, list);

		assertEquals(List.of(true, false), drawCalls);
		assertTrue(fallbackCalls.isEmpty());

		DhLods.handBack();
		assertSame(fallback, DhLods.terrainRenderer(fallback));
	}

	@Test
	void v34ProxyHandsBackBothOpaquePassesWithoutDoubleDrawAndToleratesNullWrappers()
			throws ReflectiveOperationException {
		List<FakePass> fallbackCalls = new ArrayList<>();
		FakeV34Renderer fallback = (params, pass, containers) -> fallbackCalls.add(pass);

		AtomicInteger drawCalls = new AtomicInteger();
		FakeV34Renderer proxy = (FakeV34Renderer) DhLods.bindForTest(true, FakeV34Renderer.class,
				fallback, FakeV34Container.class, FakeList.class, FakeWrapper.class,
				(opaque, sections) -> {
					drawCalls.incrementAndGet();
					return false;
				});

		// Null wrapper arrays in a container must not throw NPE or disable takeover.
		FakeList list = new FakeList(List.of(
				new FakeV34Container(null, null, null, new FakeVec3i(16, 0, 16))));

		proxy.render(new Object(), FakePass.OPAQUE, list);
		proxy.render(new Object(), FakePass.OPAQUE_WITHOUT_SSAO, list);
		proxy.render(new Object(), FakePass.TRANSPARENT, list);

		assertTrue(DhLods.usable());
		// DrawSink called once for OPAQUE and once for TRANSPARENT, never a second time for
		// OPAQUE_WITHOUT_SSAO after OPAQUE already fell back.
		assertEquals(2, drawCalls.get());
		assertEquals(List.of(FakePass.OPAQUE, FakePass.OPAQUE_WITHOUT_SSAO, FakePass.TRANSPARENT),
				fallbackCalls);
	}

	@Test
	void v33ProxyFourArgDispatchWorksForBothTakenAndFallback()
			throws ReflectiveOperationException {
		List<Boolean> fallbackCalls = new ArrayList<>();
		FakeV33Renderer fallback = (params, opaque, containers, profiler) -> fallbackCalls.add(opaque);

		List<Boolean> drawCalls = new ArrayList<>();
		FakeV33Renderer proxy = (FakeV33Renderer) DhLods.bindForTest(false, FakeV33Renderer.class,
				fallback, FakeV33Container.class, FakeList.class, FakeWrapper.class,
				(opaque, sections) -> {
					drawCalls.add(opaque);
					return opaque;
				});

		FakeList list = new FakeList(List.of(
				new FakeV33Container(null, null, new FakeBlockPos(0, 64, 0))));

		proxy.render(new Object(), true, list, new Object());
		proxy.render(new Object(), false, list, new Object());

		assertTrue(DhLods.usable());
		assertEquals(List.of(true, false), drawCalls);
		assertEquals(List.of(false), fallbackCalls);
	}
}
