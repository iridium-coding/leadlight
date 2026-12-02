package dev.leadlight.pack.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

class ViewportScaleTest {

	@Test
	void parsesSingleScaleToken() {
		ViewportScale scale = ViewportScale.parse("0.4", Map.of()).orElseThrow();
		assertEquals(0.4F, scale.scale());
		assertEquals(0.0F, scale.x());
		assertEquals(0.0F, scale.y());
		assertFalse(scale.full());
		assertFalse(scale.hasOffset());
		assertEquals("0.400", scale.describe());
	}

	@Test
	void parsesScaleAndOffsets() {
		ViewportScale scale = ViewportScale.parse("0.5 0.25 0.125", Map.of()).orElseThrow();
		assertEquals(0.5F, scale.scale());
		assertEquals(0.25F, scale.x());
		assertEquals(0.125F, scale.y());
		assertFalse(scale.full());
		assertTrue(scale.hasOffset());
		assertEquals("0.500 at (0.250, 0.125)", scale.describe());
	}

	@Test
	void normalisesFullAndNegativeZero() {
		ViewportScale full = ViewportScale.parse("1.0 -0.0 -0.0", Map.of()).orElseThrow();
		assertTrue(full.full());
		assertFalse(full.hasOffset());
		assertEquals(ViewportScale.ofFull(), full);
	}

	@Test
	void substitutesMacroTokensAndChains() {
		Map<String, String> defines = Map.of(
				"BLOOM_SCALE", "BASE_SCALE",
				"BASE_SCALE", "0.4",
				"OFF_X", "0.5",
				"OFF_Y", "0.25",
				"WHOLE_VIEW", "0.25 0.5 0.5");

		assertEquals(new ViewportScale(0.4F, 0.0F, 0.0F),
				ViewportScale.parse("BLOOM_SCALE", defines).orElseThrow());
		assertEquals(new ViewportScale(0.4F, 0.5F, 0.25F),
				ViewportScale.parse("BLOOM_SCALE OFF_X OFF_Y", defines).orElseThrow());
		assertEquals(new ViewportScale(0.25F, 0.5F, 0.5F),
				ViewportScale.parse("WHOLE_VIEW", defines).orElseThrow());
	}

	@Test
	void rejectsMalformedAndNonPositiveValues() {
		assertEquals(Optional.empty(), ViewportScale.parse("", Map.of()));
		assertEquals(Optional.empty(), ViewportScale.parse("0.4 0.1", Map.of()));
		assertEquals(Optional.empty(), ViewportScale.parse("0.4 0.1 0.2 0.3", Map.of()));
		assertEquals(Optional.empty(), ViewportScale.parse("0.4  0.0  0.0", Map.of()));
		assertEquals(Optional.empty(), ViewportScale.parse("0.0", Map.of()));
		assertEquals(Optional.empty(), ViewportScale.parse("-0.4", Map.of()));
		assertEquals(Optional.empty(), ViewportScale.parse("NaN", Map.of()));
		assertEquals(Optional.empty(), ViewportScale.parse("Infinity", Map.of()));
		assertEquals(Optional.empty(), ViewportScale.parse("0.4 NaN 0.0", Map.of()));
		assertEquals(Optional.empty(), ViewportScale.parse("UNRESOLVED", Map.of()));
	}

	@Test
	void computesPixelCoordinatesAgainstTargetDimensions() {
		ViewportScale bloom = ViewportScale.parse("0.4", Map.of()).orElseThrow();
		assertEquals(0, bloom.x(1920));
		assertEquals(0, bloom.y(1080));
		assertEquals(768, bloom.width(1920));
		assertEquals(432, bloom.height(1080));

		// Composes cleanly with a half-resolution target from size.buffer.*.
		TargetSize half = TargetSize.parse("0.5 0.5", Map.of()).orElseThrow();
		int targetW = half.width(2560);
		int targetH = half.height(1440);
		ViewportScale quadrant = ViewportScale.parse("0.5 0.25 0.5", Map.of()).orElseThrow();
		assertEquals(320, quadrant.x(targetW));
		assertEquals(360, quadrant.y(targetH));
		assertEquals(640, quadrant.width(targetW));
		assertEquals(360, quadrant.height(targetH));
	}

	@Test
	void clampsTinyAndExtremeDimensionsForGpuValidation() {
		ViewportScale tiny = ViewportScale.parse("0.1", Map.of()).orElseThrow();
		assertEquals(1, tiny.width(2));
		assertEquals(1, tiny.height(2));

		ViewportScale huge = ViewportScale.parse("100000.0", Map.of()).orElseThrow();
		assertEquals(TargetSize.MAX_DIMENSION, huge.width(1920));
		assertEquals(TargetSize.MAX_DIMENSION, huge.height(1080));
	}
}
