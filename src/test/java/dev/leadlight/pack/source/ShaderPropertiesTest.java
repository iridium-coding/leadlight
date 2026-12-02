package dev.leadlight.pack.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.leadlight.pack.model.ViewportScale;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Holds {@code dhClouds} to Iris's own vocabulary for it, which is not the {@code clouds} line's:
 * {@code off}, or {@code on} and {@code fancy} for the same thing
 * ({@code shaderpack/properties/ShaderProperties.java:170-178}). Read as {@code clouds} is read,
 * {@code on} named nothing, and a pack writing {@code dhClouds=on} beside {@code clouds=off} lost
 * Distant Horizons' clouds to the rule that follows {@code clouds} where {@code dhClouds} is silent.
 */
class ShaderPropertiesTest {

	@TempDir
	Path pack;

	@Test
	void readsOnAsFancy() throws IOException {
		assertEquals(ShaderProperties.CloudSetting.FANCY, dhClouds("clouds = off", "dhClouds = on"));
	}

	@Test
	void readsFancyAsFancy() throws IOException {
		assertEquals(ShaderProperties.CloudSetting.FANCY, dhClouds("dhClouds=fancy"));
	}

	@Test
	void readsOff() throws IOException {
		assertEquals(ShaderProperties.CloudSetting.OFF, dhClouds("dhClouds = off"));
	}

	@Test
	void leavesAWordOfTheCloudsLineUnread() throws IOException {
		assertEquals(ShaderProperties.CloudSetting.DEFAULT, dhClouds("dhClouds = fast"));
	}

	@Test
	void leavesAMissingLineUnread() throws IOException {
		assertEquals(ShaderProperties.CloudSetting.DEFAULT, dhClouds("clouds = off"));
	}

	@Test
	void readsConditionalViewportScaleAndConsumesPrefix() throws IOException {
		ShaderProperties properties = parse(
				"#if MOTION_BLUR_EFFECT != 1",
				"    scale.composite4 = 0.4",
				"#endif");

		assertFalse(properties.ignoredPrefixes().containsKey("scale"));

		Map<String, ShaderProperties.ScaleDirective> withoutBlur =
				properties.viewportScales(Map.of("MOTION_BLUR_EFFECT", "0"));
		assertEquals(Optional.of(new ViewportScale(0.4F, 0.0F, 0.0F)),
				withoutBlur.get("composite4").parsed());

		Map<String, ShaderProperties.ScaleDirective> withBlur =
				properties.viewportScales(Map.of("MOTION_BLUR_EFFECT", "1"));
		assertTrue(withBlur.isEmpty());
	}

	@Test
	void expandsLocalDefinesAndKeepsLastLiveScaleLine() throws IOException {
		ShaderProperties properties = parse(
				"#define BLOOM_SCALE 0.5",
				"scale.composite4 = BLOOM_SCALE 0.25 0.25",
				"#undef BLOOM_SCALE",
				"#define BLOOM_SCALE 0.4",
				"scale.composite1 = BLOOM_SCALE",
				"scale.composite2 = 0.5",
				"scale.composite2 = invalid");

		Map<String, ShaderProperties.ScaleDirective> scales = properties.viewportScales(Map.of());
		assertEquals(Optional.of(new ViewportScale(0.5F, 0.25F, 0.25F)),
				scales.get("composite4").parsed());
		assertEquals(Optional.of(new ViewportScale(0.4F, 0.0F, 0.0F)),
				scales.get("composite1").parsed());
		assertEquals(Optional.empty(), scales.get("composite2").parsed());
		assertEquals("invalid", scales.get("composite2").raw());
	}

	private ShaderProperties.CloudSetting dhClouds(String... lines) throws IOException {
		return parse(lines).dhClouds(Map.of());
	}

	private ShaderProperties parse(String... lines) throws IOException {
		Path shaders = Files.createDirectories(this.pack.resolve("shaders"));
		Files.write(shaders.resolve("shaders.properties"), List.of(lines));
		try (ShaderPackSource source = ShaderPackSource.open(this.pack)) {
			return ShaderProperties.parse(source);
		}
	}
}
