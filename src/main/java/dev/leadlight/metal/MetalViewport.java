package dev.leadlight.metal;

/**
 * Per-pass viewport overrides on Metallum's lazily-opened render encoders.
 * <p>
 * Metallum opens its {@code MTLRenderCommandEncoder} on the pass's first draw rather than when the
 * pass is created, and it reuses that encoder across consecutive passes targeting the same
 * attachments without resetting {@code MTLViewport}. A pass carrying a custom viewport therefore
 * records its rectangle and applies it in {@code bindDrawState} once an encoder exists, while the
 * command encoder remembers that the open native encoder's viewport was moved so a subsequent
 * unscaled pass reusing it restores the full target extent before drawing.
 */
public final class MetalViewport {

	private MetalViewport() {
	}

	/** Added to Metallum's command encoder. */
	public interface Encoder {

		/** Whether the currently open native render encoder carries a non-default viewport. */
		boolean leadlight$viewportModified();

		void leadlight$markViewportModified(boolean modified);
	}

	/** Added to Metallum's render pass. */
	public interface Pass {

		void leadlight$viewportEncoder(Encoder encoder);

		void leadlight$setViewport(int x, int y, int width, int height);
	}
}
