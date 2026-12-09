package dev.leadlight.render;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.leadlight.pack.model.AlphaTest;
import dev.leadlight.pack.model.RenderStage;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.minecraft.client.renderer.RenderPipelines;
import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * Verifies that entity/moving-block format validation during pack warmup does not depend on
 * {@link EntityMesh#carrying()} already having been settled, while still catching genuine vertex
 * format mismatches.
 */
class EntityWarmupFormatTest {

	@Test
	void carriedBindingExtendsEntityAndMovingBlockWithoutCarrying() {
		assertFalse(EntityMesh.carrying());

		assertSame(DefaultVertexFormat.ENTITY,
				EntityMesh.binding(RenderPipelines.ENTITY_SOLID, DefaultVertexFormat.ENTITY));
		assertSame(EntityMesh.format(),
				EntityMesh.carriedBinding(RenderPipelines.ENTITY_SOLID, DefaultVertexFormat.ENTITY));

		assertSame(DefaultVertexFormat.BLOCK,
				EntityMesh.binding(RenderPipelines.SOLID_BLOCK, DefaultVertexFormat.BLOCK));
		assertSame(EntityMesh.movingBlockFormat(),
				EntityMesh.carriedBinding(RenderPipelines.SOLID_BLOCK, DefaultVertexFormat.BLOCK));
		assertSame(EntityMesh.movingBlockFormat(),
				EntityMesh.carriedBinding(RenderPipelines.CUTOUT_BLOCK, DefaultVertexFormat.BLOCK));
		assertSame(EntityMesh.movingBlockFormat(),
				EntityMesh.carriedBinding(RenderPipelines.TRANSLUCENT_BLOCK, DefaultVertexFormat.BLOCK));

		assertSame(DefaultVertexFormat.BLOCK,
				EntityMesh.carriedBinding(RenderPipelines.CRUMBLING, DefaultVertexFormat.BLOCK));
		assertSame(DefaultVertexFormat.BLOCK,
				EntityMesh.carriedBinding(RenderPipelines.BEACON_BEAM_OPAQUE,
						DefaultVertexFormat.BLOCK));
		assertSame(DefaultVertexFormat.POSITION_TEX,
				EntityMesh.carriedBinding(RenderPipelines.GLINT, DefaultVertexFormat.POSITION_TEX));
		assertSame(EntityMesh.format(),
				EntityMesh.carriedBinding(RenderPipelines.ENTITY_SOLID, EntityMesh.format()));
		assertSame(EntityMesh.movingBlockFormat(),
				EntityMesh.carriedBinding(RenderPipelines.SOLID_BLOCK,
						EntityMesh.movingBlockFormat()));
		assertNull(EntityMesh.carriedBinding(RenderPipelines.ENTITY_SOLID, null));
	}

	@Test
	void decodableAcceptsAllRegisteredElementsBeforeSettle() {
		assertFalse(EntityMesh.carrying());

		List<EntityDraw.Element> elements = EntityDraw.checkedElements();
		assertFalse(elements.isEmpty());
		for (EntityDraw.Element element : elements) {
			assertTrue(EntityDraw.decodable(element),
					"Expected " + element.element() + " (" + element.pipeline().getLocation()
							+ ") to be decodable before EntityMesh.settle()");
		}
	}

	@Test
	void decodableStillRejectsGenuinelyMismatchedPipelineFormat() {
		EntityDraw.Element beam = new EntityDraw.Element(RenderPipelines.BEACON_BEAM_OPAQUE,
				"test_beacon_beam", "gbuffers_beaconbeam", AlphaTest.OFF, RenderStage.NONE,
				false);
		EntityDraw.Element lightning = new EntityDraw.Element(RenderPipelines.LIGHTNING,
				"test_lightning", "gbuffers_entities", AlphaTest.OFF, RenderStage.NONE, false);

		assertFalse(EntityDraw.decodable(beam));
		assertFalse(EntityDraw.decodable(lightning));
	}

	@Test
	void settleIfNoLevelIsSafeWithoutRunningClient() {
		EntityMesh.settleIfNoLevel();
		assertFalse(EntityMesh.carrying());
	}
}
