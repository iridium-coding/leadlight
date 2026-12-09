package dev.leadlight.dh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Verifies Distant Horizons post-pass muting and per-frame gating against synthetic doubles so no
 * external Distant Horizons jar or shader pack is needed.
 */
class DhPostMuteTest {

	public interface FakeMetaRenderer {
		void runRenderPassSetup(Object params);

		void clearDhDepthAndColorTextures(Object params);

		void copyToMcTexture(Object params);

		void runRenderPassCleanup(Object params);
	}

	public interface FakeFarFadeRenderer {
		void render(Object params);
	}

	public enum FakeVboState {
		UPLOADING,
		RENDER
	}

	public enum FakeFadeMode {
		NONE,
		SINGLE_PASS,
		DOUBLE_PASS
	}

	public static final class FakeConfigEntry<T> {
		private final boolean allowApiOverride;
		private final T trueValue;
		private T apiValue;
		private String apiUser;

		public FakeConfigEntry(T trueValue, boolean allowApiOverride) {
			this.trueValue = trueValue;
			this.allowApiOverride = allowApiOverride;
		}

		public boolean getAllowApiOverride() {
			return this.allowApiOverride;
		}

		public void setApiValue(T value, String caller) {
			this.apiValue = value;
			this.apiUser = caller;
		}

		public T get() {
			return this.allowApiOverride && this.apiValue != null ? this.apiValue : this.trueValue;
		}

		public T getTrueValue() {
			return this.trueValue;
		}

		public T getApiValue() {
			return this.apiValue;
		}

		public String getApiUser() {
			return this.apiUser;
		}
	}

	public static final class FakeGenericVbo {
		public int uploadedBoxCount;
		private FakeVboState state;

		public FakeGenericVbo(FakeVboState state, int uploadedBoxCount) {
			this.state = state;
			this.uploadedBoxCount = uploadedBoxCount;
		}

		public FakeVboState getState() {
			return this.state;
		}
	}

	public static final class FakeBoxGroup {
		public boolean active;
		public Object vertexBufferContainer;

		public FakeBoxGroup(boolean active, Object vertexBufferContainer) {
			this.active = active;
			this.vertexBufferContainer = vertexBufferContainer;
		}
	}

	public static final class FakeGenericRenderer {
		private final Map<Long, FakeBoxGroup> boxGroupById = new ConcurrentHashMap<>();

		public void put(long id, FakeBoxGroup group) {
			this.boxGroupById.put(id, group);
		}
	}

	public static final class FakeRenderParams {
		public Object genericRenderer;

		public FakeRenderParams(Object genericRenderer) {
			this.genericRenderer = genericRenderer;
		}
	}

	private static DhLods.PostCheck fakePostCheck(FakeConfigEntry<Boolean> enableGeneric,
			FakeConfigEntry<Boolean> debugWireframe, FakeConfigEntry<Boolean> positionFinder)
			throws ReflectiveOperationException {
		var genericField = FakeRenderParams.class.getDeclaredField("genericRenderer");
		var groupsField = FakeGenericRenderer.class.getDeclaredField("boxGroupById");
		groupsField.setAccessible(true);
		var activeField = FakeBoxGroup.class.getDeclaredField("active");
		var containerField = FakeBoxGroup.class.getDeclaredField("vertexBufferContainer");
		var boxCountField = FakeGenericVbo.class.getDeclaredField("uploadedBoxCount");
		var stateMethod = FakeGenericVbo.class.getMethod("getState");

		return new DhLods.PostCheck(enableGeneric, genericField, FakeGenericRenderer.class,
				groupsField, activeField, containerField, FakeGenericVbo.class, boxCountField,
				stateMethod, FakeVboState.RENDER, debugWireframe, positionFinder);
	}

	@Test
	void configEntryApiOverrideAppliesAndClearsWithoutMutatingTrueValue()
			throws ReflectiveOperationException {
		FakeConfigEntry<Boolean> aa = new FakeConfigEntry<>(Boolean.TRUE, true);
		FakeConfigEntry<FakeFadeMode> fade = new FakeConfigEntry<>(FakeFadeMode.DOUBLE_PASS, true);

		assertTrue(DhLods.setConfigEntryApiValue(aa, Boolean.FALSE, "Leadlight"));
		assertTrue(DhLods.setConfigEntryApiValue(fade, FakeFadeMode.NONE, "Leadlight"));

		assertEquals(Boolean.FALSE, aa.get());
		assertEquals(Boolean.TRUE, aa.getTrueValue());
		assertEquals("Leadlight", aa.getApiUser());

		assertEquals(FakeFadeMode.NONE, fade.get());
		assertEquals(FakeFadeMode.DOUBLE_PASS, fade.getTrueValue());
		assertEquals("Leadlight", fade.getApiUser());

		assertTrue(DhLods.setConfigEntryApiValue(aa, null, null));
		assertTrue(DhLods.setConfigEntryApiValue(fade, null, null));

		assertEquals(Boolean.TRUE, aa.get());
		assertNull(aa.getApiValue());
		assertNull(aa.getApiUser());
		assertEquals(FakeFadeMode.DOUBLE_PASS, fade.get());
		assertNull(fade.getApiValue());
		assertNull(fade.getApiUser());
	}

	@Test
	void configEntryApiOverrideRefusesLockedOrNullEntries() throws ReflectiveOperationException {
		FakeConfigEntry<Boolean> locked = new FakeConfigEntry<>(Boolean.TRUE, false);

		assertFalse(DhLods.setConfigEntryApiValue(null, Boolean.FALSE, "Leadlight"));
		assertFalse(DhLods.setConfigEntryApiValue(locked, Boolean.FALSE, "Leadlight"));
		assertEquals(Boolean.TRUE, locked.get());
		assertNull(locked.getApiValue());
	}

	@Test
	void proxiesSkipFarFadeAndCopyWhenDhBufferIsEmptyAndKeepSetupCleanup()
			throws ReflectiveOperationException {
		FakeConfigEntry<Boolean> enableGeneric = new FakeConfigEntry<>(Boolean.TRUE, true);
		FakeConfigEntry<Boolean> debugWireframe = new FakeConfigEntry<>(Boolean.FALSE, true);
		FakeConfigEntry<Boolean> positionFinder = new FakeConfigEntry<>(Boolean.FALSE, true);
		DhLods.PostCheck check = fakePostCheck(enableGeneric, debugWireframe, positionFinder);
		DhLods.PostGate gate = new DhLods.PostGate();

		AtomicInteger setupCalls = new AtomicInteger();
		AtomicInteger clearCalls = new AtomicInteger();
		AtomicInteger copyCalls = new AtomicInteger();
		AtomicInteger cleanupCalls = new AtomicInteger();
		AtomicInteger farFadeCalls = new AtomicInteger();

		FakeMetaRenderer originalMeta = new FakeMetaRenderer() {
			@Override
			public void runRenderPassSetup(Object params) {
				setupCalls.incrementAndGet();
			}

			@Override
			public void clearDhDepthAndColorTextures(Object params) {
				clearCalls.incrementAndGet();
			}

			@Override
			public void copyToMcTexture(Object params) {
				copyCalls.incrementAndGet();
			}

			@Override
			public void runRenderPassCleanup(Object params) {
				cleanupCalls.incrementAndGet();
			}
		};
		FakeFarFadeRenderer originalFarFade = params -> farFadeCalls.incrementAndGet();

		FakeMetaRenderer metaProxy = (FakeMetaRenderer) DhLods.createMetaProxy(
				FakeMetaRenderer.class, () -> originalMeta, () -> true, gate, check);
		FakeFarFadeRenderer farFadeProxy = (FakeFarFadeRenderer) DhLods.createFarFadeProxy(
				FakeFarFadeRenderer.class, () -> originalFarFade, () -> true, gate, check);

		FakeGenericRenderer generic = new FakeGenericRenderer();
		// Muted DH clouds (active=false) and empty DH beacon group (active=true, uploadedBoxCount=0)
		// must not trigger farFade or copyToMcTexture.
		generic.put(1L, new FakeBoxGroup(false, new FakeGenericVbo(FakeVboState.RENDER, 64)));
		generic.put(2L, new FakeBoxGroup(true, new FakeGenericVbo(FakeVboState.RENDER, 0)));
		generic.put(3L, new FakeBoxGroup(true, new FakeGenericVbo(FakeVboState.UPLOADING, 12)));
		FakeRenderParams params = new FakeRenderParams(generic);

		metaProxy.runRenderPassSetup(params);
		metaProxy.clearDhDepthAndColorTextures(params);
		farFadeProxy.render(params);
		metaProxy.copyToMcTexture(params);
		metaProxy.runRenderPassCleanup(params);

		assertEquals(1, setupCalls.get());
		assertEquals(1, clearCalls.get());
		assertEquals(0, farFadeCalls.get());
		assertEquals(0, copyCalls.get());
		assertEquals(1, cleanupCalls.get());
	}

	@Test
	void proxiesPassThroughBothOnTerrainFallbackAndResetNextFrame()
			throws ReflectiveOperationException {
		FakeConfigEntry<Boolean> enableGeneric = new FakeConfigEntry<>(Boolean.TRUE, true);
		FakeConfigEntry<Boolean> debugWireframe = new FakeConfigEntry<>(Boolean.FALSE, true);
		FakeConfigEntry<Boolean> positionFinder = new FakeConfigEntry<>(Boolean.FALSE, true);
		DhLods.PostCheck check = fakePostCheck(enableGeneric, debugWireframe, positionFinder);
		DhLods.PostGate gate = new DhLods.PostGate();

		AtomicInteger copyCalls = new AtomicInteger();
		AtomicInteger farFadeCalls = new AtomicInteger();
		FakeMetaRenderer originalMeta = new FakeMetaRenderer() {
			@Override
			public void runRenderPassSetup(Object params) {
			}

			@Override
			public void clearDhDepthAndColorTextures(Object params) {
			}

			@Override
			public void copyToMcTexture(Object params) {
				copyCalls.incrementAndGet();
			}

			@Override
			public void runRenderPassCleanup(Object params) {
			}
		};
		FakeFarFadeRenderer originalFarFade = params -> farFadeCalls.incrementAndGet();

		FakeMetaRenderer metaProxy = (FakeMetaRenderer) DhLods.createMetaProxy(
				FakeMetaRenderer.class, () -> originalMeta, () -> true, gate, check);
		FakeFarFadeRenderer farFadeProxy = (FakeFarFadeRenderer) DhLods.createFarFadeProxy(
				FakeFarFadeRenderer.class, () -> originalFarFade, () -> true, gate, check);
		FakeRenderParams params = new FakeRenderParams(new FakeGenericRenderer());

		// Frame 1: DH rendered fallback terrain -> both farFade and copyToMcTexture must run.
		metaProxy.clearDhDepthAndColorTextures(params);
		gate.onTerrainFallback();
		farFadeProxy.render(params);
		metaProxy.copyToMcTexture(params);
		assertEquals(1, farFadeCalls.get());
		assertEquals(1, copyCalls.get());

		// Frame 2: Leadlight claimed terrain -> clear resets fallback state and both skip again.
		metaProxy.clearDhDepthAndColorTextures(params);
		farFadeProxy.render(params);
		metaProxy.copyToMcTexture(params);
		assertEquals(1, farFadeCalls.get());
		assertEquals(1, copyCalls.get());
	}

	@Test
	void postCheckPreservesActiveGenericObjectsDebugWireframesAndUnknownRenderers()
			throws ReflectiveOperationException {
		FakeConfigEntry<Boolean> enableGeneric = new FakeConfigEntry<>(Boolean.TRUE, true);
		FakeConfigEntry<Boolean> debugWireframe = new FakeConfigEntry<>(Boolean.FALSE, true);
		FakeConfigEntry<Boolean> positionFinder = new FakeConfigEntry<>(Boolean.FALSE, true);
		DhLods.PostCheck check = fakePostCheck(enableGeneric, debugWireframe, positionFinder);

		FakeGenericRenderer generic = new FakeGenericRenderer();
		generic.put(1L, new FakeBoxGroup(true, new FakeGenericVbo(FakeVboState.RENDER, 4)));
		FakeRenderParams activeParams = new FakeRenderParams(generic);

		assertTrue(check.hasActiveGenericObjects(activeParams));
		assertFalse(check.debugWireframesEnabled());

		// Globally disabling generic rendering overrides active box groups.
		enableGeneric.setApiValue(Boolean.FALSE, "Test");
		assertFalse(check.hasActiveGenericObjects(activeParams));
		enableGeneric.setApiValue(null, null);

		// Unrecognized generic renderer fails conservatively so generic objects are never hidden.
		assertTrue(check.hasActiveGenericObjects(new FakeRenderParams(new Object())));
		assertTrue(DhLods.PostCheck.CONSERVATIVE.hasActiveGenericObjects(activeParams));

		// Enabling debug wireframes or position finder lets post passes composite overlays.
		debugWireframe.setApiValue(Boolean.TRUE, "Test");
		assertTrue(check.debugWireframesEnabled());
		debugWireframe.setApiValue(null, null);
		positionFinder.setApiValue(Boolean.TRUE, "Test");
		assertTrue(check.debugWireframesEnabled());
	}

	@Test
	void farFadeAndCopyToMcStayCoupledWithinOneFrameAndSupportDh32WithoutFarFade()
			throws ReflectiveOperationException {
		FakeConfigEntry<Boolean> enableGeneric = new FakeConfigEntry<>(Boolean.TRUE, true);
		FakeConfigEntry<Boolean> debugWireframe = new FakeConfigEntry<>(Boolean.FALSE, true);
		FakeConfigEntry<Boolean> positionFinder = new FakeConfigEntry<>(Boolean.FALSE, true);
		DhLods.PostCheck check = fakePostCheck(enableGeneric, debugWireframe, positionFinder);
		DhLods.PostGate gate = new DhLods.PostGate();

		AtomicInteger copyCalls = new AtomicInteger();
		AtomicInteger farFadeCalls = new AtomicInteger();
		AtomicBoolean enabled = new AtomicBoolean(true);

		FakeMetaRenderer originalMeta = new FakeMetaRenderer() {
			@Override
			public void runRenderPassSetup(Object params) {
			}

			@Override
			public void clearDhDepthAndColorTextures(Object params) {
			}

			@Override
			public void copyToMcTexture(Object params) {
				copyCalls.incrementAndGet();
			}

			@Override
			public void runRenderPassCleanup(Object params) {
			}
		};
		FakeFarFadeRenderer originalFarFade = params -> farFadeCalls.incrementAndGet();

		FakeMetaRenderer metaProxy = (FakeMetaRenderer) DhLods.createMetaProxy(
				FakeMetaRenderer.class, () -> originalMeta, enabled::get, gate, check);
		FakeFarFadeRenderer farFadeProxy = (FakeFarFadeRenderer) DhLods.createFarFadeProxy(
				FakeFarFadeRenderer.class, () -> originalFarFade, enabled::get, gate, check);
		FakeRenderParams params = new FakeRenderParams(new FakeGenericRenderer());

		// Coupled decision: if farFade skips, copyToMcTexture must also skip even if debug flips
		// between them so the cleared DH buffer can never overwrite Minecraft's main target.
		metaProxy.clearDhDepthAndColorTextures(params);
		farFadeProxy.render(params);
		debugWireframe.setApiValue(Boolean.TRUE, "Test");
		metaProxy.copyToMcTexture(params);
		assertEquals(0, farFadeCalls.get());
		assertEquals(0, copyCalls.get());
		debugWireframe.setApiValue(null, null);

		// DH 3.2 shape (no farFadeRenderer called): copyToMcTexture still skips when empty and runs
		// when terrain fell back.
		metaProxy.clearDhDepthAndColorTextures(params);
		metaProxy.copyToMcTexture(params);
		assertEquals(0, copyCalls.get());

		metaProxy.clearDhDepthAndColorTextures(params);
		gate.onTerrainFallback();
		metaProxy.copyToMcTexture(params);
		assertEquals(1, copyCalls.get());

		// Disabled gate passes both straight through to originals.
		enabled.set(false);
		metaProxy.clearDhDepthAndColorTextures(params);
		farFadeProxy.render(params);
		metaProxy.copyToMcTexture(params);
		assertEquals(1, farFadeCalls.get());
		assertEquals(2, copyCalls.get());
	}

	static final class FakeV34GenericRegister {
		private final java.util.List<Object> groups = new java.util.ArrayList<>();

		public java.util.Collection<Object> getRenderBoxList() {
			return this.groups;
		}
	}

	static final class FakeV34RenderParam {
		public final FakeV34GenericRegister genericRegister;

		FakeV34RenderParam(FakeV34GenericRegister genericRegister) {
			this.genericRegister = genericRegister;
		}
	}

	@Test
	void postCheckSupportsDh34GenericRegisterShape() throws ReflectiveOperationException {
		FakeConfigEntry<Boolean> enableGeneric = new FakeConfigEntry<>(Boolean.TRUE, true);
		FakeConfigEntry<Boolean> debugWireframe = new FakeConfigEntry<>(Boolean.FALSE, true);
		FakeConfigEntry<Boolean> positionFinder = new FakeConfigEntry<>(Boolean.FALSE, true);

		java.lang.reflect.Field activeField = FakeBoxGroup.class.getDeclaredField("active");
		activeField.setAccessible(true);
		java.lang.reflect.Field containerField =
				FakeBoxGroup.class.getDeclaredField("vertexBufferContainer");
		containerField.setAccessible(true);
		java.lang.reflect.Field boxCountField =
				FakeGenericVbo.class.getDeclaredField("uploadedBoxCount");
		boxCountField.setAccessible(true);

		DhLods.PostCheck check = new DhLods.PostCheck(
				enableGeneric, null, null, null,
				FakeV34RenderParam.class.getField("genericRegister"),
				FakeV34GenericRegister.class.getMethod("getRenderBoxList"),
				activeField, containerField, FakeGenericVbo.class,
				boxCountField, FakeGenericVbo.class.getMethod("getState"),
				FakeVboState.RENDER, debugWireframe, positionFinder);

		FakeV34GenericRegister register = new FakeV34GenericRegister();
		FakeV34RenderParam params = new FakeV34RenderParam(register);

		// Empty register -> nothing drawn into DH's buffer.
		assertFalse(check.hasActiveGenericObjects(params));

		// Inactive or unuploaded box group -> still false.
		register.groups.add(new FakeBoxGroup(false, new FakeGenericVbo(FakeVboState.RENDER, 4)));
		register.groups.add(new FakeBoxGroup(true, new FakeGenericVbo(FakeVboState.UPLOADING, 4)));
		assertFalse(check.hasActiveGenericObjects(params));

		// Active uploaded box group -> true (preserves DH beacons/clouds/generic boxes).
		register.groups.add(new FakeBoxGroup(true, new FakeGenericVbo(FakeVboState.RENDER, 2)));
		assertTrue(check.hasActiveGenericObjects(params));

		// Disabling generic rendering overrides cleanly.
		enableGeneric.setApiValue(Boolean.FALSE, "Test");
		assertFalse(check.hasActiveGenericObjects(params));
	}
}
