package io.github.nagsfov.ocwo.gametest;

import io.github.nagsfov.ocwo.cycle.WaterCycle;
import io.github.nagsfov.ocwo.fluids.CustomFluidTicks;
import io.github.nagsfov.ocwo.moisture.MoistureSimulation;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The water cycle (07-cycle-de-l-eau.md). Each test runs alone in its batch (own environment): it moves the sea level
 * into its build ({@link WaterCycle#OVERRIDES}) and uses the ledger of its zones.
 */
public class CheckWaterCycleGameTests {

	/** The sea level at a relative height of the build, around it (removed at the end of the test). */
	static WaterCycle.SeaOverride seaAt(GameTestHelper h, int relY, int x1, int z1) {
		BlockPos a = h.absolutePos(new BlockPos(-4, 0, -4)), b = h.absolutePos(new BlockPos(x1 + 4, 0, z1 + 4));
		var o = new WaterCycle.SeaOverride(Math.min(a.getX(), b.getX()), Math.min(a.getZ(), b.getZ()), Math.max(a.getX(), b.getX()),
				Math.max(a.getZ(), b.getZ()), h.absolutePos(BlockPos.ZERO).getY() + relY);
		WaterCycle.OVERRIDES.add(o);
		return o;
	}

	/**
	 * Rule 1. Moss (soil that never turns into mud) from y 1 to 9 in an obsidian box, the sea level at y 6, a tunnel dug at y 5 (just under the sea
	 * level, right under the moss above it) and 2 layers of water on top. The water soaks into the moss above the sea
	 * level, which saturates and drains into the water table (the zones' reserves); no water ever comes out into the
	 * tunnel, the moss under the sea level keeps its moisture. Every tick: water + moisture + reserves + clouds constant.
	 */
	@GameTest(environment = "ocwo-gametest:cycle_table", maxTicks = 900, padding = 32)
	public void tunnelUnderTheSeaStaysDry(GameTestHelper h) {
		final int X1 = 10, Y1 = 12, Z1 = 6;
		ServerLevel level = h.getLevel();
		var sea = seaAt(h, 6, X1, Z1);
		BlockState obs = Blocks.OBSIDIAN.defaultBlockState(), dirt = Blocks.MOSS_BLOCK.defaultBlockState();
		for (int x = 0; x <= X1; x++)
			for (int z = 0; z <= Z1; z++)
				for (int y = 0; y <= Y1; y++) {
					boolean inside = x >= 1 && x < X1 && z >= 1 && z < Z1 && y >= 1;
					BlockState s = obs;
					if (inside && y <= 9) s = dirt;
					else if (inside && y <= 11) s = Blocks.WATER.defaultBlockState();
					else if (inside) s = Blocks.AIR.defaultBlockState();
					if (inside && y == 5 && z == 3) s = Blocks.AIR.defaultBlockState(); // the tunnel
					level.setBlock(h.absolutePos(new BlockPos(x, y, z)), s, 2);
				}
		var moisture = CustomFluidTicks.get(level).moisture();
		for (int x = 1; x < X1; x++)
			for (int z = 1; z < Z1; z++)
				for (int y = 1; y <= 9; y++) {
					// generation moisture: saturated under the sea level, dry above it (desert)
					BlockPos p = h.absolutePos(new BlockPos(x, y, z));
					if (level.getBlockState(p).is(Blocks.MOSS_BLOCK)) moisture.setUnits(p, moisture.equilibrium(p, dirt));
				}
		long[] start = {-1}, infiltrated0 = {0};
		h.onEachTick(() -> {
			if (start[0] < 0) return;
			long now = WaterCount.blockUnits(h, 0, 0, 0, X1, Y1, Z1) + WaterCount.ledger(h, 0, 0, X1, Z1);
			if (now != start[0]) {
				WaterCycle.OVERRIDES.remove(sea);
				h.fail("water not conserved (units): " + start[0] + " -> " + now + " at tick " + h.getTick());
			}
			for (int x = 1; x < X1; x++)
				if (WaterCount.liquidLevels(h, new BlockPos(x, 5, 3)) > 0) {
					WaterCycle.OVERRIDES.remove(sea);
					h.fail("water came out into the tunnel under the sea level at x " + x + ", tick " + h.getTick());
				}
		});
		h.runAfterDelay(2, () -> {
			start[0] = WaterCount.blockUnits(h, 0, 0, 0, X1, Y1, Z1) + WaterCount.ledger(h, 0, 0, X1, Z1);
			infiltrated0[0] = MoistureSimulation.infiltrated;
		});
		h.runAfterDelay(800, () -> {
			long soaked = MoistureSimulation.infiltrated - infiltrated0[0];
			int cap = io.github.nagsfov.ocwo.moisture.MoistureData.get(Blocks.MOSS_BLOCK.defaultBlockState()).capacity();
			int unsaturated = 0, wetAbove = 0;
			for (int x = 1; x < X1; x++)
				for (int z = 1; z < Z1; z++)
					for (int y = 1; y <= 9; y++) {
						if (y == 5 && z == 3) continue;
						int u = WaterCount.moisture(h, new BlockPos(x, y, z));
						if (y < 6 && u != cap) unsaturated++;
						if (y >= 6 && u * 2 >= cap) wetAbove++;
					}
			System.out.println("[OCWO-TEST] water table: " + soaked + " units soaked into the water table, " + wetAbove
					+ " wet blocks above the sea level, " + unsaturated + " blocks under it not saturated");
			WaterCycle.OVERRIDES.remove(sea);
			if (soaked <= 0) h.fail("no water soaked into the water table");
			if (wetAbove == 0) h.fail("the water never soaked into the moss above the sea level");
			if (unsaturated > 0) h.fail(unsaturated + " blocks under the sea level changed their moisture");
			h.succeed();
		});
	}
}
