package dev.leadlight.pack.target;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.leadlight.pack.model.ViewportScale;
import dev.leadlight.pack.option.OptionIndex;
import dev.leadlight.pack.option.SettingSet;
import dev.leadlight.pack.program.ProgramResolver;
import dev.leadlight.pack.program.ProgramSet;
import dev.leadlight.pack.program.TerrainPass;
import dev.leadlight.pack.source.DimensionSet;
import dev.leadlight.pack.source.ShaderPackSource;
import dev.leadlight.pack.source.ShaderProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProgramScalePlanTest {

	@TempDir
	Path pack;

	@Test
	void appliesScaleToFullscreenPassesOnlyAndNotesInvalidLines() throws IOException {
		Path shaders = Files.createDirectories(this.pack.resolve("shaders"));
		Path world0 = Files.createDirectories(shaders.resolve("world0"));
		Path worldNether = Files.createDirectories(shaders.resolve("world-1"));

		String passVertex = "void main() { gl_Position = ftransform(); }\n";
		String compositeFragment = "/* DRAWBUFFERS:0 */\nvoid main() { gl_FragData[0] = vec4(1.0); }\n";
		String finalFragment = "void main() { gl_FragColor = vec4(1.0); }\n";

		for (Path dir : List.of(world0, worldNether)) {
			Files.writeString(dir.resolve("gbuffers_terrain.vsh"), passVertex);
			Files.writeString(dir.resolve("gbuffers_terrain.fsh"), compositeFragment);
			Files.writeString(dir.resolve("composite4.vsh"), passVertex);
			Files.writeString(dir.resolve("composite4.fsh"), compositeFragment);
			Files.writeString(dir.resolve("final.vsh"), passVertex);
			Files.writeString(dir.resolve("final.fsh"), finalFragment);
		}

		Files.write(shaders.resolve("shaders.properties"), List.of(
				"scale.composite4 = 0.4",
				"scale.world0/composite4 = 0.25 0.5 0.25",
				"scale.final = 0.5",
				"scale.gbuffers_terrain = 0.5",
				"scale.composite5 = bogus"));

		try (ShaderPackSource source = ShaderPackSource.open(this.pack)) {
			OptionIndex options = new OptionIndex.Reader().index();
			SettingSet settings = SettingSet.defaults();
			ShaderProperties properties = ShaderProperties.parse(source);
			DimensionSet dimensions = DimensionSet.discover(source);
			ProgramSet programs = ProgramSet.enumerate(source, dimensions);
			ProgramResolver resolver = ProgramResolver.resolve(programs, dimensions,
					properties.switchedOff(Map.of(), options));

			TargetPlan overworld = TargetPlan.build(source, options, settings, properties, "world0");
			ChainPlan overworldChain = ChainPlan.of(overworld, resolver);

			ChainPlan.Pass overworldComposite4 = overworldChain.passes().stream()
					.filter(pass -> pass.program().equals("composite4"))
					.findFirst()
					.orElseThrow();
			assertEquals(new ViewportScale(0.25F, 0.5F, 0.25F), overworldComposite4.viewport());
			assertEquals(ViewportScale.ofFull(), overworldChain.last().orElseThrow().viewport());
			assertEquals(ViewportScale.ofFull(),
					overworldChain.geometry(TerrainPass.SOLID).orElseThrow().viewport());
			assertTrue(overworld.notes().stream().anyMatch(note -> note.contains("scale.composite5=bogus")));

			TargetPlan nether = TargetPlan.build(source, options, settings, properties, "world-1");
			ChainPlan netherChain = ChainPlan.of(nether, resolver);
			ChainPlan.Pass netherComposite4 = netherChain.passes().stream()
					.filter(pass -> pass.program().equals("composite4"))
					.findFirst()
					.orElseThrow();
			assertEquals(new ViewportScale(0.4F, 0.0F, 0.0F), netherComposite4.viewport());
		}
	}
}
