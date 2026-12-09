package dev.leadlight.dh;

import dev.leadlight.render.DistantDraw;
import dev.leadlight.render.DistantMesh;
import dev.leadlight.render.timing.PassTimings;
import dev.leadlight.Leadlight;

import com.mojang.blaze3d.GpuDeviceLossException;
import com.mojang.blaze3d.buffers.GpuBuffer;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Distant Horizons' own LOD geometry, taken where that mod hands it to its renderer.
 * <p>
 * <strong>Why the published road is not taken.</strong> The three interfaces a mod is meant to
 * substitute a shader through, {@code IDhApiShaderProgram},
 * {@code IDhApiGenericObjectShaderProgram} and {@code IDhApiFramebuffer}, are the ones Iris takes
 * ({@code compat/dh/DHCompatInternal.java:67-99}), and every one of them speaks in OpenGL names: a
 * program identifier, an attribute location, a framebuffer identifier. None of the three exists on
 * this backend, so what they publish is not a road that is hard to walk here, it is a road that
 * cannot be walked at all.
 * <p>
 * <strong>What is taken instead is one interface with one method.</strong> DH holds the pass that
 * draws its terrain behind {@code IDhTerrainRenderer}, bound into its own singleton injector by
 * {@code core/wrapperInterfaces/render/AbstractDhRenderApiDefinition.java:76} and read out of it
 * once by {@code core/render/renderer/LodRenderer.java:86}. That one method is handed the frame's
 * parameters and DH's own set of buffer containers, which is the whole of the far terrain: on the
 * Blaze backend each container holds ordinary blaze3d buffers, a {@code GpuBuffer} for its vertices
 * and another for its indices
 * ({@code common/render/blaze/wrappers/buffer/BlazeVertexBufferWrapper.java:42-51}), and the vertex
 * format DH built them with already carries the two attributes it added for Iris. Standing in that
 * one place reaches the geometry without reaching for anything DH draws it with.
 * <p>
 * Everything is by name, for the reason {@link DhDepth} gives in full: DH is not a dependency this
 * can be built against, and tying the repository to one jar on one machine is worse than a
 * reflective road that stays quiet on a DH which cannot answer it. Nothing here throws into a frame.
 * Every failure resolves once, says so once, and leaves DH drawing its own far terrain for the rest
 * of the session, which is the picture this engine draws without this class.
 */
public final class DhLods {

	/** DH 3.4+ terrain renderer interface served from {@code BlazeDhRenderApiDefinition}. */
	private static final String TERRAIN_RENDERER_V34 = "com.seibel.distanthorizons.api.interfaces."
			+ "render.renderDef.IDhApiTerrainRenderer";

	/** DH 3.2/3.3 terrain renderer interface held in {@code LodRenderer.terrainRenderer}. */
	private static final String TERRAIN_RENDERER_V33 =
			"com.seibel.distanthorizons.core.wrapperInterfaces.render.renderPass.IDhTerrainRenderer";

	/** DH 3.4+ read-only list interface passed to {@code IDhApiTerrainRenderer.render}. */
	private static final String READ_ONLY_LIST =
			"com.seibel.distanthorizons.api.objects.util.IDhApiReadOnlyList";

	/** The renderer that reads DH 3.2/3.3's interface out of the injector and keeps it in a field. */
	private static final String LOD_RENDERER =
			"com.seibel.distanthorizons.core.render.renderer.LodRenderer";

	private static final String BUFFER_CONTAINER = "com.seibel.distanthorizons.core.dataObjects."
			+ "render.bufferBuilding.LodBufferContainer";

	/**
	 * What the containers arrive in: a set of DH's own, which is no {@code Collection}.
	 * <p>
	 * Sorted in its name alone, so nothing here may read an order into it. Its {@code add} appends
	 * and never sorts, and the comparator it is built with is used by one constructor, the one
	 * taking a {@code Collection}, which is not the one DH calls
	 * ({@code core/util/objects/SortedArraySet.java:42-61} against
	 * {@code core/render/RenderBufferHandler.java:105}). What the walk below therefore reads is the
	 * order the quad tree's own {@code enabledSections} list holds, frustum culling aside.
	 */
	private static final String SORTED_SET =
			"com.seibel.distanthorizons.core.util.objects.SortedArraySet";

	private static final String BUFFER_WRAPPER = "com.seibel.distanthorizons.common.render.blaze."
			+ "wrappers.buffer.BlazeVertexBufferWrapper";

	/** Where DH publishes what is only there once it has started, its proxy and its config alike. */
	private static final String DELAYED = "com.seibel.distanthorizons.api.DhApi$Delayed";

	/** Optional DH post-pass interfaces and config classes (DH 3.2/3.3 and DH 3.4+ Blaze builds). */
	private static final String META_RENDERER_V34 =
			"com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiMetaRenderer";
	private static final String FAR_FADE_RENDERER_V34 =
			"com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiFarFadeRenderer";
	private static final String RENDER_PARAM_V34 =
			"com.seibel.distanthorizons.core.render.RenderParam";
	private static final String GENERIC_VBO_STATE_V34 = "com.seibel.distanthorizons.api.interfaces."
			+ "render.renderDef.objects.IDhApiGenericObjectVertexBufferContainer$EState";
	private static final String META_RENDERER =
			"com.seibel.distanthorizons.core.wrapperInterfaces.render.renderPass.IDhMetaRenderer";
	private static final String FAR_FADE_RENDERER =
			"com.seibel.distanthorizons.core.wrapperInterfaces.render.renderPass.IDhFarFadeRenderer";
	private static final String RENDER_PARAMS =
			"com.seibel.distanthorizons.core.render.RenderParams";
	private static final String GENERIC_RENDERER =
			"com.seibel.distanthorizons.common.render.blaze.BlazeDhGenericObjectRenderer";
	private static final String BOX_GROUP =
			"com.seibel.distanthorizons.core.render.renderer.RenderableBoxGroup";
	private static final String GENERIC_VBO = "com.seibel.distanthorizons.common.render.blaze."
			+ "objects.BlazeGenericObjectVertexContainer";
	private static final String GENERIC_VBO_STATE = "com.seibel.distanthorizons.core."
			+ "wrapperInterfaces.render.objects.IDhGenericObjectVertexBufferContainer$EState";
	private static final String CONFIG_GRAPHICS =
			"com.seibel.distanthorizons.core.config.Config$Client$Advanced$Graphics";
	private static final String CONFIG_QUALITY =
			"com.seibel.distanthorizons.core.config.Config$Client$Advanced$Graphics$Quality";
	private static final String CONFIG_GENERIC =
			"com.seibel.distanthorizons.core.config.Config$Client$Advanced$Graphics$GenericRendering";
	private static final String CONFIG_DEBUG_WIREFRAME =
			"com.seibel.distanthorizons.core.config.Config$Client$Advanced$Debugging$DebugWireframe";
	private static final String CONFIG_POSITION_FINDER =
			"com.seibel.distanthorizons.core.config.Config$Client$Advanced$Debugging$PositionFinder";
	private static final String FADE_MODE =
			"com.seibel.distanthorizons.api.enums.config.EDhApiMcRenderingFadeMode";

	/** The two DH post passes this engine holds off, and the answer of a config not published yet. */
	private static final int SWITCHES = 2;
	private static final int UNREACHED = -1;

	/** What {@link #listed} holds when it holds nothing, shared so that forgetting costs nothing. */
	private static final Object[] NOTHING = new Object[0];

	private static boolean resolved;

	/**
	 * Volatile for the one reader off the render thread, {@code DistantProgram.warmAhead}: it
	 * asks whether the far terrain family's pipelines are worth compiling ahead, and a stale
	 * answer there costs a skipped or a wasted warm-up, never an image.
	 */
	private static volatile boolean usable;

	/**
	 * Lightweight classpath probe for DH 3.4+'s 24-byte vertex layout, kept separate from
	 * {@link #resolved} so pack warmup can select the right format without initializing DH classes.
	 */
	private static volatile Boolean v34Detected;

	/** True when {@link #resolve()} bound DH 3.4+'s {@code IDhApiTerrainRenderer} path. */
	private static volatile boolean v34;

	/** Active takeover flag read by {@code DhTerrainRendererMixin} under DH 3.4+. */
	private static volatile boolean taken;

	/**
	 * Whether DH 3.4's {@code OPAQUE} pass was drawn by the pack this frame, so the paired
	 * {@code OPAQUE_WITHOUT_SSAO} pass either skips or falls back in lockstep.
	 */
	private static boolean opaqueTaken;

	/** Logged once per session when {@link #fixMetalRenderingApi} corrects DH's backend enum. */
	private static volatile boolean apiFixLogged;

	/** Draw callback seam, defaulted to {@link DistantDraw#draw} and overridable in unit tests. */
	@FunctionalInterface
	interface DrawSink {
		boolean draw(boolean opaque, List<Section> sections);
	}

	private static DrawSink drawSink = DistantDraw::draw;

	/**
	 * Whether DH's far terrain is currently taken out of it. False before {@link #install} first
	 * resolves, and dropped for good when DH stops cooperating mid-session: once it falls it
	 * never comes back up.
	 */
	public static boolean usable() {
		return usable;
	}

	/**
	 * Whether DH 3.4+'s 24-byte vertex layout (carrying sub-block {@code offsetData}) is present on
	 * the classpath. Uses {@code initialize = false} so main-menu warmup never triggers DH static
	 * initialization.
	 */
	public static boolean hasSubBlockOffset() {
		Boolean cached = v34Detected;
		if (cached != null) {
			return cached;
		}

		boolean detected;
		try {
			Class.forName(TERRAIN_RENDERER_V34, false, DhLods.class.getClassLoader());
			detected = true;
		} catch (ClassNotFoundException | LinkageError e) {
			detected = false;
		}
		v34Detected = detected;
		return detected;
	}

	/** Fast check for {@link dev.leadlight.mixin.dh.DhRenderingApiMixin}. */
	public static boolean isVulkanApi(Object current) {
		return current instanceof Enum<?> api && "VULKAN".equals(api.name());
	}

	/**
	 * Corrects DH's rendering API enum to {@code VULKAN} when running on Metal (both DH 3.3 and
	 * DH 3.4, including under Metallum 0.0.25's overly broad {@code equalsIgnoreCase} redirect) and
	 * updates {@code MinecraftRenderWrapper.renderApi} so cached reads agree.
	 */
	@SuppressWarnings({ "unchecked", "rawtypes" })
	public static Object fixMetalRenderingApi(Object wrapper, Object current) {
		if (!(current instanceof Enum<?> api) || "VULKAN".equals(api.name())) {
			return current;
		}

		Object vulkan;
		try {
			vulkan = Enum.valueOf((Class<? extends Enum>) api.getDeclaringClass(), "VULKAN");
		} catch (IllegalArgumentException e) {
			return current;
		}

		if (wrapper != null) {
			updateCachedRenderApi(wrapper, vulkan);
		}
		if (!apiFixLogged) {
			apiFixLogged = true;
			Leadlight.logger().info("Distant Horizons' rendering API corrected from {} to VULKAN "
					+ "on Metal", api.name());
		}
		return vulkan;
	}

	private static void updateCachedRenderApi(Object wrapper, Object vulkan) {
		for (Class<?> type = wrapper.getClass(); type != null; type = type.getSuperclass()) {
			try {
				Field field = type.getDeclaredField("renderApi");
				if (field.getType().isInstance(vulkan)) {
					field.setAccessible(true);
					field.set(wrapper, vulkan);
				}
				return;
			} catch (NoSuchFieldException ignored) {
				// Walk up superclass chain.
			} catch (ReflectiveOperationException | RuntimeException e) {
				return;
			}
		}
	}

	/** The road to DH's own switch that moves its water half behind the deferred stage. */
	private static Field renderProxyField;
	private static Method deferTransparentMethod;

	/** Whether that switch has been thrown, which sticks until {@link #restore} lets go of it. */
	private static boolean deferred;

	/**
	 * Whether the two switches of DH's own post passes have been REACHED, which is what makes
	 * whatever took among them this engine's to hand back in {@link #restore}. Not whether both
	 * took: DH answers each one on its own, and one that refused is still one asked once and not
	 * every frame after.
	 */
	private static boolean muted;

	/** False once the road to those two has been walked and failed, which it will fail again. */
	private static boolean mutable = true;

	/**
	 * Optional DH 3.3+ post-pass config entries ({@code enableAntiAliasing} and
	 * {@code vanillaFadeMode}) that are not exposed on {@code IDhApiGraphicsConfig} but expose DH's
	 * own non-destructive {@code setApiValue} override slot. Resolved once; null on DH 3.2.
	 */
	private static boolean extraResolved;
	private static boolean extraMutable = true;
	private static boolean extraMuted;
	private static boolean aaMuted;
	private static boolean vanillaFadeMuted;
	private static Object aaConfigEntry;
	private static Object vanillaFadeConfigEntry;
	private static Object vanillaFadeNone;

	/**
	 * Whether DH's own clouds are held off for the pack being drawn, which is the one thing
	 * {@link #clouds} may hand back. Reached and not taken: a switch DH refused is still one asked
	 * once rather than every frame.
	 */
	private static boolean cloudsHeld;

	/** False once the road to DH's cloud switch has been walked and failed, or DH is not there. */
	private static boolean cloudsHoldable = true;

	/** The renderer DH bound for itself, which everything this engine does not serve falls back on. */
	private static Object original;

	/** What stands in its place, kept so that a frame can tell whether it is still standing. */
	private static Object substitute;

	/**
	 * Optional post-pass proxies for {@code LodRenderer.metaRenderer} and (when present on DH 3.3+)
	 * {@code LodRenderer.farFadeRenderer}, kept coupled by {@link #postGate} so {@code farFade} is
	 * never skipped on a frame where {@code copyToMcTexture} still runs.
	 */
	private static boolean postProxiesUsable = true;
	private static boolean postProxiesReported;
	private static Field metaRendererField;
	private static Object originalMeta;
	private static Object metaSubstitute;
	private static Field farFadeRendererField;
	private static Object originalFarFade;
	private static Object farFadeSubstitute;
	private static final PostGate postGate = new PostGate();
	private static PostCheck postCheck = PostCheck.CONSERVATIVE;

	private static Object lodRenderer;
	private static Field rendererField;

	// DH 3.2/3.3 container fields and DhBlockPos getters.
	private static Field opaqueBuffersField;
	private static Field translucentBuffersField;
	private static Field cornerField;
	private static Method cornerXMethod;
	private static Method cornerYMethod;
	private static Method cornerZMethod;

	// DH 3.4+ container getters and DhApiVec3i public fields.
	private static Method opaqueBuffersMethod;
	private static Method withoutSsaoBuffersMethod;
	private static Method translucentBuffersMethod;
	private static Method cornerMethod;
	private static Field cornerXField;
	private static Field cornerYField;
	private static Field cornerZField;

	private static Field vertexBufferField;
	private static Method indexBufferMethod;
	private static Field indexCountField;
	private static Field vertexCountField;
	private static Field uploadedField;

	/** DH's own set is not a collection of the platform's, so it is walked by name. */
	private static Method setSize;

	/**
	 * The one member of that road asked for a section at a time, and a handle rather than a
	 * {@link Method} for it alone.
	 * <p>
	 * {@code Method.invoke} pays for the ask twice over every time it is made: an {@code Object[]}
	 * for its variable arity and an {@code Integer} for an index it has no way to pass as an
	 * {@code int}. {@code invokeExact} against a handle of DH's own signature passes the bare int
	 * and builds neither. What it does NOT buy is the call: a handle the compiler can fold is a
	 * {@code static final} one, this is settled into a field on the first pass because the class
	 * behind it need not exist at all, and DH's method is therefore reached through the handle
	 * rather than inlined into the walk. That is where {@code invoke} left it too, so this is two
	 * objects a section a half removed and nothing else moved.
	 */
	private static MethodHandle setGet;

	/** Said once a session, of the first pass that came through here carrying anything. */
	private static boolean reported;

	/** Whether DH's own stride has been measured against the format declared over it. */
	private static boolean strideChecked;

	/**
	 * DH's containers as its last listing held them, and the two halves read out of that listing.
	 * <p>
	 * <strong>The listing is what moves, and a container in it does not.</strong> DH clears and
	 * refills ONE set out of the sections its quad tree says are enabled and its frustum did not
	 * cull ({@code core/render/RenderBufferHandler} in {@code buildRenderList}, reached from
	 * {@code core/render/renderer/LodRenderer.renderTerrain} under its {@code firstPass} alone and
	 * never from the deferred half), so the set is the same object every frame and only what is in
	 * it says whether anything changed. What it is filled with is
	 * {@code LodRenderSection.renderBufferContainer}, and a section only ever holds a container
	 * whose buffers are already uploaded whole: the assignment takes the container or null on its
	 * {@code buffersUploaded}, which is set once the futures of all of its wrappers have completed,
	 * and a section whose data changed gets a NEW container while the old one is closed. So a
	 * container that is in the listing carries the same buffers, the same counts and the same corner
	 * for as long as it is in it, and the containers alone answer whether the reading below is still
	 * the right one.
	 * <p>
	 * <strong>What that refill is not is once every frame DH draws, and the one frame it misses is
	 * where a kept answer can carry a closed buffer.</strong>
	 * {@code core/api/internal/ClientApi.renderLodLayer} is entered twice a frame and can return
	 * from the first entry while the second still draws: the recovery from a renderer disabled by an
	 * exception clears its own flag and returns before {@code LodRenderer.render}, and a
	 * {@code DhApiBeforeRenderEvent} that cancels returns there too while the deferred half answers
	 * to an event of its own. On such a frame the set is the one the last drawing frame left, and
	 * {@code runRenderThreadTasks} has already run at the head of it, that being where a container
	 * replaced since really frees its buffers ({@code LodBufferContainer.close} queueing the work
	 * rather than doing it). Nothing moved, so the answer kept for that half is handed back with
	 * buffers closed under it. What makes that safe is not this class: {@code render/DistantDraw}
	 * asks {@code isClosed} of both buffers of every piece on both halves
	 * ({@code render/DistantDraw.java:712} and {@code :875}) and drops the piece, so the memo rests
	 * on that guard and is not to be read as a promise the buffers are live.
	 * <p>
	 * Compared rather than hashed: a hash of a listing this wide would trade a stale far terrain for
	 * a handful of instructions, and the walk that compares is the walk that would hash.
	 * <p>
	 * Worked out here rather than asked of DH because there is nothing to ask: 3.2.1 puts no
	 * generation on the set, on the handler that fills it or on the frame's own parameters.
	 */
	private static Object[] listed = NOTHING;

	private static int listedCount;

	private static List<Section> opaqueSections;
	private static List<Section> translucentSections;

	/**
	 * How many times {@link #forget} has let go of all three, which is read across a
	 * {@link #build} and nowhere else.
	 * <p>
	 * The walk that builds an answer can drop the very thing the answer would be kept beside:
	 * {@link #checkStride} closes the road from inside it and {@link #restore} forgets on its way
	 * out. An answer written after that would put a far view of containers, and the buffers under
	 * them, straight back into a class nothing will call again, and hold them for the session.
	 */
	private static int drops;

	/**
	 * Whether DH handed a pass over since the last {@link #install}, which is once a frame.
	 * <p>
	 * DH's renderer is a setting of its own and can be turned off mid-session, and it is turned off
	 * where nothing here can see it: {@code core/api/internal/ClientApi.renderLodLayer} returns on a
	 * {@code rendererMode} that is not DEFAULT, DISABLED first of all, before either half reaches
	 * {@code core/render/renderer/LodRenderer}, so this class is not called at all rather than
	 * called with an empty listing. What is kept would then be the containers of the last frame DH
	 * drew, and the buffers under them, held for as long as the pack is.
	 */
	private static boolean drawn;

	private DhLods() {
	}

	/**
	 * Puts this engine in DH's place for the far terrain, and keeps it there.
	 * <p>
	 * Called every frame rather than once, and the reason is DH's own lifecycle rather than caution:
	 * it reads the interface out of its injector on the first frame it renders and keeps what it
	 * read in a field of its own, so a substitution made before that frame would be read over
	 * without a word. What this costs once it has taken is one reflective read of a field.
	 */
	public static void install() {
		if (!resolved) {
			resolve();
		}

		if (!usable) {
			return;
		}

		// Nothing of DH's held across a frame DH did not draw, for the reason the drawn field
		// gives. Called at the head of the level frame, so a DH that goes quiet is let go of on
		// the next frame rather than held for the session.
		if (!drawn) {
			forget();
		}
		drawn = false;
		postGate.onClear();

		try {
			// Thrown BEFORE the substitution and required rather than best effort: without it DH
			// draws its water half inside its FIRST pass, at the head of the game's opaque chunk
			// group (core/render/renderer/LodRenderer.java:258-263 under a false
			// getDeferTransparentRendering), so the half this engine records for the far side of
			// the deferred stage would be recorded before that stage has run, and the depth taken
			// as dhDepthTex1 would already carry the water. Iris throws the same switch for the
			// same reason (compat/dh/LodRendererEvents.java:92). Null while DH is still starting,
			// and then nothing is substituted this frame either: the two go together or not at all.
			if (!deferred && !defer()) {
				return;
			}

			if (v34) {
				// DH 3.4 asks BlazeDhRenderApiDefinition for its terrain, meta, and far-fade
				// singletons on every pass, and DhTerrainRendererMixin returns our substitutes
				// while this flag is set.
				taken = true;
			} else {
				Object standing = rendererField.get(lodRenderer);
				if (standing != substitute) {
					// Null while DH has not bound its renderers yet, which is every frame before
					// the first one it draws. Keeping null would lose DH's own renderer for good,
					// so the substitution waits for something to fall back on.
					if (standing == null) {
						return;
					}

					original = standing;
					rendererField.set(lodRenderer, substitute);
				}

				// Optional post-pass proxies and config holds run after the terrain substitution
				// and never instead of it: what they hold off is a cost, so a road that cannot be
				// walked leaves the far terrain served all the same.
				installPostProxies();
			}

			mute();
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			usable = false;
			Leadlight.logger().warn("Distant Horizons' far terrain cannot be taken over, so that mod "
					+ "keeps drawing it with its own shader for the rest of this session", e);
		}
	}

	/**
	 * Installs the optional proxies on {@code LodRenderer.metaRenderer} and (on DH 3.3+)
	 * {@code LodRenderer.farFadeRenderer} so empty DH post passes are skipped while this engine
	 * draws the far terrain.
	 * <p>
	 * {@code farFadeRenderer} is only proxied while {@code metaRenderer} is also proxied, because
	 * DH 3.3's {@code copyToMcTexture} copies {@code dhColorTexture} over Minecraft's main target
	 * unconditionally and relies on {@code farFadeRenderer} having blended Minecraft's sky into it
	 * first: skipping one without the other would overwrite the sky.
	 */
	private static void installPostProxies() {
		if (!postProxiesUsable || metaRendererField == null) {
			return;
		}

		try {
			Object standingMeta = metaRendererField.get(lodRenderer);
			if (standingMeta == null) {
				return;
			}

			if (standingMeta != metaSubstitute) {
				originalMeta = standingMeta;
				metaRendererField.set(lodRenderer, metaSubstitute);
			}

			if (farFadeRendererField != null && originalMeta != null
					&& metaRendererField.get(lodRenderer) == metaSubstitute) {
				Object standingFarFade = farFadeRendererField.get(lodRenderer);
				if (standingFarFade != null && standingFarFade != farFadeSubstitute) {
					originalFarFade = standingFarFade;
					farFadeRendererField.set(lodRenderer, farFadeSubstitute);
				}
			}

			if (!postProxiesReported && originalMeta != null) {
				postProxiesReported = true;
				Leadlight.logger().info(originalFarFade != null
						? "Distant Horizons' far-fade and apply passes are gated while this engine "
								+ "draws the far terrain"
						: "Distant Horizons' apply pass is gated while this engine draws the far "
								+ "terrain");
			}
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			restorePostProxies();
			postProxiesUsable = false;
			Leadlight.logger().info("Distant Horizons' post-pass renderers could not be gated, so "
					+ "they keep running normally: {}", e.toString());
		}
	}

	/**
	 * Throws DH's own switch that moves its water half behind the deferred stage, where this
	 * engine's model of the frame expects it.
	 * <p>
	 * Called from {@link #install} at the head of the level frame ({@code EngineStages.frameGraphSetup}),
	 * ahead of DH's opaque pass, so both halves land in the right order from the first frame of a
	 * load without double-blending water.
	 *
	 * @return whether the switch is thrown, false while DH has not published its proxy yet
	 */
	private static boolean defer() throws ReflectiveOperationException {
		Object proxy = renderProxyField.get(null);
		if (proxy == null) {
			return false;
		}

		deferTransparentMethod.invoke(proxy, true);
		deferred = true;
		Leadlight.logger().info("Distant Horizons defers its water half behind the deferred stage, "
				+ "which is where the pack's own dh_water pass stands");

		return true;
	}

	/**
	 * Holds off the post passes DH draws over its own image once the terrain is down, none of which
	 * anything downstream of here reads while this engine draws the far terrain.
	 * <p>
	 * Through DH's published API config, this holds off ambient occlusion ({@code SsaoRenderer} +
	 * {@code ssao_apply_to_dh}) and DH fog ({@code FogRenderer}), matching Iris
	 * ({@code compat/dh/LodRendererEvents.java:274-275} and {@code :281-282}). On DH 3.3+,
	 * {@link #muteExtra} additionally holds off anti-aliasing ({@code TaaRenderer} +
	 * {@code SharpenRenderer}) and vanilla fade ({@code VanillaFadeRenderer} + copy) through DH's
	 * own non-destructive {@code ConfigEntry.setApiValue} slot, while {@link #installPostProxies}
	 * gates {@code farFadeRenderer} and {@code metaRenderer.copyToMcTexture} per frame whenever DH
	 * drew nothing into its own colour texture.
	 * <p>
	 * Set rather than written: DH's API override slot keeps its own value beside the player's, and
	 * {@link #restore} hands every switch back, so a session that stops drawing a pack (or switches
	 * to one without DH terrain programs) finds its DH menu and rendering as it left them.
	 */
	private static void mute() {
		if (!muted && mutable) {
			try {
				int held = hold(Boolean.FALSE);
				if (held == UNREACHED) {
					return;
				}

				// Latched on having reached them rather than on their having taken, so that whichever
				// DID take is handed back later. A switch forced and then forgotten would leave a
				// player's own menu answering for this engine long after it stopped drawing.
				muted = true;
				if (held == SWITCHES) {
					Leadlight.logger().info("Distant Horizons holds off its own ambient occlusion and "
							+ "fog, both of which draw over an image this engine never reads");
				} else {
					Leadlight.logger().info("Distant Horizons lets {} of its {} post passes be held off "
							+ "through its API, so it keeps drawing the rest over an image this engine "
							+ "never reads", held, SWITCHES);
				}
			} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
				// hold sets the two switches one after the other, so a throw between them has already
				// forced the first with muted still false, and nothing later would ever hand it back.
				// Clearing returns whatever DID take, and a second throw changes nothing.
				try {
					hold(null);
				} catch (ReflectiveOperationException | RuntimeException | LinkageError swallowed) {
					e.addSuppressed(swallowed);
				}

				mutable = false;
				Leadlight.logger().info("Distant Horizons keeps drawing its own ambient occlusion and fog "
						+ "over an image this engine never reads, which costs a frame and shows "
						+ "nothing: {}", e.toString());
			}
		}

		muteExtra();
	}

	/**
	 * Holds off DH 3.3+'s anti-aliasing (TAA + sharpen) and vanilla-fade passes through DH's own
	 * non-destructive {@code ConfigEntry.setApiValue} slot, leaving the player's saved config
	 * untouched and handing both back in {@link #restoreExtra}. Silently skipped on DH 3.2 builds
	 * where neither config entry exists.
	 */
	private static void muteExtra() {
		if (extraMuted || !extraMutable) {
			return;
		}

		try {
			if (!configsPublished()) {
				return;
			}

			if (!extraResolved) {
				resolveExtra();
			}

			if (aaConfigEntry == null && vanillaFadeConfigEntry == null) {
				extraMutable = false;
				return;
			}

			if (aaConfigEntry != null && setConfigEntryApiValue(aaConfigEntry, Boolean.FALSE,
					Leadlight.MOD_NAME)) {
				aaMuted = true;
			}

			if (vanillaFadeConfigEntry != null && vanillaFadeNone != null
					&& setConfigEntryApiValue(vanillaFadeConfigEntry, vanillaFadeNone,
							Leadlight.MOD_NAME)) {
				vanillaFadeMuted = true;
			}

			extraMuted = true;
			if (aaMuted && vanillaFadeMuted) {
				Leadlight.logger().info("Distant Horizons holds off its own anti-aliasing and "
						+ "vanilla fade passes while this engine draws the far terrain");
			} else if (aaMuted) {
				Leadlight.logger().info("Distant Horizons holds off its own anti-aliasing passes "
						+ "while this engine draws the far terrain");
			} else if (vanillaFadeMuted) {
				Leadlight.logger().info("Distant Horizons holds off its own vanilla fade pass "
						+ "while this engine draws the far terrain");
			}
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			// Roll back whichever of the two took before the throw so no player setting stays
			// locked for the rest of the session.
			restoreExtra();
			extraMutable = false;
			Leadlight.logger().info("Distant Horizons keeps drawing its own anti-aliasing and "
					+ "vanilla fade passes while this engine draws the far terrain: {}",
					e.toString());
		}
	}

	private static boolean configsPublished() throws ReflectiveOperationException {
		return Class.forName(DELAYED).getField("configs").get(null) != null;
	}

	private static void resolveExtra() {
		extraResolved = true;
		aaConfigEntry = optionalStaticField(CONFIG_GRAPHICS, "enableAntiAliasing");

		Object fadeEntry = optionalStaticField(CONFIG_QUALITY, "vanillaFadeMode");
		Object fadeNone = optionalStaticField(FADE_MODE, "NONE");
		if (fadeEntry != null && fadeNone != null) {
			vanillaFadeConfigEntry = fadeEntry;
			vanillaFadeNone = fadeNone;
		}
	}

	private static Object optionalStaticField(String className, String fieldName) {
		try {
			return Class.forName(className).getField(fieldName).get(null);
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			return null;
		}
	}

	/**
	 * Applies or clears one DH {@code ConfigEntry} API override slot ({@code setApiValue}) without
	 * writing the player's saved config value, matching {@code DhApiConfigValue.setValue} and
	 * {@code clearValue}.
	 *
	 * @return whether the entry permits API overrides and was updated
	 */
	static boolean setConfigEntryApiValue(Object entry, Object value, String caller)
			throws ReflectiveOperationException {
		if (entry == null) {
			return false;
		}

		Class<?> type = entry.getClass();
		Method allow = type.getMethod("getAllowApiOverride");
		if (!Boolean.TRUE.equals(allow.invoke(entry))) {
			return false;
		}

		Method setApi = type.getMethod("setApiValue", Object.class, String.class);
		if (value == null) {
			setApi.invoke(entry, null, null);
		} else {
			setApi.invoke(entry, value, caller);
		}

		return true;
	}

	/**
	 * Sets both switches to one value, or hands both back to the player when it is null.
	 * <p>
	 * The road is resolved on the spot rather than kept in fields: it is walked twice for a pack
	 * rather than once a frame, and one method that both callers share is worth more here than the
	 * eight fields holding it would save.
	 * <p>
	 * A switch answers whether it took: DH refuses through this road any config its own menu keeps
	 * to itself, and it says so rather than throwing. Counted rather than assumed, so that the line
	 * this engine writes about the two says what really happened to them.
	 *
	 * @return how many of the two took, or {@link #UNREACHED} while DH has published no config yet
	 */
	private static int hold(Boolean value) throws ReflectiveOperationException {
		Field field = Class.forName(DELAYED).getField("configs");
		Object configs = field.get(null);
		if (configs == null) {
			return UNREACHED;
		}

		// Every step is asked of the type DECLARED at the step above it, which is an interface of
		// DH's published API, rather than of the object in hand: the classes behind them are its
		// own and need not be public for this to reach them.
		Method graphics = field.getType().getMethod("graphics");
		Object graphicsConfig = graphics.invoke(configs);

		Method ambientOcclusion = graphics.getReturnType().getMethod("ambientOcclusion");
		Method fog = graphics.getReturnType().getMethod("fog");

		// The fog switch is the one DH points at rather than the one Iris still uses: its drawMode
		// is deprecated in favour of this since API 4.0.0 and reaches the same config entry through
		// a converter (core/api/external/methods/config/client/DhApiFogConfig.java:58-62), which is
		// the entry LodRenderer reads the API's answer out of (render/renderer/LodRenderer.java:189).
		Method enabled = ambientOcclusion.getReturnType().getMethod("enabled");
		Method dhFog = fog.getReturnType().getMethod("enableDhFog");

		// Both are declared on the one config value interface, which is the type the setters are
		// asked of.
		Class<?> configValue = enabled.getReturnType();

		int held = 0;
		for (Object one : List.of(enabled.invoke(ambientOcclusion.invoke(graphicsConfig)),
				dhFog.invoke(fog.invoke(graphicsConfig)))) {
			if (set(configValue, one, value)) {
				held++;
			}
		}

		return held;
	}

	/**
	 * Sets one of DH's config values through its API, or hands it back to the player when the value
	 * is null, and answers whether it took.
	 * <p>
	 * <strong>Under this mod's name where DH takes one.</strong> Its config value has two setters:
	 * {@code setValue(value, caller)}, whose second word is what its menu shows beside a value it
	 * will not let the player move ("Currently controlled by"), and the older {@code setValue(value)},
	 * which DH marks deprecated, answers that same line with UNKNOWN and logs a warning addressed to
	 * the mod's author, once for each setting. A DH that only has the older one is still served
	 * through it.
	 */
	private static boolean set(Class<?> configValue, Object one, Boolean value)
			throws ReflectiveOperationException {
		if (value == null) {
			return Boolean.TRUE.equals(configValue.getMethod("clearValue").invoke(one));
		}

		Method named;
		try {
			named = configValue.getMethod("setValue", Object.class, String.class);
		} catch (NoSuchMethodException e) {
			return Boolean.TRUE.equals(
					configValue.getMethod("setValue", Object.class).invoke(one, value));
		}

		return Boolean.TRUE.equals(named.invoke(one, value, Leadlight.MOD_NAME));
	}

	/**
	 * Holds DH's own clouds off while the pack being drawn asks for that, and hands them back to the
	 * player once it does not. Called every frame a pack is drawn, with its answer, and with no once
	 * nothing is, which costs nothing while the answer stands.
	 * <p>
	 * <strong>Iris answers the same question and walks another road to it.</strong> It cancels the
	 * one generic object DH names {@code Clouds} in a {@code DhApiBeforeGenericObjectRenderEvent}
	 * handler ({@code compat/dh/LodRendererEvents.java:124-132}), on the answer
	 * {@code compat/dh/DHCompatInternal.java:290} gives. That handler is a subclass of an abstract
	 * class of DH's, which this engine cannot write while DH is reached by name alone, so the same
	 * object is held off through DH's published switch for it instead,
	 * {@code genericRendering().cloudRenderingEnabled()}, which is what that renderer reads. Set
	 * rather than written, as {@link #mute} sets its two, so the player's own menu is left as it was
	 * and is answered again the moment no pack asks.
	 * <p>
	 * What it costs where it does not take is DH's clouds drawn by DH over the pack's sky, with
	 * nothing of the pack's lighting or fog on them; under blindness, where the pack's own clouds go
	 * black, they were the one bright thing left in the sky.
	 *
	 * @param avoid whether the pack being drawn keeps DH's clouds out, {@code PackValues.avoidsDhClouds}
	 */
	public static void clouds(boolean avoid) {
		if (avoid == cloudsHeld || !cloudsHoldable) {
			return;
		}

		try {
			Boolean took = holdClouds(avoid ? Boolean.FALSE : null);
			if (took == null) {
				// DH has not published its config yet; asked again on the next frame.
				return;
			}

			cloudsHeld = avoid;
			if (avoid) {
				Leadlight.logger().info(took
						? "Distant Horizons holds off its own clouds, which the pack asks to keep out "
								+ "of its sky"
						: "Distant Horizons does not let its own clouds be held off through its API, so "
								+ "it keeps drawing them over a sky whose pack asked to keep them out");
			}
		} catch (ClassNotFoundException e) {
			// The ordinary case: DH is simply not installed.
			cloudsHoldable = false;
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			// The road is closed below and every later call returns at once, the hand-back at
			// release among them, so a switch still held would stay held for the session with the
			// player's own menu locked on it. It is handed back first, as mute hands its two back,
			// and a second throw changes nothing.
			try {
				holdClouds(null);
			} catch (ReflectiveOperationException | RuntimeException | LinkageError swallowed) {
				e.addSuppressed(swallowed);
			}

			cloudsHeld = false;
			cloudsHoldable = false;
			Leadlight.logger().info("Distant Horizons keeps drawing its own clouds whatever the pack asks, "
					+ "its cloud switch not being one this engine can reach: {}", e.toString());
		}
	}

	/**
	 * Sets DH's cloud switch to one value, or hands it back to the player when it is null, on the
	 * road {@link #hold} walks for its two.
	 *
	 * @return whether it took, or null while DH has published no config yet
	 */
	private static Boolean holdClouds(Boolean value) throws ReflectiveOperationException {
		Field field = Class.forName(DELAYED).getField("configs");
		Object configs = field.get(null);
		if (configs == null) {
			return null;
		}

		Method graphics = field.getType().getMethod("graphics");
		Method genericRendering = graphics.getReturnType().getMethod("genericRendering");
		Method cloudRendering = genericRendering.getReturnType().getMethod("cloudRenderingEnabled");
		Object one = cloudRendering.invoke(genericRendering.invoke(graphics.invoke(configs)));

		return set(cloudRendering.getReturnType(), one, value);
	}

	/**
	 * One section of the far terrain: the corner it stands at, in blocks of the world, and the
	 * buffers it is drawn from.
	 * <p>
	 * The corner is the whole reason a section is a thing out here rather than a detail of DH's: the
	 * vertices under it hold block coordinates INSIDE it, three unsigned shorts wide, so what places
	 * them is this and it changes between draws of one pass.
	 */
	public record Section(int x, int y, int z, List<Piece> pieces) {

		public Section {
			pieces = List.copyOf(pieces);
		}
	}

	/**
	 * One draw of one section, in blaze3d's own objects and nothing of DH's. What crosses out of this
	 * package is this record and not a wrapper of DH's, so that nothing downstream of it is
	 * reflective.
	 */
	public record Piece(GpuBuffer vertices, GpuBuffer indices, int indexCount) {
	}

	private static void resolve() {
		resolved = true;

		try {
			Class<?> rendererType = resolveRendererType();
			if (rendererType == null) {
				// The ordinary case: DH is simply not installed. Not worth a line above debug.
				usable = false;
				return;
			}

			// The switch is published API, so the road to it is short: the delayed holder and the
			// one setter on the proxy's interface.
			renderProxyField = Class.forName(DELAYED).getField("renderProxy");
			deferTransparentMethod = renderProxyField.getType()
					.getMethod("setDeferTransparentRendering", boolean.class);

			if (v34) {
				resolveGeometryV34(Class.forName(BUFFER_CONTAINER), Class.forName(READ_ONLY_LIST),
						Class.forName(BUFFER_WRAPPER));
				resolvePostPassesV34();
			} else {
				resolveGeometryV33(Class.forName(BUFFER_CONTAINER), Class.forName(SORTED_SET),
						Class.forName(BUFFER_WRAPPER));
				resolvePostPassesV33(lodRenderer.getClass());
			}

			substitute = Proxy.newProxyInstance(DhLods.class.getClassLoader(),
					new Class<?>[] { rendererType }, new Handler());

			usable = true;
			Leadlight.logger().info("Distant Horizons ({}) found, its far terrain will be read "
					+ "where that mod hands it to its own renderer; that mod's own per buffer "
					+ "render event stays quiet for a half a pack draws, and still fires for one "
					+ "handed back", v34 ? "3.4+" : "3.2/3.3");
		} catch (ClassNotFoundException e) {
			// The ordinary case: DH is simply not installed. Not worth a line above debug.
			usable = false;
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			usable = false;
			Leadlight.logger().info("Distant Horizons is installed but not in a shape its far terrain "
					+ "can be taken out of, so that mod keeps drawing it: {}", e.toString());
		}
	}

	/**
	 * Resolves DH's terrain renderer interface, preferring DH 3.4+'s public
	 * {@code IDhApiTerrainRenderer} and falling back to DH 3.2/3.3's {@code IDhTerrainRenderer}
	 * field on {@code LodRenderer}. Returns null when neither interface is on the classpath.
	 */
	private static Class<?> resolveRendererType() throws ReflectiveOperationException {
		try {
			Class<?> apiRenderer = Class.forName(TERRAIN_RENDERER_V34);
			v34 = true;
			v34Detected = true;
			return apiRenderer;
		} catch (ClassNotFoundException ignored) {
			// Fall through to DH 3.2/3.3.
		}

		try {
			Class<?> coreRenderer = Class.forName(TERRAIN_RENDERER_V33);
			Class<?> lodRendererType = Class.forName(LOD_RENDERER);
			lodRenderer = lodRendererType.getField("INSTANCE").get(null);
			rendererField = lodRendererType.getDeclaredField("terrainRenderer");
			rendererField.setAccessible(true);
			v34 = false;
			v34Detected = false;
			return coreRenderer;
		} catch (ClassNotFoundException ignored) {
			return null;
		}
	}

	/**
	 * Opens the DH 3.4+ geometry road: public container getters (including {@code withoutSsao}),
	 * {@code DhApiVec3i} public coordinates, {@code IDhApiReadOnlyList}, and Blaze buffer wrapper.
	 */
	static void resolveGeometryV34(Class<?> container, Class<?> listType, Class<?> wrapper)
			throws ReflectiveOperationException {
		opaqueBuffersMethod = container.getMethod("getVboOpaqueWrappers");
		withoutSsaoBuffersMethod = container.getMethod("getVboWithoutSsaoWrappers");
		translucentBuffersMethod = container.getMethod("getVboTransparentWrappers");
		cornerMethod = container.getMethod("getMinCornerBlockPos");

		Class<?> cornerType = cornerMethod.getReturnType();
		cornerXField = cornerType.getField("x");
		cornerYField = cornerType.getField("y");
		cornerZField = cornerType.getField("z");

		resolveSharedGeometry(listType, wrapper);
	}

	/**
	 * Opens the DH 3.2/3.3 geometry road: public container fields, {@code DhBlockPos} getters,
	 * {@code SortedArraySet}, and Blaze buffer wrapper.
	 */
	static void resolveGeometryV33(Class<?> container, Class<?> setType, Class<?> wrapper)
			throws ReflectiveOperationException {
		opaqueBuffersField = container.getField("vboOpaqueWrappers");
		translucentBuffersField = container.getField("vboTransparentWrappers");
		cornerField = container.getField("minCornerBlockPos");

		Class<?> cornerType = cornerField.getType();
		cornerXMethod = cornerType.getMethod("getX");
		cornerYMethod = cornerType.getMethod("getY");
		cornerZMethod = cornerType.getMethod("getZ");

		resolveSharedGeometry(setType, wrapper);
	}

	private static void resolveSharedGeometry(Class<?> setType, Class<?> wrapper)
			throws ReflectiveOperationException {
		setSize = setType.getMethod("size");
		// Widened to the types the walk really holds, an Object and an int, so that invokeExact
		// there matches without a cast either side of it.
		setGet = MethodHandles.publicLookup().unreflect(setType.getMethod("get", int.class))
				.asType(MethodType.methodType(Object.class, Object.class, int.class));

		vertexBufferField = wrapper.getField("vertexGpuBuffer");
		indexBufferMethod = wrapper.getMethod("getIndexGpuBuffer");
		indexCountField = wrapper.getField("indexCount");
		vertexCountField = wrapper.getField("vertexCount");
		uploadedField = wrapper.getField("uploaded");
	}

	/**
	 * Optionally resolves DH 3.4+'s {@code IDhApiMetaRenderer} and {@code IDhApiFarFadeRenderer}
	 * proxies served through {@code DhTerrainRendererMixin} on {@code BlazeDhRenderApiDefinition}.
	 */
	private static void resolvePostPassesV34() {
		try {
			Class<?> metaType = Class.forName(META_RENDERER_V34);
			if (!metaType.isInterface()) {
				return;
			}

			postCheck = PostCheck.resolveV34();
			metaSubstitute = createMetaProxy(metaType, () -> originalMeta, () -> usable && taken,
					postGate, postCheck);

			try {
				Class<?> farFadeType = Class.forName(FAR_FADE_RENDERER_V34);
				if (farFadeType.isInterface()) {
					farFadeSubstitute = createFarFadeProxy(farFadeType, () -> originalFarFade,
							() -> usable && taken, postGate, postCheck);
				}
			} catch (ClassNotFoundException ignored) {
				// Optional far-fade pass.
			}
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			metaSubstitute = null;
			farFadeSubstitute = null;
			postProxiesUsable = false;
			Leadlight.logger().debug("Distant Horizons 3.4 post-pass renderers are not in a shape "
					+ "that can be gated", e);
		}
	}

	/**
	 * Optionally resolves {@code LodRenderer.metaRenderer}, {@code LodRenderer.farFadeRenderer}
	 * (DH 3.3), and the generic-object/debug-wireframe handles needed to know whether DH drew
	 * anything into its own colour texture on a given frame. Any missing symbol leaves post-pass
	 * gating cleanly degraded without disturbing terrain takeover.
	 */
	private static void resolvePostPassesV33(Class<?> lodRendererType) {
		try {
			Class<?> metaType = Class.forName(META_RENDERER);
			if (!metaType.isInterface()) {
				return;
			}

			Field metaField = lodRendererType.getDeclaredField("metaRenderer");
			metaField.setAccessible(true);
			metaRendererField = metaField;

			postCheck = PostCheck.resolve();
			metaSubstitute = createMetaProxy(metaType, () -> originalMeta, () -> usable, postGate,
					postCheck);

			// Optional DH 3.3+ far-fade pass. Only resolved while metaRenderer is also resolved so
			// farFade can never skip without copyToMcTexture skipping on the same frame.
			try {
				Class<?> farFadeType = Class.forName(FAR_FADE_RENDERER);
				if (farFadeType.isInterface()) {
					Field fadeField = lodRendererType.getDeclaredField("farFadeRenderer");
					fadeField.setAccessible(true);
					farFadeRendererField = fadeField;
					farFadeSubstitute = createFarFadeProxy(farFadeType, () -> originalFarFade,
							() -> usable, postGate, postCheck);
				}
			} catch (ClassNotFoundException | NoSuchFieldException ignored) {
				// DH 3.2 does not carry a separate Blaze far-fade pass.
			}
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			metaRendererField = null;
			metaSubstitute = null;
			farFadeRendererField = null;
			farFadeSubstitute = null;
			postProxiesUsable = false;
			Leadlight.logger().debug("Distant Horizons' post-pass renderers are not in a shape that "
					+ "can be gated", e);
		}
	}

	/** Creates the {@code IDhMetaRenderer} proxy; package-private for unit tests. */
	static Object createMetaProxy(Class<?> metaType, Supplier<Object> target,
			BooleanSupplier enabled, PostGate gate, PostCheck check) {
		return Proxy.newProxyInstance(metaType.getClassLoader(), new Class<?>[] { metaType },
				new MetaHandler(target, enabled, gate, check));
	}

	/** Creates the {@code IDhFarFadeRenderer} proxy; package-private for unit tests. */
	static Object createFarFadeProxy(Class<?> farFadeType, Supplier<Object> target,
			BooleanSupplier enabled, PostGate gate, PostCheck check) {
		return Proxy.newProxyInstance(farFadeType.getClassLoader(), new Class<?>[] { farFadeType },
				new FarFadeHandler(target, enabled, gate, check));
	}

	/** Stands in DH's place, reads what the pass was handed, and hands the pass back to DH. */
	private static final class Handler implements InvocationHandler {

		@Override
		public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
			Object target = original;
			if (usable && "render".equals(method.getName()) && args != null) {
				if (v34 && args.length == 3 && args[1] instanceof Enum<?> passEnum) {
					String pass = passEnum.name();
					if ("OPAQUE_WITHOUT_SSAO".equals(pass)) {
						// DH 3.4 splits opaque terrain into OPAQUE and OPAQUE_WITHOUT_SSAO; both
						// wrapper lists were drawn together in OPAQUE when opaqueTaken is true.
						if (opaqueTaken) {
							return null;
						}
						// OPAQUE was handed back to DH, so mark fallback terrain drawn and hand
						// OPAQUE_WITHOUT_SSAO straight back too.
						postGate.onTerrainFallback();
					} else {
						boolean opaque = !"TRANSPARENT".equals(pass);
						if (opaque) {
							postGate.onClear();
							opaqueTaken = false;
						}

						try {
							List<Section> sections = sections(args[2], opaque);
							report(sections, opaque);
							boolean drew = drawSink.draw(opaque, sections);
							if (opaque) {
								opaqueTaken = drew;
							}
							if (drew) {
								return null;
							}

							if (opaque && !sections.isEmpty()) {
								postGate.onTerrainFallback();
							}
						} catch (GpuDeviceLossException e) {
							throw e;
						} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
							usable = false;
							if (opaque) {
								postGate.onTerrainFallback();
							}
							restore();
							Leadlight.logger().warn("Distant Horizons' far terrain cannot be read "
									+ "out of the pass it is drawn in, so that mod keeps drawing "
									+ "it with its own shader for the rest of this session", e);
						}
					}
				} else if (!v34 && args.length == 4 && args[1] instanceof Boolean opaqueValue) {
					boolean opaque = opaqueValue;
					if (opaque) {
						postGate.onClear();
					}

					try {
						List<Section> sections = sections(args[2], opaque);
						report(sections, opaque);
						// Drawn by the pack, or handed straight back to DH below. There is no third
						// answer and no half of one: a pass this engine records and then lets DH
						// record again would draw the far terrain twice, once lit by each engine.
						if (drawSink.draw(opaque, sections)) {
							return null;
						}

						if (opaque && !sections.isEmpty()) {
							postGate.onTerrainFallback();
						}
					} catch (GpuDeviceLossException e) {
						throw e;
					} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
						usable = false;
						if (opaque) {
							postGate.onTerrainFallback();
						}
						// Handed back for good and not merely stopped: this proxy stands in front
						// of DH's own renderer, so a failure that left it standing would go on
						// paying for a reflective hop on every buffer of every frame for nothing.
						restore();
						Leadlight.logger().warn("Distant Horizons' far terrain cannot be read out "
								+ "of the pass it is drawn in, so that mod keeps drawing it with "
								+ "its own shader for the rest of this session", e);
					}
				}
			}

			if (target == null) {
				return fallbackObjectMethod(proxy, method, args);
			}

			try {
				return method.invoke(target, args);
			} catch (InvocationTargetException e) {
				// Unwrapped, or the proxy hands DH's own failure back to DH wrapped in one of ours.
				throw e.getCause();
			}
		}
	}

	/**
	 * Stands in front of {@code IDhMetaRenderer}: resets per-frame buffer state on clear and skips
	 * {@code copyToMcTexture} on frames where DH drew nothing into its own colour texture.
	 */
	private static final class MetaHandler implements InvocationHandler {

		private final Supplier<Object> target;
		private final BooleanSupplier enabled;
		private final PostGate gate;
		private final PostCheck check;

		MetaHandler(Supplier<Object> target, BooleanSupplier enabled, PostGate gate,
				PostCheck check) {
			this.target = target;
			this.enabled = enabled;
			this.gate = gate;
			this.check = check;
		}

		@Override
		public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
			Object delegate = this.target.get();
			String name = method.getName();
			if ("clearDhDepthAndColorTextures".equals(name)) {
				this.gate.onClear();
			} else if (this.enabled.getAsBoolean() && "copyToMcTexture".equals(name)
					&& args != null && args.length == 1) {
				if (this.gate.shouldSkipCopyToMc(() -> this.check.hasActiveGenericObjects(args[0]),
						this.check::debugWireframesEnabled)) {
					return null;
				}
			}

			if (delegate == null) {
				return fallbackObjectMethod(proxy, method, args);
			}

			try {
				return method.invoke(delegate, args);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		}
	}

	/**
	 * Stands in front of {@code IDhFarFadeRenderer} (DH 3.3+): skips the far-fade and its copy
	 * back into {@code dhColorTexture} on frames where DH drew nothing into its own buffers,
	 * latching the same skip decision for {@link MetaHandler}'s {@code copyToMcTexture}.
	 */
	private static final class FarFadeHandler implements InvocationHandler {

		private final Supplier<Object> target;
		private final BooleanSupplier enabled;
		private final PostGate gate;
		private final PostCheck check;

		FarFadeHandler(Supplier<Object> target, BooleanSupplier enabled, PostGate gate,
				PostCheck check) {
			this.target = target;
			this.enabled = enabled;
			this.gate = gate;
			this.check = check;
		}

		@Override
		public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
			Object delegate = this.target.get();
			if (this.enabled.getAsBoolean() && "render".equals(method.getName())
					&& args != null && args.length == 1) {
				if (this.gate.shouldSkipFarFade(this.check.hasActiveGenericObjects(args[0]),
						this.check.debugWireframesEnabled())) {
					return null;
				}
			}

			if (delegate == null) {
				return fallbackObjectMethod(proxy, method, args);
			}

			try {
				return method.invoke(delegate, args);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		}
	}

	private static Object fallbackObjectMethod(Object proxy, Method method, Object[] args) {
		return switch (method.getName()) {
			case "toString" -> proxy.getClass().getName() + "@"
					+ Integer.toHexString(System.identityHashCode(proxy));
			case "hashCode" -> System.identityHashCode(proxy);
			case "equals" -> args != null && args.length == 1 && proxy == args[0];
			default -> null;
		};
	}

	/**
	 * Hands DH its far terrain back because no pack is drawn any more: the renderer, its post
	 * passes, and its own frame order with it. Called when the chain releases, and it has to be:
	 * {@link #install} runs only while a pack is drawn, so nothing else would ever put the
	 * deferred-water switch or muted post passes back, and a session whose shaders were turned off
	 * would keep DH on a frame order it only holds for a consumer. Iris keeps the same switch tied
	 * to a live condition rather than latched ({@code compat/dh/LodRendererEvents.java:92}). Quiet
	 * and idempotent: the ordinary caller is every pack unload, most of which never took the far
	 * terrain over at all.
	 * <p>
	 * DH's clouds go back to the player here too, and whether or not the far terrain was ever taken:
	 * the pack's word about them stood on its own.
	 */
	public static void handBack() {
		clouds(false);
		handBackTerrain();
	}

	/**
	 * Hands DH its terrain renderer, post passes, and frame order back without touching its cloud
	 * override. Called when a loaded pack serves no far terrain of its own (or stopped drawing it)
	 * so DH keeps drawing its far terrain with its own shading and post passes while the pack's
	 * cloud directive stays in force.
	 */
	public static void handBackTerrain() {
		if (needsRestore()) {
			restore();
		}
	}

	private static boolean needsRestore() {
		return taken || original != null || originalMeta != null || originalFarFade != null
				|| deferred || muted || aaMuted || vanillaFadeMuted;
	}

	/**
	 * Hands DH its own renderers and settings back, so that nothing of this engine stands in the
	 * way of a far terrain it has stopped being able to serve.
	 */
	private static void restore() {
		if (v34) {
			taken = false;
			opaqueTaken = false;
		}

		restorePostProxies();

		if (!v34 && rendererField != null && original != null) {
			Object previous = original;
			original = null;
			try {
				rendererField.set(lodRenderer, previous);
			} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
				// Nothing left to try: the field that was written once cannot be written back. Said
				// at debug alone, the line that brought us here having already told the reader what
				// is lost.
				Leadlight.logger().debug("Distant Horizons' own far terrain renderer cannot be put "
						+ "back", e);
			}
		}

		postGate.reset();

		// And its own frame order with it, so a DH handed back draws exactly as it does where this
		// engine does not stand in the way. Iris clears the same switch when it stops overriding
		// (compat/dh/LodRendererEvents.java:92 setting it from a live condition).
		if (deferred) {
			deferred = false;
			try {
				Object proxy = renderProxyField.get(null);
				if (proxy != null) {
					deferTransparentMethod.invoke(proxy, false);
				}
			} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
				Leadlight.logger().debug("Distant Horizons' deferred water switch cannot be put back", e);
			}
		}

		// And its own post passes, which are worth having again the moment their image is the
		// one on screen. Handed back to the PLAYER rather than set true: what the menu says is his,
		// and this engine only ever stood in front of it.
		if (muted) {
			try {
				// Cleared only where the clearing really ran: a throw leaves the debt standing,
				// and so does UNREACHED, so the next restore tries again rather than forgetting
				// that a switch of the player's is still overridden.
				if (hold(null) != UNREACHED) {
					muted = false;
				}
			} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
				Leadlight.logger().debug("Distant Horizons' own ambient occlusion and fog cannot be "
						+ "handed back", e);
			}
		}

		restoreExtra();

		// And the reading of DH's listing, because DH is free to drop what is in it the moment it has
		// its own renderer back: a session that stops drawing a pack would otherwise hold a far
		// view's worth of containers, and the buffers under them, until it draws one again.
		forget();
	}

	/** Restores {@code farFadeRenderer} first, then {@code metaRenderer}, preserving coupling. */
	private static void restorePostProxies() {
		if (v34) {
			originalFarFade = null;
			originalMeta = null;
			return;
		}

		if (farFadeRendererField != null && originalFarFade != null) {
			Object previous = originalFarFade;
			originalFarFade = null;
			try {
				farFadeRendererField.set(lodRenderer, previous);
			} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
				Leadlight.logger().debug("Distant Horizons' far-fade renderer cannot be put back", e);
			}
		}

		if (metaRendererField != null && originalMeta != null) {
			Object previous = originalMeta;
			originalMeta = null;
			try {
				metaRendererField.set(lodRenderer, previous);
			} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
				Leadlight.logger().debug("Distant Horizons' meta renderer cannot be put back", e);
			}
		}
	}

	private static void restoreExtra() {
		if (aaMuted && aaConfigEntry != null) {
			try {
				setConfigEntryApiValue(aaConfigEntry, null, null);
				aaMuted = false;
			} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
				Leadlight.logger().debug("Distant Horizons' anti-aliasing override cannot be cleared",
						e);
			}
		}

		if (vanillaFadeMuted && vanillaFadeConfigEntry != null) {
			try {
				setConfigEntryApiValue(vanillaFadeConfigEntry, null, null);
				vanillaFadeMuted = false;
			} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
				Leadlight.logger().debug("Distant Horizons' vanilla fade override cannot be cleared",
						e);
			}
		}

		if (!aaMuted && !vanillaFadeMuted) {
			extraMuted = false;
		}
	}

	/**
	 * Lets go of DH's last listing and of both answers read out of it.
	 * <p>
	 * Dropped rather than emptied, because one caller is {@link #restore} and one road to it runs
	 * through {@link #checkStride}, which closes the road in the middle of a walk of the listing:
	 * {@link #build} holds the array it walks, so a drop under it leaves that one reading whole, and
	 * {@link #drops} is what tells the caller above it not to keep the answer afterwards.
	 */
	private static void forget() {
		drops++;
		listed = NOTHING;
		listedCount = 0;
		opaqueSections = null;
		translucentSections = null;
	}

	/**
	 * One half of one pass, out of DH's objects and into this engine's, and only when DH's listing
	 * is not the one the last answer was read out of.
	 * <p>
	 * The two halves keep an answer each because they are not the same reading: one walks a
	 * container's opaque wrappers and the other its transparent ones, so a listing that did not move
	 * still owes two lists. The listing itself is asked once per half all the same, and a listing
	 * that moved drops both: DH refills its set in the frame's first half, so an answer kept for the
	 * second would otherwise outlive the set it came out of.
	 */
	private static List<Section> sections(Object set, boolean opaque)
			throws ReflectiveOperationException {
		drawn = true;

		int count = (Integer) setSize.invoke(set);
		boolean moved = moved(set, count);

		// Under the switch both halves are read again whether the listing moved or not, so that a
		// frame reading it and a frame reusing what it read come off ONE jar. What the switch cannot
		// put back is the comparison above, which is what records the listing: the two readings
		// therefore differ by the reading alone, and the comparison's own price, one member read a
		// section that allocates nothing against the dozen reads and the five objects the reading
		// costs, is on both sides.
		if (moved || PassTimings.keepRedoneWork()) {
			opaqueSections = null;
			translucentSections = null;
		}

		List<Section> kept = opaque ? opaqueSections : translucentSections;
		if (kept == null) {
			int dropped = drops;
			kept = build(count, opaque);

			// Kept only where the walk left the road as it found it, which is what the count is
			// there for: checkStride closes the road from inside build and forgets on its way out,
			// and this answer written over that would hold what the forgetting just let go of.
			if (drops == dropped) {
				if (opaque) {
					opaqueSections = kept;
				} else {
					translucentSections = kept;
				}
			}
		}

		return kept;
	}

	/**
	 * Whether DH's listing holds other containers than the kept answers were read out of, and
	 * records the ones it holds now either way.
	 * <p>
	 * Walked whole rather than left the moment a difference shows, and that is not tidiness: the
	 * record IS what {@link #build} reads, so a walk that stopped early would build one half out of
	 * this frame's listing and the rest out of the last one.
	 */
	private static boolean moved(Object set, int count) throws ReflectiveOperationException {
		boolean moved = count != listedCount;
		if (listed.length < count) {
			listed = new Object[count];
			moved = true;
		}

		try {
			for (int index = 0; index < count; index++) {
				Object one = setGet.invokeExact(set, index);
				if (listed[index] != one) {
					listed[index] = one;
					moved = true;
				}
			}
		} catch (RuntimeException | Error e) {
			throw e;
		} catch (Throwable e) {
			// A handle hands back whatever its target threw, which is anything at all, where every
			// caller up to the proxy is written around the three this class can meet. DH's own
			// member reader declares none of its own, so this is the road nothing walks.
			throw new InvocationTargetException(e);
		}

		if (moved) {
			// Nothing of DH's held past the listing that named it: a far view walked away from would
			// otherwise keep its containers, and the buffers under them, for the whole session.
			Arrays.fill(listed, count, listed.length, null);
			listedCount = count;
		}

		return moved;
	}

	/**
	 * One half of one listing, out of DH's objects and into this engine's.
	 * <p>
	 * Off the record {@link #moved} has just taken rather than out of DH a second time: it is the
	 * same listing walked one call earlier, and asking for it twice would put back half of what
	 * comparing it costs. Held here for the length of the walk, so that a {@link #checkStride} that
	 * closes the road part way through leaves this one reading whole.
	 */
	private static List<Section> build(int count, boolean opaque)
			throws ReflectiveOperationException {
		Object[] containers = listed;

		// Given the width DH just answered with rather than grown into it. A far view hands out
		// thousands of sections, and a list that starts at ten reaches that by allocating a longer
		// array and copying the old one into it a dozen times over.
		List<Section> sections = new ArrayList<>(count);

		// One list refilled section by section rather than one built per section: the record copies
		// what it is handed, so nothing downstream can be holding this one, and a far view hands out
		// thousands of sections.
		List<Piece> pieces = new ArrayList<>();

		for (int index = 0; index < count; index++) {
			Object one = containers[index];
			if (one == null) {
				continue;
			}

			pieces.clear();
			if (v34) {
				if (opaque) {
					collect(pieces, (Object[]) opaqueBuffersMethod.invoke(one));
					collect(pieces, (Object[]) withoutSsaoBuffersMethod.invoke(one));
				} else {
					collect(pieces, (Object[]) translucentBuffersMethod.invoke(one));
				}
			} else {
				collect(pieces, (Object[]) (opaque ? opaqueBuffersField : translucentBuffersField)
						.get(one));
			}

			if (!pieces.isEmpty()) {
				// Handed the working list, not a copy of it: the record's own constructor copies,
				// so copying here made the same array twice.
				if (v34) {
					Object corner = cornerMethod.invoke(one);
					sections.add(new Section(cornerXField.getInt(corner),
							cornerYField.getInt(corner), cornerZField.getInt(corner), pieces));
				} else {
					Object corner = cornerField.get(one);
					sections.add(new Section((Integer) cornerXMethod.invoke(corner),
							(Integer) cornerYMethod.invoke(corner),
							(Integer) cornerZMethod.invoke(corner), pieces));
				}
			}
		}

		// Counted where it is really built, which is what makes the count worth reading: a frame that
		// reused an answer adds nothing here, so a still camera on a settled far view reads nought.
		PassTimings.censusFarSections(sections.size());

		// Handed over as it stands rather than copied. The copy was one more array as wide as the far
		// view, twice a frame, and it bought nothing: this list is built here and is not the reused
		// one above it. What holds it afterwards reads it and never writes it, which is what lets the
		// same list answer several frames: {@code DistantDraw} keeps it for the light's own stage at
		// the tail of the frame and puts a fresh one in its place.
		return sections;
	}

	/**
	 * Adds the uploaded buffers of one wrapper array to a section's pieces, in the objects of this
	 * engine and out of DH's. Null arrays and unuploaded or closed buffers are skipped cleanly.
	 */
	private static void collect(List<Piece> pieces, Object[] wrappers)
			throws ReflectiveOperationException {
		if (wrappers == null) {
			return;
		}

		for (Object wrapper : wrappers) {
			if (wrapper == null || !uploadedField.getBoolean(wrapper)) {
				continue;
			}

			// Asked once and kept: the read below it is reflective like every other here, and it
			// answered the same number twice for every buffer of every section of every frame so
			// that one check could have it on the one frame a session where it looks.
			int written = vertexCountField.getInt(wrapper);
			if (written <= 0) {
				continue;
			}

			Object vertices = vertexBufferField.get(wrapper);
			Object indices = indexBufferMethod.invoke(wrapper);
			if (vertices instanceof GpuBuffer vertexBuffer
					&& indices instanceof GpuBuffer indexBuffer
					&& !vertexBuffer.isClosed()) {
				checkStride(vertexBuffer, written);
				pieces.add(new Piece(vertexBuffer, indexBuffer, indexCountField.getInt(wrapper)));
			}
		}
	}

	/**
	 * Called by {@link dev.leadlight.mixin.dh.DhTerrainRendererMixin} on DH 3.4+'s
	 * {@code BlazeDhRenderApiDefinition.getTerrainRenderer}: returns this engine's proxy while
	 * takeover is active, remembering DH's own renderer for fallback passes.
	 */
	public static Object terrainRenderer(Object standing) {
		if (!taken || !v34 || substitute == null || standing == null || standing == substitute) {
			return standing;
		}

		original = standing;
		return substitute;
	}

	/**
	 * Called by {@link dev.leadlight.mixin.dh.DhTerrainRendererMixin} on DH 3.4+'s
	 * {@code BlazeDhRenderApiDefinition.getMetaRenderer}: returns the gating proxy while takeover
	 * is active so unused {@code copyToMcTexture} passes are skipped.
	 */
	public static Object metaRenderer(Object standing) {
		if (!taken || !v34 || !postProxiesUsable || metaSubstitute == null || standing == null
				|| standing == metaSubstitute) {
			return standing;
		}

		originalMeta = standing;
		if (!postProxiesReported) {
			postProxiesReported = true;
			Leadlight.logger().info(farFadeSubstitute != null
					? "Distant Horizons' far-fade and apply passes are gated while this engine "
							+ "draws the far terrain"
					: "Distant Horizons' apply pass is gated while this engine draws the far "
							+ "terrain");
		}
		return metaSubstitute;
	}

	/**
	 * Called by {@link dev.leadlight.mixin.dh.DhTerrainRendererMixin} on DH 3.4+'s
	 * {@code BlazeDhRenderApiDefinition.getFarFadeRenderer}: returns the coupled gating proxy only
	 * while {@link #metaRenderer} is also active so far-fade never skips without apply skipping.
	 */
	public static Object farFadeRenderer(Object standing) {
		if (!taken || !v34 || !postProxiesUsable || metaSubstitute == null || originalMeta == null
				|| farFadeSubstitute == null || standing == null || standing == farFadeSubstitute) {
			return standing;
		}

		originalFarFade = standing;
		return farFadeSubstitute;
	}

	/** Package-private test helper for exercising the DH 3.4 or DH 3.3 proxy with fake classes. */
	static Object bindForTest(boolean modeV34, Class<?> rendererType, Object fallback,
			Class<?> container, Class<?> setType, Class<?> wrapper, DrawSink sink)
			throws ReflectiveOperationException {
		resetForTest();
		v34 = modeV34;
		v34Detected = modeV34;
		if (modeV34) {
			resolveGeometryV34(container, setType, wrapper);
		} else {
			resolveGeometryV33(container, setType, wrapper);
		}
		original = fallback;
		drawSink = sink;
		substitute = Proxy.newProxyInstance(rendererType.getClassLoader(),
				new Class<?>[] { rendererType }, new Handler());
		resolved = true;
		usable = true;
		taken = modeV34;
		return substitute;
	}

	/** Resets static state after unit tests. */
	static void resetForTest() {
		resolved = false;
		usable = false;
		v34 = false;
		v34Detected = null;
		taken = false;
		opaqueTaken = false;
		apiFixLogged = false;
		original = null;
		substitute = null;
		lodRenderer = null;
		rendererField = null;
		postProxiesUsable = true;
		postProxiesReported = false;
		metaRendererField = null;
		originalMeta = null;
		metaSubstitute = null;
		farFadeRendererField = null;
		originalFarFade = null;
		farFadeSubstitute = null;
		postGate.reset();
		postCheck = PostCheck.CONSERVATIVE;
		deferred = false;
		muted = false;
		mutable = true;
		extraResolved = false;
		extraMutable = true;
		extraMuted = false;
		aaMuted = false;
		vanillaFadeMuted = false;
		cloudsHeld = false;
		cloudsHoldable = true;
		reported = false;
		strideChecked = false;
		drawSink = DistantDraw::draw;
		forget();
	}

	/** Says once what the far terrain really holds, which is what tells a reader it is reachable. */
	private static void report(List<Section> sections, boolean opaque) {
		if (reported || sections.isEmpty()) {
			return;
		}

		reported = true;
		int pieces = sections.stream().mapToInt(one -> one.pieces().size()).sum();
		int indices = sections.stream().flatMap(one -> one.pieces().stream())
				.mapToInt(Piece::indexCount).sum();
		Leadlight.logger().info("Distant Horizons' far terrain is reachable on this backend: {} "
				+ "sections, {} buffers, {} indices in the {} half", sections.size(), pieces, indices,
				opaque ? "opaque" : "translucent");
	}

	/**
	 * Checks that DH really wrote its vertices as wide as the format this engine declares over them,
	 * once a session, and closes the road when it did not.
	 */
	private static void checkStride(GpuBuffer vertices, int count) {
		if (strideChecked || count <= 0) {
			return;
		}

		strideChecked = true;
		int expected = v34 ? DistantMesh.STRIDE_V34 : DistantMesh.STRIDE;
		long stride = vertices.size() / count;
		if (stride != expected) {
			usable = false;
			restore();
			Leadlight.logger().warn("Distant Horizons writes {} bytes a vertex where this engine's "
					+ "format declares {}, so that mod keeps drawing its far terrain with its own "
					+ "shader for the rest of this session: read through the wrong format, its "
					+ "buffers would draw a landscape out of the wrong bytes", stride, expected);
		}
	}

	/**
	 * Per-frame gate coupling {@code farFadeRenderer} and {@code metaRenderer.copyToMcTexture}.
	 * <p>
	 * In DH 3.3+, {@code copyToMcTexture} overwrites Minecraft's main colour target with
	 * {@code dhColorTexture} unconditionally (no blend, no depth discard), relying on
	 * {@code farFadeRenderer} to have blended Minecraft's sky into {@code dhColorTexture} first.
	 * Sharing one decision per frame guarantees {@code farFadeRenderer} never skips on a frame
	 * where {@code copyToMcTexture} still runs.
	 */
	static final class PostGate {

		private boolean terrainDrawn;
		private boolean farFadeDecided;
		private boolean skipApply;

		void onClear() {
			this.terrainDrawn = false;
			this.farFadeDecided = false;
			this.skipApply = false;
		}

		void onTerrainFallback() {
			this.terrainDrawn = true;
		}

		boolean shouldSkipFarFade(boolean genericActive, boolean debugActive) {
			this.farFadeDecided = true;
			this.skipApply = !this.terrainDrawn && !genericActive && !debugActive;
			return this.skipApply;
		}

		boolean shouldSkipCopyToMc(BooleanSupplier genericActive, BooleanSupplier debugActive) {
			if (this.farFadeDecided) {
				return this.skipApply;
			}

			return !this.terrainDrawn && !genericActive.getAsBoolean()
					&& !debugActive.getAsBoolean();
		}

		void reset() {
			onClear();
		}
	}

	/**
	 * Inspects DH's generic object renderer and debug wireframe flags to determine whether DH drew
	 * non-terrain content into {@code dhColorTexture} on the current frame. Fails conservatively
	 * (answers {@code true}) whenever DH's runtime shape is unrecognized so generic objects or
	 * debug overlays are never silently hidden.
	 */
	static final class PostCheck {

		static final PostCheck CONSERVATIVE = new PostCheck(null, null, null, null, null, null,
				null, null, null, null, null, null, null, null);

		private final Object enableGenericEntry;
		private final Field genericRendererField;
		private final Class<?> blazeGenericType;
		private final Field boxGroupByIdField;
		private final Field genericRegisterField;
		private final Method boxListMethod;
		private final Field groupActiveField;
		private final Field groupContainerField;
		private final Class<?> blazeContainerType;
		private final Field uploadedBoxCountField;
		private final Method containerStateMethod;
		private final Object renderState;
		private final Object debugWireframeEntry;
		private final Object positionFinderEntry;

		PostCheck(Object enableGenericEntry, Field genericRendererField, Class<?> blazeGenericType,
				Field boxGroupByIdField, Field groupActiveField, Field groupContainerField,
				Class<?> blazeContainerType, Field uploadedBoxCountField,
				Method containerStateMethod, Object renderState, Object debugWireframeEntry,
				Object positionFinderEntry) {
			this(enableGenericEntry, genericRendererField, blazeGenericType, boxGroupByIdField,
					null, null, groupActiveField, groupContainerField, blazeContainerType,
					uploadedBoxCountField, containerStateMethod, renderState, debugWireframeEntry,
					positionFinderEntry);
		}

		PostCheck(Object enableGenericEntry, Field genericRendererField, Class<?> blazeGenericType,
				Field boxGroupByIdField, Field genericRegisterField, Method boxListMethod,
				Field groupActiveField, Field groupContainerField, Class<?> blazeContainerType,
				Field uploadedBoxCountField, Method containerStateMethod, Object renderState,
				Object debugWireframeEntry, Object positionFinderEntry) {
			this.enableGenericEntry = enableGenericEntry;
			this.genericRendererField = genericRendererField;
			this.blazeGenericType = blazeGenericType;
			this.boxGroupByIdField = boxGroupByIdField;
			this.genericRegisterField = genericRegisterField;
			this.boxListMethod = boxListMethod;
			this.groupActiveField = groupActiveField;
			this.groupContainerField = groupContainerField;
			this.blazeContainerType = blazeContainerType;
			this.uploadedBoxCountField = uploadedBoxCountField;
			this.containerStateMethod = containerStateMethod;
			this.renderState = renderState;
			this.debugWireframeEntry = debugWireframeEntry;
			this.positionFinderEntry = positionFinderEntry;
		}

		static PostCheck resolveV34() {
			Object enableGeneric = optionalStaticField(CONFIG_GENERIC, "enableGenericRendering");
			Object debugWireframe = optionalStaticField(CONFIG_DEBUG_WIREFRAME, "enableRendering");
			Object positionFinder = optionalStaticField(CONFIG_POSITION_FINDER,
					"positionFinderEnable");

			Field registerField = null;
			Method renderBoxList = null;
			Field activeField = null;
			Field containerField = null;
			Class<?> blazeContainer = null;
			Field boxCountField = null;
			Method stateMethod = null;
			Object renderEnum = null;

			try {
				Class<?> paramsType = Class.forName(RENDER_PARAM_V34);
				registerField = paramsType.getField("genericRegister");
				renderBoxList = registerField.getType().getMethod("getRenderBoxList");

				Class<?> groupType = Class.forName(BOX_GROUP);
				activeField = groupType.getDeclaredField("active");
				activeField.setAccessible(true);
				containerField = groupType.getDeclaredField("vertexBufferContainer");
				containerField.setAccessible(true);

				blazeContainer = Class.forName(GENERIC_VBO);
				boxCountField = blazeContainer.getDeclaredField("uploadedBoxCount");
				boxCountField.setAccessible(true);
				stateMethod = blazeContainer.getMethod("getState");

				renderEnum = Class.forName(GENERIC_VBO_STATE_V34).getField("RENDER").get(null);
			} catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
				// Partial resolution falls back conservatively to true inside hasActiveGenericObjects.
			}

			return new PostCheck(enableGeneric, null, null, null, registerField, renderBoxList,
					activeField, containerField, blazeContainer, boxCountField, stateMethod,
					renderEnum, debugWireframe, positionFinder);
		}

		static PostCheck resolve() {
			Object enableGeneric = optionalStaticField(CONFIG_GENERIC, "enableGenericRendering");
			Object debugWireframe = optionalStaticField(CONFIG_DEBUG_WIREFRAME, "enableRendering");
			Object positionFinder = optionalStaticField(CONFIG_POSITION_FINDER,
					"positionFinderEnable");

			Field genericField = null;
			Class<?> blazeGeneric = null;
			Field groupsField = null;
			Field activeField = null;
			Field containerField = null;
			Class<?> blazeContainer = null;
			Field boxCountField = null;
			Method stateMethod = null;
			Object renderEnum = null;

			try {
				Class<?> paramsType = Class.forName(RENDER_PARAMS);
				genericField = paramsType.getDeclaredField("genericRenderer");
				genericField.setAccessible(true);

				blazeGeneric = Class.forName(GENERIC_RENDERER);
				groupsField = blazeGeneric.getDeclaredField("boxGroupById");
				groupsField.setAccessible(true);

				Class<?> groupType = Class.forName(BOX_GROUP);
				activeField = groupType.getDeclaredField("active");
				activeField.setAccessible(true);
				containerField = groupType.getDeclaredField("vertexBufferContainer");
				containerField.setAccessible(true);

				blazeContainer = Class.forName(GENERIC_VBO);
				boxCountField = blazeContainer.getDeclaredField("uploadedBoxCount");
				boxCountField.setAccessible(true);
				stateMethod = blazeContainer.getMethod("getState");

				renderEnum = Class.forName(GENERIC_VBO_STATE).getField("RENDER").get(null);
			} catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
				// Partial resolution falls back conservatively to true inside hasActiveGenericObjects.
			}

			return new PostCheck(enableGeneric, genericField, blazeGeneric, groupsField,
					activeField, containerField, blazeContainer, boxCountField, stateMethod,
					renderEnum, debugWireframe, positionFinder);
		}

		boolean hasActiveGenericObjects(Object renderParams) {
			if (renderParams == null) {
				return true;
			}

			try {
				if (this.enableGenericEntry != null
						&& Boolean.FALSE.equals(readConfigEntry(this.enableGenericEntry))) {
					return false;
				}

				Collection<?> groups;
				if (this.genericRegisterField != null && this.boxListMethod != null) {
					Object register = this.genericRegisterField.get(renderParams);
					if (register == null) {
						return false;
					}
					Object rawList = this.boxListMethod.invoke(register);
					if (!(rawList instanceof Collection<?> list)) {
						return true;
					}
					groups = list;
				} else if (this.genericRendererField != null) {
					Object genericRenderer = this.genericRendererField.get(renderParams);
					if (genericRenderer == null) {
						return false;
					}
					if (this.blazeGenericType == null
							|| !this.blazeGenericType.isInstance(genericRenderer)
							|| this.boxGroupByIdField == null) {
						return true;
					}
					Object rawMap = this.boxGroupByIdField.get(genericRenderer);
					if (!(rawMap instanceof Map<?, ?> map)) {
						return true;
					}
					groups = map.values();
				} else {
					return true;
				}

				if (this.groupActiveField == null || this.groupContainerField == null
						|| this.blazeContainerType == null || this.uploadedBoxCountField == null
						|| this.containerStateMethod == null || this.renderState == null) {
					return true;
				}

				Class<?> groupType = this.groupActiveField.getDeclaringClass();
				for (Object group : groups) {
					if (group == null) {
						continue;
					}

					if (!groupType.isInstance(group)) {
						return true;
					}

					if (!this.groupActiveField.getBoolean(group)) {
						continue;
					}

					Object container = this.groupContainerField.get(group);
					if (container == null) {
						continue;
					}

					if (!this.blazeContainerType.isInstance(container)) {
						return true;
					}

					if (this.containerStateMethod.invoke(container) == this.renderState
							&& this.uploadedBoxCountField.getInt(container) > 0) {
						return true;
					}
				}

				return false;
			} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
				return true;
			}
		}

		boolean debugWireframesEnabled() {
			try {
				if (this.debugWireframeEntry != null
						&& Boolean.TRUE.equals(readConfigEntry(this.debugWireframeEntry))) {
					return true;
				}

				if (this.positionFinderEntry != null
						&& Boolean.TRUE.equals(readConfigEntry(this.positionFinderEntry))) {
					return true;
				}

				return false;
			} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
				return true;
			}
		}

		private static Object readConfigEntry(Object entry) throws ReflectiveOperationException {
			return entry.getClass().getMethod("get").invoke(entry);
		}
	}
}
