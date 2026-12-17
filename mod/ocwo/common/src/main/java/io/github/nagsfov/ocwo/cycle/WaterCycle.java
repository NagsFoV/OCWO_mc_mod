package io.github.nagsfov.ocwo.cycle;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The water cycle (07-cycle-de-l-eau.md). The <b>original sea level</b> of a dimension, as its generation set it, is
 * the boundary of the cycle: under it, the ground is the water table of its zone (no moisture moves block to block,
 * no source is born of that saturation, the water that soaks in goes to the zone's reserve).
 */
public final class WaterCycle {

	/** Tests only: an area (columns x0..x1, z0..z1, absolute) where the sea level is {@code y}. */
	public record SeaOverride(int x0, int z0, int x1, int z1, int y) {
	}

	/** Tests only: areas with their own sea level (the tests of a batch may run at the same time, side by side). */
	public static final List<SeaOverride> OVERRIDES = new CopyOnWriteArrayList<>();

	private WaterCycle() {
	}

	/** The original sea level of the dimension at this column: the first block above the generated sea (63 in the Overworld). */
	public static int seaLevel(Level level, int x, int z) {
		if (!OVERRIDES.isEmpty()) {
			for (SeaOverride o : OVERRIDES) if (x >= o.x0() && x <= o.x1() && z >= o.z0() && z <= o.z1()) return o.y();
		}
		return level.getSeaLevel();
	}

	public static int seaLevel(Level level, BlockPos pos) {
		return seaLevel(level, pos.getX(), pos.getZ());
	}

	/** Under the original sea level: the water table of the zone (rule 1). */
	public static boolean belowSea(Level level, BlockPos pos) {
		return pos.getY() < seaLevel(level, pos.getX(), pos.getZ());
	}

	/**
	 * Heat of a biome for evaporation: 1 in a temperate biome (base temperature 0.8, with rain or snow), from 0.5 in
	 * cold biomes up to 1.75 in hot ones, doubled where it never rains (3.5 in deserts).
	 */
	public static double heat(net.minecraft.world.level.biome.Biome biome) {
		double t = Math.max(0.5, Math.min(1.75, 0.5 + biome.getBaseTemperature() * 0.625));
		return t * (biome.hasPrecipitation() ? 1.0 : 2.0);
	}
}
