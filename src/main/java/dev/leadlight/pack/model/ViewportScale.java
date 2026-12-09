package dev.leadlight.pack.model;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * What {@code scale.<program>} asks a full screen pass's viewport to be, as a fraction of the
 * target it draws into rather than a change to the target's own allocation.
 * <p>
 * The grammar is Iris's ({@code shaderpack/properties/ShaderProperties.java:246-265}): either one
 * number ({@code scale}), placing the viewport at the origin, or three ({@code scale xOffset
 * yOffset}), shifting it across the target. Tokens may name pack settings or file-local
 * {@code #define} macros, substituted before parsing just as {@link TargetSize} does because Iris
 * runs its preprocessor over {@code shaders.properties} before reading the key.
 * <p>
 * Unlike {@link TargetSize}, this leaves every colour attachment at its allocated resolution and
 * scales only the rasterisation viewport of the one program that asks for it. Complementary writes
 * {@code scale.composite4 = 0.4} when motion blur is off so its bloom tiles rasterise only the
 * corner of {@code colortex14} that {@code composite5} later reads, cutting fragment work on that
 * pass by a factor of six and a quarter.
 *
 * @see <a href="https://github.com/IrisShaders/Iris">Iris, LGPL-3.0</a>
 */
public record ViewportScale(float scale, float x, float y) {

	/** How far a setting may point at another setting before the chain is called a loop. */
	private static final int MAX_SUBSTITUTIONS = 8;

	private static final ViewportScale FULL = new ViewportScale(1.0F, 0.0F, 0.0F);

	public ViewportScale {
		// Normalise negative zero so full(), hasOffset() and equality agree on -0.0.
		x = x == 0.0F ? 0.0F : x;
		y = y == 0.0F ? 0.0F : y;
	}

	public static ViewportScale ofFull() {
		return FULL;
	}

	/**
	 * Reads a {@code scale.<program>} value, either {@code <scale>} or
	 * {@code <scale> <xOffset> <yOffset>}, after substituting any macro names against {@code defines}.
	 *
	 * @return empty when the value does not carry one or three finite numbers with a positive scale
	 */
	public static Optional<ViewportScale> parse(String value, Map<String, String> defines) {
		String trimmed = value.trim();
		if (trimmed.isEmpty()) {
			return Optional.empty();
		}

		// One space, as Iris splits scale.<program> and TargetSize splits size.buffer.<target>.
		String[] parts = trimmed.split(" ", -1);
		if (parts.length == 1) {
			String expanded = substitute(parts[0], defines);
			if (expanded.indexOf(' ') >= 0) {
				parts = expanded.split(" ", -1);
			} else {
				parts = new String[] { expanded };
			}
		}

		if (parts.length != 1 && parts.length != 3) {
			return Optional.empty();
		}

		try {
			float scale = Float.parseFloat(substitute(parts[0], defines));
			float offsetX = parts.length == 3 ? Float.parseFloat(substitute(parts[1], defines)) : 0.0F;
			float offsetY = parts.length == 3 ? Float.parseFloat(substitute(parts[2], defines)) : 0.0F;
			if (!Float.isFinite(scale) || scale <= 0.0F
					|| !Float.isFinite(offsetX) || !Float.isFinite(offsetY)) {
				return Optional.empty();
			}

			return Optional.of(new ViewportScale(scale, offsetX, offsetY));
		} catch (NumberFormatException e) {
			return Optional.empty();
		}
	}

	public boolean full() {
		return this.scale == 1.0F && this.x == 0.0F && this.y == 0.0F;
	}

	public boolean hasOffset() {
		return this.x != 0.0F || this.y != 0.0F;
	}

	public int x(int targetWidth) {
		return Math.clamp((long) (targetWidth * this.x), -TargetSize.MAX_DIMENSION,
				TargetSize.MAX_DIMENSION);
	}

	public int y(int targetHeight) {
		return Math.clamp((long) (targetHeight * this.y), -TargetSize.MAX_DIMENSION,
				TargetSize.MAX_DIMENSION);
	}

	/**
	 * Never zero: both Vulkan ({@code VUID-VkViewport-width-01770}) and Metal reject a zero-sized
	 * viewport, and a tiny window multiplied by a fractional scale can otherwise truncate to nought.
	 */
	public int width(int targetWidth) {
		return Math.clamp((long) (targetWidth * this.scale), 1, TargetSize.MAX_DIMENSION);
	}

	public int height(int targetHeight) {
		return Math.clamp((long) (targetHeight * this.scale), 1, TargetSize.MAX_DIMENSION);
	}

	public String describe() {
		return hasOffset()
				? String.format(Locale.ROOT, "%.3f at (%.3f, %.3f)", this.scale, this.x, this.y)
				: String.format(Locale.ROOT, "%.3f", this.scale);
	}

	private static String substitute(String token, Map<String, String> defines) {
		String current = token.trim();
		for (int step = 0; step < MAX_SUBSTITUTIONS; step++) {
			String next = defines.get(current);
			if (next == null) {
				return current;
			}

			current = next.trim();
		}

		return current;
	}
}
