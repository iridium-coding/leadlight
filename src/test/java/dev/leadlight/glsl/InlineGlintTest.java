package dev.leadlight.glsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.leadlight.pack.model.ProgramStage;
import dev.leadlight.pack.source.ExpansionStats;
import dev.leadlight.pack.source.IncludeExpander.ExpandedUnit;

import org.junit.jupiter.api.Test;

import java.util.BitSet;
import java.util.List;
import java.util.Map;

/**
 * Verifies GLSL translation for Minecraft 26.3's combined inline-glint pipelines:
 * {@code mc_hasGlint()}, {@code mc_sampleGlint()}, {@code UV0}/{@code UV3} glint coordinates,
 * identity preservation for pack reads of {@code gl_TextureMatrix[0]}, and shadow-pass parity.
 */
class InlineGlintTest {

	private static final String ENTITY_VERTEX = """
			#version 120
			varying vec2 texCoord;
			void main() {
				texCoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
				gl_Position = ftransform();
			}
			""";

	private static final String ENTITY_FRAGMENT_WITH_GLINT = """
			#version 120
			uniform sampler2D tex;
			varying vec2 texCoord;
			void main() {
				vec4 color = texture2D(tex, texCoord);
				if (mc_hasGlint()) {
					vec3 glint = mc_sampleGlint();
					color.rgb += glint * glint;
				}
				gl_FragData[0] = color;
			}
			""";

	private static final String ENTITY_FRAGMENT_PLAIN = """
			#version 120
			uniform sampler2D tex;
			varying vec2 texCoord;
			void main() {
				gl_FragData[0] = texture2D(tex, texCoord);
			}
			""";

	@Test
	void nonGlintEntityReturnsFalseAndKeepsGameTextureMatrix() {
		ProgramTranslator.TranslatedProgram translated = ProgramTranslator.translate(
				stages(ENTITY_VERTEX, ENTITY_FRAGMENT_WITH_GLINT),
				VertexInputs.ENTITY, "gbuffers_entities");
		TranslatedUnit vertex = translated.stages().get(ProgramStage.VERTEX);
		TranslatedUnit fragment = translated.stages().get(ProgramStage.FRAGMENT);

		assertTrue(fragment.text().contains("bool mc_hasGlint() { return false; }"), fragment.text());
		assertTrue(fragment.text().contains("vec3 mc_sampleGlint() { return vec3(0.0); }"),
				fragment.text());
		assertFalse(vertex.text().contains("ofGlintCoord"), vertex.text());
		assertFalse(fragment.text().contains("ofGlintCoord"), fragment.text());
		assertFalse(hasUniform(translated.uniforms(), LegacyGlsl.GLINT_ALPHA));
		assertFalse(hasUniform(translated.samplers(), LegacyGlsl.GLINT_SAMPLER));
		assertTrue(vertex.text().contains("of_GameTextureMatrix"), vertex.text());
	}

	@Test
	void standardInlineGlintUsesUv0AndKeepsPackTextureMatrixIdentity() {
		ProgramTranslator.TranslatedProgram translated = ProgramTranslator.translate(
				stages(ENTITY_VERTEX, ENTITY_FRAGMENT_WITH_GLINT),
				VertexInputs.ENTITY_GLINT, "gbuffers_entities");
		TranslatedUnit vertex = translated.stages().get(ProgramStage.VERTEX);
		TranslatedUnit fragment = translated.stages().get(ProgramStage.FRAGMENT);

		// Pack's gl_TextureMatrix[0] stays identity (of_TextureMatrix[0]), not of_GameTextureMatrix.
		assertTrue(vertex.text().contains("of_TextureMatrix[0]"), vertex.text());
		assertTrue(vertex.text().contains("out vec2 ofGlintCoord;"), vertex.text());
		assertTrue(vertex.text().contains(
				"ofGlintCoord = (of_GameTextureMatrix * vec4(UV0, 0.0, 1.0)).xy;"), vertex.text());
		assertTrue(vertex.text().contains("uniform " + LegacyGlsl.GAME_TRANSFORMS + " {"),
				vertex.text());
		assertTrue(vertex.notes().gameTextureMatrix() > 0);
		assertFalse(vertex.text().contains("in vec2 UV3;"), vertex.text());

		assertTrue(fragment.text().contains("in vec2 ofGlintCoord;"), fragment.text());
		assertTrue(fragment.text().contains("bool mc_hasGlint() { return true; }"), fragment.text());
		assertTrue(fragment.text().contains(
				"vec3 mc_sampleGlint() { return of_GlintAlpha * texture(glintTexture, ofGlintCoord).rgb; }"),
				fragment.text());
		assertTrue(hasUniform(translated.uniforms(), LegacyGlsl.GLINT_ALPHA));
		assertTrue(hasUniform(translated.samplers(), LegacyGlsl.GLINT_SAMPLER));
		assertTrue(translated.sampled().contains(LegacyGlsl.GLINT_SAMPLER));
	}

	@Test
	void specialInlineGlintDeclaresUv3BeforeNormalAndSamplesFromUv3() {
		ProgramTranslator.TranslatedProgram translated = ProgramTranslator.translate(
				stages(ENTITY_VERTEX, ENTITY_FRAGMENT_WITH_GLINT),
				VertexInputs.ENTITY_GLINT_SPECIAL, "gbuffers_entities");
		TranslatedUnit vertex = translated.stages().get(ProgramStage.VERTEX);

		int uv2 = vertex.text().indexOf("in ivec2 UV2;");
		int uv3 = vertex.text().indexOf("in vec2 UV3;");
		int normal = vertex.text().indexOf("in vec4 Normal;");
		int ids = vertex.text().indexOf("in uvec4 " + EntityVertex.IDENTIFIERS + ";");
		assertTrue(uv2 >= 0 && uv3 > uv2 && normal > uv3 && ids > normal, vertex.text());

		assertTrue(vertex.text().contains(
				"ofGlintCoord = (of_GameTextureMatrix * vec4(UV3, 0.0, 1.0)).xy;"), vertex.text());
		assertTrue(vertex.text().contains("of_TextureMatrix[0]"), vertex.text());
	}

	@Test
	void shadowPassOnSpecialInlineGlintDeclaresUv3KeepsIdentityAndDisablesGlint() {
		ProgramTranslator.TranslatedProgram translated = ProgramTranslator.translate(
				stages(ENTITY_VERTEX, ENTITY_FRAGMENT_WITH_GLINT),
				VertexInputs.ENTITY_GLINT_SPECIAL, "shadow_entities");
		TranslatedUnit vertex = translated.stages().get(ProgramStage.VERTEX);
		TranslatedUnit fragment = translated.stages().get(ProgramStage.FRAGMENT);

		assertTrue(vertex.text().contains("in vec2 UV3;"), vertex.text());
		assertTrue(vertex.text().contains("of_TextureMatrix[0]"), vertex.text());
		assertFalse(vertex.text().contains("of_GameTextureMatrix"), vertex.text());
		assertEquals(0, vertex.notes().gameTextureMatrix());
		assertFalse(vertex.text().contains("ofGlintCoord"), vertex.text());
		assertTrue(fragment.text().contains("bool mc_hasGlint() { return false; }"), fragment.text());
		assertTrue(fragment.text().contains("vec3 mc_sampleGlint() { return vec3(0.0); }"),
				fragment.text());
		assertFalse(hasUniform(translated.uniforms(), LegacyGlsl.GLINT_ALPHA));
		assertFalse(hasUniform(translated.samplers(), LegacyGlsl.GLINT_SAMPLER));
	}

	@Test
	void packWithoutInlineGlintCallsEmitsNothingExtra() {
		ProgramTranslator.TranslatedProgram translated = ProgramTranslator.translate(
				stages(ENTITY_VERTEX, ENTITY_FRAGMENT_PLAIN),
				VertexInputs.ENTITY_GLINT, "gbuffers_entities");
		TranslatedUnit vertex = translated.stages().get(ProgramStage.VERTEX);
		TranslatedUnit fragment = translated.stages().get(ProgramStage.FRAGMENT);

		assertFalse(fragment.text().contains("mc_hasGlint"), fragment.text());
		assertFalse(fragment.text().contains("mc_sampleGlint"), fragment.text());
		assertFalse(vertex.text().contains("ofGlintCoord"), vertex.text());
		assertFalse(hasUniform(translated.uniforms(), LegacyGlsl.GLINT_ALPHA));
		assertFalse(hasUniform(translated.samplers(), LegacyGlsl.GLINT_SAMPLER));
		assertTrue(vertex.text().contains("of_TextureMatrix[0]"), vertex.text());
		assertEquals(0, vertex.notes().gameTextureMatrix());
	}

	@Test
	void deadBranchGlintCallsAreIgnored() {
		List<String> lines = ENTITY_FRAGMENT_WITH_GLINT.lines().toList();
		BitSet live = new BitSet(lines.size());
		for (int i = 0; i < lines.size(); i++) {
			String line = lines.get(i);
			if (!line.contains("mc_hasGlint") && !line.contains("mc_sampleGlint")
					&& !line.contains("glint")) {
				live.set(i);
			}
		}

		ExpandedUnit deadFragment = new ExpandedUnit("gbuffers_entities.fsh", lines,
				"#version 120", ExpansionStats.NONE, live, Map.of());
		ProgramTranslator.TranslatedProgram translated = ProgramTranslator.translate(
				Map.of(ProgramStage.VERTEX, unit("gbuffers_entities.vsh", ENTITY_VERTEX),
						ProgramStage.FRAGMENT, deadFragment),
				VertexInputs.ENTITY_GLINT, "gbuffers_entities");

		TranslatedUnit vertex = translated.stages().get(ProgramStage.VERTEX);
		TranslatedUnit fragment = translated.stages().get(ProgramStage.FRAGMENT);
		assertFalse(fragment.text().contains("bool mc_hasGlint()"), fragment.text());
		assertFalse(fragment.text().contains("vec3 mc_sampleGlint()"), fragment.text());
		assertFalse(vertex.text().contains("ofGlintCoord"), vertex.text());
		assertEquals(0, vertex.notes().gameTextureMatrix());
		assertFalse(hasUniform(translated.samplers(), LegacyGlsl.GLINT_SAMPLER));
		assertFalse(hasUniform(translated.uniforms(), LegacyGlsl.GLINT_ALPHA));
	}

	private static Map<ProgramStage, ExpandedUnit> stages(String vertex, String fragment) {
		return Map.of(
				ProgramStage.VERTEX, unit("gbuffers_entities.vsh", vertex),
				ProgramStage.FRAGMENT, unit("gbuffers_entities.fsh", fragment));
	}

	private static ExpandedUnit unit(String entry, String source) {
		List<String> lines = source.lines().toList();
		BitSet live = new BitSet(lines.size());
		live.set(0, lines.size());
		return new ExpandedUnit(entry, lines, "#version 120",
				ExpansionStats.NONE, live, Map.of());
	}

	private static boolean hasUniform(List<TranslatedUnit.Uniform> uniforms, String name) {
		return uniforms.stream().anyMatch(u -> u.name().equals(name));
	}
}
