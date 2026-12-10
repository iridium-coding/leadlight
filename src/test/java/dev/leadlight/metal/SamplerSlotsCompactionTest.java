package dev.leadlight.metal;

import org.junit.jupiter.api.Test;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.util.spvc.Spv;
import org.lwjgl.util.spvc.Spvc;
import org.lwjgl.util.spvc.SpvcMslResourceBinding;
import org.lwjgl.util.spvc.SpvcReflectedResource;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.BitSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@link SamplerSlots#remapCompacted} and {@link SamplerSlots#takeIfBaked} against
 * Metallum's per-stage sampler compaction flow using live SPIR-V compilation and SPIRV-Cross MSL
 * translation.
 */
class SamplerSlotsCompactionTest {

	private static final int[] RESOURCE_TYPES = {
			Spvc.SPVC_RESOURCE_TYPE_UNIFORM_BUFFER,
			Spvc.SPVC_RESOURCE_TYPE_SAMPLED_IMAGE,
			Spvc.SPVC_RESOURCE_TYPE_SEPARATE_IMAGE,
			Spvc.SPVC_RESOURCE_TYPE_SEPARATE_SAMPLERS
	};

	private static final int[] SAMPLER_RESOURCE_TYPES = {
			Spvc.SPVC_RESOURCE_TYPE_SAMPLED_IMAGE,
			Spvc.SPVC_RESOURCE_TYPE_SEPARATE_SAMPLERS
	};

	@Test
	void withinSixteenSamplersSkipsTableAndKeepsMetallumSlots() {
		// Binding 0: UBO (metal buffer 0)
		// Binding 1: samplerBuffer texel buffer (metal texture 0, excluded from sampler compaction)
		// Bindings 2..17: 16 active sampled images (metal textures 1..16, native sampler slots 0..15)
		// Binding 18: declared but inactive sampled image (metal texture 17, slot -1)
		int[] metalIndices = new int[19];
		metalIndices[0] = 0;
		for (int i = 1; i < metalIndices.length; i++) {
			metalIndices[i] = i - 1;
		}

		String vertexGlsl = """
				#version 450
				layout(std140, binding = 0) uniform Globals { vec4 uVal; };
				layout(binding = 3) uniform sampler2D colortex1;
				layout(binding = 8) uniform sampler2D colortex6;
				layout(location = 0) out vec4 vOut;
				void main() {
					vOut = uVal + texture(colortex1, vec2(0.5)) + texture(colortex6, vec2(0.5));
					gl_Position = vec4(0.0, 0.0, 0.0, 1.0);
				}
				""";

		StringBuilder frag = new StringBuilder();
		frag.append("#version 450\n");
		frag.append("layout(std140, binding = 0) uniform Globals { vec4 uVal; };\n");
		frag.append("layout(binding = 1) uniform samplerBuffer texelBuf;\n");
		for (int i = 0; i < 14; i++) {
			frag.append("layout(binding = ").append(2 + i)
					.append(") uniform sampler2D colortex").append(i).append(";\n");
		}
		frag.append("layout(binding = 16) uniform sampler2D shadowtex0;\n");
		frag.append("layout(binding = 17) uniform sampler2D noisetex;\n");
		frag.append("layout(binding = 18) uniform sampler2D unusedTex;\n");
		frag.append("layout(location = 0) out vec4 outColor;\n");
		frag.append("void main() {\n");
		frag.append("    vec4 acc = uVal + texelFetch(texelBuf, 0);\n");
		for (int i = 0; i < 14; i++) {
			frag.append("    acc += texture(colortex").append(i).append(", vec2(0.5));\n");
		}
		frag.append("    acc += texture(shadowtex0, vec2(0.5)) + texture(noisetex, vec2(0.5));\n");
		frag.append("    outColor = acc;\n");
		frag.append("}\n");

		SamplerSlots.begin();
		StageResult vertex = compileStage(vertexGlsl, Shaderc.shaderc_glsl_vertex_shader, metalIndices);
		StageResult fragment = compileStage(frag.toString(), Shaderc.shaderc_glsl_fragment_shader,
				metalIndices);

		// No stage overflowed 16 samplers, so no table is attached and Metallum's slots are untouched.
		byte[] table = SamplerSlots.takeIfBaked();
		assertNull(table, "Pipelines with <=16 active samplers per stage must not attach a table");

		assertArrayEquals(vertex.nativeSlots(), vertex.finalSlots());
		assertArrayEquals(fragment.nativeSlots(), fragment.finalSlots());

		assertEquals(0, vertex.finalSlots()[3]);
		assertEquals(1, vertex.finalSlots()[8]);
		assertEquals(-1, vertex.finalSlots()[0]);

		assertEquals(-1, fragment.finalSlots()[0], "UBO must not receive a sampler slot");
		assertEquals(-1, fragment.finalSlots()[1], "samplerBuffer must not receive a sampler slot");
		for (int i = 0; i < 16; i++) {
			assertEquals(i, fragment.finalSlots()[2 + i], "Active binding " + (2 + i));
		}
		assertEquals(-1, fragment.finalSlots()[18], "Inactive binding must stay -1");

		assertFalse(fragment.msl().contains("constexpr sampler"),
				"No constexpr samplers should be baked when <=16 active samplers");
		assertEquals(0, mslSamplerIndex(fragment.msl(), "colortex0"));
		assertEquals(14, mslSamplerIndex(fragment.msl(), "shadowtex0"));
		assertEquals(15, mslSamplerIndex(fragment.msl(), "noisetex"));
		assertEquals(metalIndices[16], mslTextureIndex(fragment.msl(), "shadowtex0"));
		assertEquals(metalIndices[17], mslTextureIndex(fragment.msl(), "noisetex"));
		assertEquals(metalIndices[1], mslTextureIndex(fragment.msl(), "texelBuf"));
		assertEquals(-1, mslSamplerIndex(fragment.msl(), "texelBuf"));
	}

	@Test
	void fragmentOverflowBakesColortexAndPreservesNonOverflowingVertexSlots() {
		// Binding 0: UBO (metal buffer 0)
		// Binding 1: samplerBuffer texel buffer (metal texture 0)
		// Bindings 2..17: float colortex0..colortex15 (metal textures 1..16)
		// Binding 18: integer usampler2D colortex16 (metal texture 17)
		// Binding 19: shadowtex0 (metal texture 18)
		// Binding 20: noisetex (metal texture 19)
		// Binding 21: customImg (metal texture 20)
		int[] metalIndices = new int[22];
		metalIndices[0] = 0;
		for (int i = 1; i < metalIndices.length; i++) {
			metalIndices[i] = i - 1;
		}

		// Vertex uses only 2 samplers (bindings 2 and 20) -> no overflow in vertex.
		String vertexGlsl = """
				#version 450
				layout(std140, binding = 0) uniform Globals { vec4 uVal; };
				layout(binding = 2) uniform sampler2D colortex0;
				layout(binding = 20) uniform sampler2D noisetex;
				layout(location = 0) out vec4 vOut;
				void main() {
					vOut = uVal + texture(colortex0, vec2(0.5)) + texture(noisetex, vec2(0.5));
					gl_Position = vec4(0.0, 0.0, 0.0, 1.0);
				}
				""";

		// Fragment reads 20 active samplers (17 colortex + 3 non-colortex) + 1 samplerBuffer.
		StringBuilder frag = new StringBuilder();
		frag.append("#version 450\n");
		frag.append("layout(std140, binding = 0) uniform Globals { vec4 uVal; };\n");
		frag.append("layout(binding = 1) uniform samplerBuffer texelBuf;\n");
		for (int i = 0; i < 16; i++) {
			frag.append("layout(binding = ").append(2 + i)
					.append(") uniform sampler2D colortex").append(i).append(";\n");
		}
		frag.append("layout(binding = 18) uniform usampler2D colortex16;\n");
		frag.append("layout(binding = 19) uniform sampler2D shadowtex0;\n");
		frag.append("layout(binding = 20) uniform sampler2D noisetex;\n");
		frag.append("layout(binding = 21) uniform sampler2D customImg;\n");
		frag.append("layout(location = 0) out vec4 outColor;\n");
		frag.append("void main() {\n");
		frag.append("    vec4 acc = uVal + texelFetch(texelBuf, 0);\n");
		for (int i = 0; i < 16; i++) {
			frag.append("    acc += texture(colortex").append(i).append(", vec2(0.5));\n");
		}
		frag.append("    acc += vec4(texture(colortex16, vec2(0.5)));\n");
		frag.append("    acc += texture(shadowtex0, vec2(0.5)) + texture(noisetex, vec2(0.5))"
				+ " + texture(customImg, vec2(0.5));\n");
		frag.append("    outColor = acc;\n");
		frag.append("}\n");

		SamplerSlots.begin();
		StageResult vertex = compileStage(vertexGlsl, Shaderc.shaderc_glsl_vertex_shader, metalIndices);
		StageResult fragment = compileStage(frag.toString(), Shaderc.shaderc_glsl_fragment_shader,
				metalIndices);

		byte[] table = SamplerSlots.takeIfBaked();
		assertNotNull(table, "Overflow stage that baked colortexN must attach a slot table");

		// Metallum's native fragment slots overflowed (>= 16); finalSlots must be remapped.
		assertTrue(SamplerSlots.hasOverflow(fragment.nativeSlots()));
		assertFalse(SamplerSlots.hasOverflow(fragment.finalSlots()));

		// Baked colortex0..16 and non-sampler bindings must be -1 in both finalSlots and table.
		assertEquals(-1, fragment.finalSlots()[0]);
		assertEquals(-1, fragment.finalSlots()[1]);
		for (int b = 2; b <= 18; b++) {
			assertEquals(-1, fragment.finalSlots()[b], "Baked colortex binding " + b);
			assertEquals(-1, SamplerSlots.slot(table, b, SamplerSlots.FRAGMENT, 99),
					"Table entry for baked colortex binding " + b);
		}

		// Non-baked fragment samplers must be re-compacted to 0, 1, 2.
		assertEquals(0, fragment.finalSlots()[19]);
		assertEquals(1, fragment.finalSlots()[20]);
		assertEquals(2, fragment.finalSlots()[21]);
		assertEquals(0, SamplerSlots.slot(table, 19, SamplerSlots.FRAGMENT, -1));
		assertEquals(1, SamplerSlots.slot(table, 20, SamplerSlots.FRAGMENT, -1));
		assertEquals(2, SamplerSlots.slot(table, 21, SamplerSlots.FRAGMENT, -1));

		// Non-overflowing sibling vertex stage must retain its native compacted slots in the table!
		assertEquals(0, vertex.finalSlots()[2]);
		assertEquals(1, vertex.finalSlots()[20]);
		assertEquals(0, SamplerSlots.slot(table, 2, SamplerSlots.VERTEX, -1));
		assertEquals(1, SamplerSlots.slot(table, 20, SamplerSlots.VERTEX, -1));
		assertEquals(-1, SamplerSlots.slot(table, 19, SamplerSlots.VERTEX, 7));

		// Verify emitted fragment MSL: constexpr samplers for colortexN, real [[sampler(0..2)]] for
		// shadowtex0/noisetex/customImg, and every texture stays at metalIndices[binding].
		String msl = fragment.msl();
		assertTrue(msl.contains("constexpr sampler"), "Baked colortexN must emit constexpr sampler");
		assertTrue(msl.contains("filter::nearest"), "Integer usampler2D colortex16 must bake nearest filter");
		assertTrue(msl.contains("filter::linear"), "Float colortexN must bake linear filter");

		for (int i = 0; i <= 16; i++) {
			assertEquals(-1, mslSamplerIndex(msl, "colortex" + i),
					"colortex" + i + " must not have a [[sampler(...)]] argument");
			assertEquals(metalIndices[2 + i], mslTextureIndex(msl, "colortex" + i),
					"colortex" + i + " must keep its Metal texture index");
		}
		assertEquals(0, mslSamplerIndex(msl, "shadowtex0"));
		assertEquals(1, mslSamplerIndex(msl, "noisetex"));
		assertEquals(2, mslSamplerIndex(msl, "customImg"));
		assertEquals(metalIndices[19], mslTextureIndex(msl, "shadowtex0"));
		assertEquals(metalIndices[20], mslTextureIndex(msl, "noisetex"));
		assertEquals(metalIndices[21], mslTextureIndex(msl, "customImg"));
		assertEquals(metalIndices[1], mslTextureIndex(msl, "texelBuf"));
		assertEquals(-1, mslSamplerIndex(msl, "texelBuf"));
	}

	@Test
	void overflowPreservesShadowComparisonAndSeparateSamplers() {
		// Binding 0..15: colortex0..15 (metal textures 0..15)
		// Binding 16: sampler2DShadow shadowtex0 (metal texture 16, comparison sampler must not bake)
		// Binding 17: texture2D sepTex (SPVC_RESOURCE_TYPE_SEPARATE_IMAGE, metal texture 17, no sampler)
		// Binding 18: sampler sepSampler (SPVC_RESOURCE_TYPE_SEPARATE_SAMPLERS, metal index 18)
		int[] metalIndices = new int[19];
		for (int i = 0; i < metalIndices.length; i++) {
			metalIndices[i] = i;
		}

		StringBuilder frag = new StringBuilder("#version 450\n");
		for (int i = 0; i < 16; i++) {
			frag.append("layout(binding = ").append(i)
					.append(") uniform sampler2D colortex").append(i).append(";\n");
		}
		frag.append("layout(binding = 16) uniform sampler2DShadow shadowtex0;\n");
		frag.append("layout(binding = 17) uniform texture2D sepTex;\n");
		frag.append("layout(binding = 18) uniform sampler sepSampler;\n");
		frag.append("layout(location = 0) out vec4 outColor;\nvoid main() {\n    vec4 acc = vec4(0.0);\n");
		for (int i = 0; i < 16; i++) {
			frag.append("    acc += texture(colortex").append(i).append(", vec2(0.5));\n");
		}
		frag.append("    acc.r += texture(shadowtex0, vec3(0.5, 0.5, 0.25));\n");
		frag.append("    acc += texture(sampler2D(sepTex, sepSampler), vec2(0.5));\n");
		frag.append("    outColor = acc;\n}\n");

		SamplerSlots.begin();
		StageResult fragment = compileStage(frag.toString(), Shaderc.shaderc_glsl_fragment_shader,
				metalIndices);
		byte[] table = SamplerSlots.takeIfBaked();

		assertNotNull(table);
		assertTrue(SamplerSlots.hasOverflow(fragment.nativeSlots()));
		assertFalse(SamplerSlots.hasOverflow(fragment.finalSlots()));

		// colortex0..15 baked -> -1; sepTex (separate image) -> -1.
		for (int i = 0; i < 16; i++) {
			assertEquals(-1, fragment.finalSlots()[i]);
			assertEquals(-1, SamplerSlots.slot(table, i, SamplerSlots.FRAGMENT, 99));
		}
		assertEquals(-1, fragment.finalSlots()[17], "Separate image must not claim a sampler slot");
		assertEquals(-1, SamplerSlots.slot(table, 17, SamplerSlots.FRAGMENT, 99));

		// shadowtex0 (binding 16) -> slot 0; sepSampler (binding 18) -> slot 1.
		assertEquals(0, fragment.finalSlots()[16]);
		assertEquals(1, fragment.finalSlots()[18]);
		assertEquals(0, SamplerSlots.slot(table, 16, SamplerSlots.FRAGMENT, -1));
		assertEquals(1, SamplerSlots.slot(table, 18, SamplerSlots.FRAGMENT, -1));

		String msl = fragment.msl();
		assertEquals(0, mslSamplerIndex(msl, "shadowtex0"));
		assertEquals(16, mslTextureIndex(msl, "shadowtex0"));
		assertEquals(17, mslTextureIndex(msl, "sepTex"));
		assertTrue(msl.contains("sepSampler [[sampler(1)]]"),
				"Separate sampler must be re-compacted to [[sampler(1)]]:\n" + msl);
	}

	@Test
	void overflowWithOnlyColortexBakesAllSamplers() {
		int[] metalIndices = new int[17];
		for (int i = 0; i < metalIndices.length; i++) {
			metalIndices[i] = i;
		}

		StringBuilder frag = new StringBuilder("#version 450\n");
		for (int i = 0; i < 17; i++) {
			frag.append("layout(binding = ").append(i)
					.append(") uniform sampler2D colortex").append(i).append(";\n");
		}
		frag.append("layout(location = 0) out vec4 outColor;\nvoid main() {\n    vec4 acc = vec4(0.0);\n");
		for (int i = 0; i < 17; i++) {
			frag.append("    acc += texture(colortex").append(i).append(", vec2(0.5));\n");
		}
		frag.append("    outColor = acc;\n}\n");

		SamplerSlots.begin();
		StageResult fragment = compileStage(frag.toString(), Shaderc.shaderc_glsl_fragment_shader,
				metalIndices);
		byte[] table = SamplerSlots.takeIfBaked();

		assertNotNull(table);
		for (int i = 0; i < 17; i++) {
			assertEquals(-1, fragment.finalSlots()[i]);
			assertEquals(-1, SamplerSlots.slot(table, i, SamplerSlots.FRAGMENT, 5));
			assertEquals(-1, mslSamplerIndex(fragment.msl(), "colortex" + i));
			assertEquals(i, mslTextureIndex(fragment.msl(), "colortex" + i));
		}
		assertFalse(fragment.msl().contains("[[sampler("),
				"When all samplers are baked colortexN, MSL must emit no [[sampler(n)]] arguments");
	}

	@Test
	void overflowWithoutColortexKeepsNativeSlotsAndSkipsTable() {
		int[] metalIndices = new int[17];
		for (int i = 0; i < metalIndices.length; i++) {
			metalIndices[i] = i;
		}

		StringBuilder frag = new StringBuilder("#version 450\n");
		for (int i = 0; i < 17; i++) {
			frag.append("layout(binding = ").append(i)
					.append(") uniform sampler2D customTex").append(i).append(";\n");
		}
		frag.append("layout(location = 0) out vec4 outColor;\nvoid main() {\n    vec4 acc = vec4(0.0);\n");
		for (int i = 0; i < 17; i++) {
			frag.append("    acc += texture(customTex").append(i).append(", vec2(0.5));\n");
		}
		frag.append("    outColor = acc;\n}\n");

		SamplerSlots.begin();
		StageResult fragment = compileStage(frag.toString(), Shaderc.shaderc_glsl_fragment_shader,
				metalIndices);

		assertArrayEquals(fragment.nativeSlots(), fragment.finalSlots());
		assertNull(SamplerSlots.takeIfBaked(),
				"Nothing was baked, so no override table should be attached");
	}

	@Test
	void slotFallbackAndOverflowPredicatesHandleEdgeCases() {
		assertFalse(SamplerSlots.hasOverflow(null));
		assertFalse(SamplerSlots.hasOverflow(new int[0]));
		assertFalse(SamplerSlots.hasOverflow(new int[] { -1, 0, 15 }));
		assertTrue(SamplerSlots.hasOverflow(new int[] { 0, 16 }));

		// Null table delegates directly to Metallum's native slot.
		assertEquals(4, SamplerSlots.slot(null, 9, SamplerSlots.VERTEX, 4));
		assertEquals(-1, SamplerSlots.slot(null, 9, SamplerSlots.FRAGMENT, -1));

		// Non-null table reads binding * 2 + stage and rejects negative or out-of-range lookups.
		byte[] table = new byte[] { 0, -1, 1, 2 };
		assertEquals(0, SamplerSlots.slot(table, 0, SamplerSlots.VERTEX, 9));
		assertEquals(-1, SamplerSlots.slot(table, 0, SamplerSlots.FRAGMENT, 9));
		assertEquals(1, SamplerSlots.slot(table, 1, SamplerSlots.VERTEX, 9));
		assertEquals(2, SamplerSlots.slot(table, 1, SamplerSlots.FRAGMENT, 9));
		assertEquals(-1, SamplerSlots.slot(table, -1, SamplerSlots.VERTEX, 3));
		assertEquals(-1, SamplerSlots.slot(table, 5, SamplerSlots.FRAGMENT, 3));
		assertEquals(-1, SamplerSlots.slot(table, 0, 2, 3));

		// attach(key, null) leaves nothing to claim.
		Object key = new Object();
		SamplerSlots.attach(key, null);
		assertNull(SamplerSlots.claim(key));
		SamplerSlots.attach(key, table);
		assertArrayEquals(table, SamplerSlots.claim(key));
		assertNull(SamplerSlots.claim(key));
	}

	private record StageResult(String msl, int[] nativeSlots, int[] finalSlots) {
	}

	/**
	 * Compiles GLSL -> SPIR-V with Shaderc, then replays Metallum 29e5968's exact
	 * {@code remapResourceBindings} sequence followed by {@link SamplerSlots#remapCompacted} and
	 * {@code spvc_compiler_compile}.
	 */
	private static StageResult compileStage(String glsl, int shaderKind, int[] metalIndices) {
		byte[] spirvBytes = compileGlslToSpirv(glsl, shaderKind);
		ByteBuffer spirv = MemoryUtil.memAlloc(spirvBytes.length);
		try {
			spirv.put(spirvBytes).flip();
			IntBuffer words = spirv.asIntBuffer();

			try (MemoryStack stack = MemoryStack.stackPush()) {
				PointerBuffer pContext = stack.mallocPointer(1);
				assertEquals(Spvc.SPVC_SUCCESS, Spvc.spvc_context_create(pContext));
				long context = pContext.get(0);
				try {
					PointerBuffer pIr = stack.mallocPointer(1);
					assertEquals(Spvc.SPVC_SUCCESS,
							Spvc.spvc_context_parse_spirv(context, words, words.remaining(), pIr));
					PointerBuffer pCompiler = stack.mallocPointer(1);
					assertEquals(Spvc.SPVC_SUCCESS, Spvc.spvc_context_create_compiler(context,
							Spvc.SPVC_BACKEND_MSL, pIr.get(0), Spvc.SPVC_CAPTURE_MODE_TAKE_OWNERSHIP,
							pCompiler));
					long compiler = pCompiler.get(0);

					PointerBuffer pOptions = stack.mallocPointer(1);
					assertEquals(Spvc.SPVC_SUCCESS,
							Spvc.spvc_compiler_create_compiler_options(compiler, pOptions));
					long options = pOptions.get(0);
					Spvc.spvc_compiler_options_set_uint(options,
							Spvc.SPVC_COMPILER_OPTION_MSL_VERSION, 30100);
					Spvc.spvc_compiler_options_set_bool(options,
							Spvc.SPVC_COMPILER_OPTION_MSL_PAD_FRAGMENT_OUTPUT_COMPONENTS, true);
					assertEquals(Spvc.SPVC_SUCCESS,
							Spvc.spvc_compiler_install_compiler_options(compiler, options));

					PointerBuffer pActiveSet = stack.mallocPointer(1);
					assertEquals(Spvc.SPVC_SUCCESS,
							Spvc.spvc_compiler_get_active_interface_variables(compiler, pActiveSet));
					long activeSet = pActiveSet.get(0);
					assertEquals(Spvc.SPVC_SUCCESS,
							Spvc.spvc_compiler_set_enabled_interface_variables(compiler, activeSet));

					int[] nativeSlots = metallumRemapResourceBindings(stack, compiler, activeSet,
							metalIndices);
					int[] finalSlots = SamplerSlots.remapCompacted(compiler, activeSet, metalIndices,
							nativeSlots);

					PointerBuffer pSource = stack.mallocPointer(1);
					assertEquals(Spvc.SPVC_SUCCESS, Spvc.spvc_compiler_compile(compiler, pSource));
					String msl = MemoryUtil.memUTF8(pSource.get(0));
					return new StageResult(msl, nativeSlots, finalSlots);
				} finally {
					Spvc.spvc_context_destroy(context);
				}
			}
		} finally {
			MemoryUtil.memFree(spirv);
		}
	}

	/** Mirrors Metallum commit 29e5968's {@code MetalCrossShaderCompiler.remapResourceBindings}. */
	private static int[] metallumRemapResourceBindings(MemoryStack stack, long compiler,
			long activeSet, int[] metalIndices) {
		int[] samplerSlots = new int[metalIndices.length];
		Arrays.fill(samplerSlots, -1);

		PointerBuffer pActiveResources = stack.mallocPointer(1);
		assertEquals(Spvc.SPVC_SUCCESS,
				Spvc.spvc_compiler_create_shader_resources_for_active_variables(compiler,
						pActiveResources, activeSet));
		long activeResources = pActiveResources.get(0);

		BitSet activeSamplerBindings = new BitSet(metalIndices.length);
		PointerBuffer pList = stack.mallocPointer(1);
		PointerBuffer pCount = stack.mallocPointer(1);
		for (int type : SAMPLER_RESOURCE_TYPES) {
			assertEquals(Spvc.SPVC_SUCCESS, Spvc.spvc_resources_get_resource_list_for_type(
					activeResources, type, pList, pCount));
			int count = (int) pCount.get(0);
			if (count == 0) {
				continue;
			}
			SpvcReflectedResource.Buffer list = SpvcReflectedResource.create(pList.get(0), count);
			for (int i = 0; i < count; i++) {
				SpvcReflectedResource res = list.get(i);
				if (type == Spvc.SPVC_RESOURCE_TYPE_SAMPLED_IMAGE) {
					long baseType = Spvc.spvc_compiler_get_type_handle(compiler, res.base_type_id());
					int dim = Spvc.spvc_type_get_image_dimension(baseType);
					if (dim == Spv.SpvDimBuffer || dim == Spv.SpvDimSubpassData) {
						continue;
					}
				}
				int binding = Spvc.spvc_compiler_get_decoration(compiler, res.id(),
						Spv.SpvDecorationBinding);
				if (binding >= 0 && binding < metalIndices.length) {
					activeSamplerBindings.set(binding);
				}
			}
		}

		int nextSlot = 0;
		for (int b = activeSamplerBindings.nextSetBit(0); b >= 0;
				b = activeSamplerBindings.nextSetBit(b + 1)) {
			samplerSlots[b] = nextSlot++;
		}

		PointerBuffer pResources = stack.mallocPointer(1);
		assertEquals(Spvc.SPVC_SUCCESS, Spvc.spvc_compiler_create_shader_resources(compiler, pResources));
		long resources = pResources.get(0);
		int stage = Spvc.spvc_compiler_get_execution_model(compiler);
		for (int type : RESOURCE_TYPES) {
			assertEquals(Spvc.SPVC_SUCCESS,
					Spvc.spvc_resources_get_resource_list_for_type(resources, type, pList, pCount));
			int count = (int) pCount.get(0);
			if (count == 0) {
				continue;
			}
			SpvcReflectedResource.Buffer list = SpvcReflectedResource.create(pList.get(0), count);
			for (int i = 0; i < count; i++) {
				int id = list.get(i).id();
				int binding = Spvc.spvc_compiler_get_decoration(compiler, id,
						Spv.SpvDecorationBinding);
				if (binding < 0 || binding >= metalIndices.length) {
					continue;
				}
				int metalIndex = metalIndices[binding];
				int samplerSlot = samplerSlots[binding] >= 0 ? samplerSlots[binding] : 0;
				SpvcMslResourceBinding rb = SpvcMslResourceBinding.malloc(stack);
				Spvc.spvc_msl_resource_binding_init(rb);
				rb.stage(stage)
						.desc_set(0)
						.binding(binding)
						.msl_buffer(metalIndex)
						.msl_texture(metalIndex)
						.msl_sampler(samplerSlot);
				assertEquals(Spvc.SPVC_SUCCESS,
						Spvc.spvc_compiler_msl_add_resource_binding(compiler, rb));
			}
		}
		return samplerSlots;
	}

	private static byte[] compileGlslToSpirv(String glsl, int shaderKind) {
		long compiler = Shaderc.shaderc_compiler_initialize();
		long options = Shaderc.shaderc_compile_options_initialize();
		long result = 0L;
		try {
			Shaderc.shaderc_compile_options_set_target_env(options,
					Shaderc.shaderc_target_env_vulkan, Shaderc.shaderc_env_version_vulkan_1_2);
			Shaderc.shaderc_compile_options_set_generate_debug_info(options);
			result = Shaderc.shaderc_compile_into_spv(compiler, glsl, shaderKind, "test.glsl",
					"main", options);
			int status = Shaderc.shaderc_result_get_compilation_status(result);
			if (status != Shaderc.shaderc_compilation_status_success) {
				throw new AssertionError("Shaderc failed (" + status + "): "
						+ Shaderc.shaderc_result_get_error_message(result));
			}
			ByteBuffer bytes = Shaderc.shaderc_result_get_bytes(result);
			byte[] copy = new byte[bytes.remaining()];
			bytes.get(copy);
			return copy;
		} finally {
			if (result != 0L) {
				Shaderc.shaderc_result_release(result);
			}
			Shaderc.shaderc_compile_options_release(options);
			Shaderc.shaderc_compiler_release(compiler);
		}
	}

	private static int mslTextureIndex(String msl, String name) {
		Matcher m = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*\\[\\[texture\\((\\d+)\\)\\]\\]")
				.matcher(msl);
		return m.find() ? Integer.parseInt(m.group(1)) : -1;
	}

	private static int mslSamplerIndex(String msl, String name) {
		Matcher m = Pattern.compile("\\b" + Pattern.quote(name) + "Smplr\\s*\\[\\[sampler\\((\\d+)\\)\\]\\]")
				.matcher(msl);
		return m.find() ? Integer.parseInt(m.group(1)) : -1;
	}
}
