package io.github.nagsfov.ocwo.gametest;

import io.github.nagsfov.ocwo.cycle.SurfaceReservoirs;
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

	/**
	 * Rule 6. A pool of water (put by a player: its bed is not sealed by the generation) behind a gravel wall, an empty
	 * chamber on the other side. The wall saturates and leaks into the chamber; saturated against still water, its
	 * blocks seal themselves (sealing in about 0.005 day here) and let water through like clay: the leak slows down.
	 * Every tick: water + moisture + evaporation constant.
	 */
	@GameTest(environment = "ocwo-gametest:cycle_sealing", maxTicks = 1800, padding = 32)
	public void piercedLakeBankSeals(GameTestHelper h) {
		final int X1 = 10, Y1 = 7, Z1 = 6;
		ServerLevel level = h.getLevel();
		BlockState obs = Blocks.OBSIDIAN.defaultBlockState();
		for (int x = 0; x <= X1; x++)
			for (int z = 0; z <= Z1; z++)
				for (int y = 0; y <= Y1; y++) {
					boolean inside = x >= 1 && x < X1 && z >= 1 && z < Z1 && y >= 1 && y < Y1;
					BlockState s = obs;
					if (inside && x <= 4) s = y <= 5 ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState();
					else if (inside && x == 5) s = y <= 5 ? Blocks.GRAVEL.defaultBlockState() : obs;
					else if (inside) s = Blocks.AIR.defaultBlockState();
					level.setBlock(h.absolutePos(new BlockPos(x, y, z)), s, 2);
				}
		var moisture = CustomFluidTicks.get(level).moisture();
		long[] start = {-1}, early = {0}, late = {0}, sealed0 = {0};
		h.onEachTick(() -> {
			if (start[0] < 0) return;
			long now = WaterCount.units(h, 0, 0, 0, X1, Y1, Z1);
			if (now != start[0]) h.fail("water not conserved (units): " + start[0] + " -> " + now + " at tick " + h.getTick());
		});
		h.runAfterDelay(1, () -> {
			start[0] = WaterCount.units(h, 0, 0, 0, X1, Y1, Z1);
			sealed0[0] = MoistureSimulation.sealedByTicks;
			for (int z = 1; z < Z1; z++)
				for (int y = 1; y <= 5; y++) {
					BlockPos p = h.absolutePos(new BlockPos(5, y, z));
					if (moisture.isSealed(p)) h.fail("a wall block against a pool put by a player is sealed from the start at " + y + " " + z);
				}
		});
		h.runAfterDelay(20, () -> early[0] = chamber(h, X1, Z1));
		h.runAfterDelay(420, () -> early[0] = chamber(h, X1, Z1) - early[0]);
		h.runAfterDelay(1200, () -> late[0] = chamber(h, X1, Z1));
		h.runAfterDelay(1600, () -> {
			late[0] = chamber(h, X1, Z1) - late[0];
			int sealed = 0;
			for (int z = 1; z < Z1; z++)
				for (int y = 1; y <= 5; y++) if (moisture.isSealed(h.absolutePos(new BlockPos(5, y, z)))) sealed++;
			System.out.println("[OCWO-TEST] sealing: " + sealed + " of 25 wall blocks sealed (" + (MoistureSimulation.sealedByTicks - sealed0[0])
					+ " by the random ticks), leak " + early[0] + " levels in 400 ticks at first, " + late[0] + " at the end");
			if (sealed < 8) h.fail("only " + sealed + " of the 25 wall blocks sealed");
			if (early[0] < 10) h.fail("the wall barely leaked at first (" + early[0] + " levels): nothing to compare");
			if (late[0] * 3 > early[0] * 2) h.fail("the leak did not slow down: " + early[0] + " then " + late[0] + " levels in 400 ticks");
			// the flag goes with the block: kept by a change of state, gone when the block is replaced
			BlockPos w = h.absolutePos(new BlockPos(5, 1, 3));
			if (moisture.isSealed(w)) {
				level.setBlock(w, Blocks.GRAVEL.defaultBlockState(), 2);
				if (!moisture.isSealed(w)) h.fail("the flag was lost without a change of block");
				level.setBlock(w, Blocks.SAND.defaultBlockState(), 2);
				if (moisture.isSealed(w)) h.fail("the flag stayed after the block was replaced");
			}
			h.succeed();
		});
	}

	/** Water in the chamber (x 6..9), in levels. */
	private static long chamber(GameTestHelper h, int x1, int z1) {
		long sum = 0;
		for (int x = 6; x < x1; x++)
			for (int z = 1; z < z1; z++)
				for (int y = 1; y <= 6; y++) sum += WaterCount.liquidLevels(h, new BlockPos(x, y, z));
		return sum;
	}

	/**
	 * Rules 6 and 7. A lake of the generation (natural water, written straight into the chunk) in a gravel bed, its top
	 * layer half full, the bed one block higher than the water; the lake is woken (a player is near). Its bed is sealed
	 * by the generation; the bed soaks up the lake slowly and saturates; the top of the bed could only seep back into
	 * the lake, at its own height: no source is born (at least one block lower, never into water already there), and
	 * the moisture transfers die down. Every tick: water + moisture + evaporation constant.
	 */
	@GameTest(environment = "ocwo-gametest:cycle_bank", maxTicks = 4000, padding = 32)
	public void lakeBedRestsWithoutASourceLoop(GameTestHelper h) {
		final int X1 = 10, Y1 = 7, Z1 = 8;
		ServerLevel level = h.getLevel();
		BlockState obs = Blocks.OBSIDIAN.defaultBlockState();
		for (int x = 0; x <= X1; x++)
			for (int z = 0; z <= Z1; z++)
				for (int y = 0; y <= Y1; y++) {
					BlockPos p = h.absolutePos(new BlockPos(x, y, z));
					boolean bed = x >= 1 && x < X1 && z >= 1 && z < Z1 && y >= 1 && y <= 5;
					boolean lake = x >= 2 && x < X1 - 1 && z >= 2 && z < Z1 - 1 && y >= 2 && y <= 5;
					BlockState s = obs;
					if (lake) s = y == 5 ? Blocks.WATER.defaultBlockState().setValue(net.minecraft.world.level.block.LiquidBlock.LEVEL, 4)
							: Blocks.WATER.defaultBlockState();
					else if (bed) s = Blocks.GRAVEL.defaultBlockState();
					else if (x >= 1 && x < X1 && z >= 1 && z < Z1 && y >= 6) s = Blocks.AIR.defaultBlockState();
					level.getChunkAt(p).setBlockState(p, s, 0); // like the generation
				}
		var moisture = CustomFluidTicks.get(level).moisture();
		long[] start = {-1}, seeps0 = {0}, rest = {-1}, first = {0}, last = {0};
		h.onEachTick(() -> {
			if (start[0] < 0) return;
			long now = WaterCount.units(h, 0, 0, 0, X1, Y1, Z1);
			if (now != start[0]) h.fail("water not conserved (units): " + start[0] + " -> " + now + " at tick " + h.getTick());
		});
		h.runAfterDelay(1, () -> {
			// the banks of a lake of the generation are sealed
			if (!moisture.isSealed(h.absolutePos(new BlockPos(1, 3, 4)))) h.fail("the bank of the lake is not sealed by the generation");
			if (!moisture.isSealed(h.absolutePos(new BlockPos(4, 1, 4)))) h.fail("the bed of the lake is not sealed by the generation");
			// a player comes: the lake wakes up, its bed joins the simulation
			for (int x = 1; x < X1; x++)
				for (int z = 1; z < Z1; z++)
					for (int y = 1; y <= 5; y++) {
						BlockPos p = h.absolutePos(new BlockPos(x, y, z));
						io.github.nagsfov.ocwo.fluids.WaterRest.wake(level, p);
						moisture.activate(p);
					}
			start[0] = WaterCount.units(h, 0, 0, 0, X1, Y1, Z1);
			seeps0[0] = MoistureSimulation.sourceSeeps;
			first[0] = WaterCount.transferred(h, 0, 0, 0, X1, Y1, Z1);
		});
		h.runAfterDelay(801, () -> first[0] = WaterCount.transferred(h, 0, 0, 0, X1, Y1, Z1) - first[0]);
		h.runAfterDelay(3000, () -> {
			rest[0] = moistureOf(h, X1, Z1);
			last[0] = WaterCount.transferred(h, 0, 0, 0, X1, Y1, Z1);
		});
		h.runAfterDelay(3800, () -> {
			long seeps = MoistureSimulation.sourceSeeps - seeps0[0];
			long m = moistureOf(h, X1, Z1);
			last[0] = WaterCount.transferred(h, 0, 0, 0, X1, Y1, Z1) - last[0];
			int saturated = 0;
			int cap = io.github.nagsfov.ocwo.moisture.MoistureData.get(Blocks.GRAVEL.defaultBlockState()).capacity();
			for (int z = 1; z < Z1; z++)
				for (int y = 1; y <= 5; y++) if (WaterCount.moisture(h, new BlockPos(1, y, z)) >= cap) saturated++;
			System.out.println("[OCWO-TEST] lake bed: " + seeps + " levels came out of sources, bed moisture " + rest[0] + " -> " + m
					+ " units in the last 800 ticks, " + saturated + " blocks of the west bank saturated, moisture transfers "
					+ first[0] + " units in the first 800 ticks, " + last[0] + " in the last 800");
			if (seeps > 0) h.fail(seeps + " levels came out of sources: the bed seeps back into its lake");
			if (last[0] * 3 > first[0]) h.fail("the bed is not coming to rest: " + first[0] + " units moved in the first 800 ticks, " + last[0] + " in the last 800");
			for (int x = 1; x < X1; x++)
				for (int z = 1; z < Z1; z++)
					if (WaterCount.liquidLevels(h, new BlockPos(x, 6, z)) > 0) h.fail("water above the bed at " + x + " 6 " + z);
			if (saturated == 0) h.fail("the bed never soaked up the lake");
			h.succeed();
		});
	}

	/** Moisture of the gravel bed (x 1..9, y 1..5), in units. */
	private static long moistureOf(GameTestHelper h, int x1, int z1) {
		long sum = 0;
		for (int x = 1; x < x1; x++)
			for (int z = 1; z < z1; z++)
				for (int y = 1; y <= 5; y++) sum += WaterCount.moisture(h, new BlockPos(x, y, z));
		return sum;
	}

	/**
	 * Rule 8. The zone of the build gets 1 000 units of deep reserve; with {@code ocwo:geothermal_rate} 16, every second
	 * 16 of them go up to the clouds of the same zone: after 5 seconds, 80 units went up, reserve + clouds unchanged.
	 */
	@GameTest(environment = "ocwo-gametest:cycle_geothermal", maxTicks = 200, padding = 32)
	public void deepReserveGoesUpToTheClouds(GameTestHelper h) {
		ServerLevel level = h.getLevel();
		var ledger = io.github.nagsfov.ocwo.fluids.WaterReserves.get(level);
		BlockPos at = h.absolutePos(new BlockPos(1, 1, 1));
		long zone = io.github.nagsfov.ocwo.fluids.WaterReserves.zone(at);
		long[] r0 = {0}, c0 = {0};
		h.runAfterDelay(1, () -> {
			ledger.giveUnits(level, at, 1000);
			r0[0] = ledger.reserveOf(zone);
			c0[0] = ledger.cloudsOf(zone);
		});
		h.runAfterDelay(101, () -> { // exactly 100 ticks later: 5 geothermal steps (every 20 ticks)
			long up = r0[0] - ledger.reserveOf(zone), clouds = ledger.cloudsOf(zone) - c0[0];
			System.out.println("[OCWO-TEST] geothermal: " + up + " units went up in 100 ticks, clouds +" + clouds);
			if (up != 80) h.fail("expected 80 units up in 5 seconds, got " + up);
			if (clouds != up) h.fail("the clouds got " + clouds + " units for " + up + " that left the reserve");
			h.succeed();
		});
	}

	// ------------------------------------------------------------------ large reservoirs (rules 2 to 5)

	/** A trough of water 48 x 4 (rel x 1..48, z 1..4) at rel y 2, stone around, the sea level at rel y 3. */
	static void trough(GameTestHelper h, int length) {
		ServerLevel level = h.getLevel();
		for (int x = 0; x <= length + 1; x++)
			for (int z = 0; z <= 5; z++)
				for (int y = 1; y <= 3; y++) {
					boolean inside = x >= 1 && x <= length && z >= 1 && z <= 4 && y >= 2;
					BlockState s = inside ? (y == 2 ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState()) : Blocks.STONE.defaultBlockState();
					level.setBlock(h.absolutePos(new BlockPos(x, y, z)), s, 2);
				}
	}

	/** Chunk range [cx0, cz0, cx1, cz1] of a relative box. */
	static int[] chunks(GameTestHelper h, int x0, int z0, int x1, int z1) {
		BlockPos a = h.absolutePos(new BlockPos(x0, 0, z0)), b = h.absolutePos(new BlockPos(x1, 0, z1));
		return new int[] {Math.min(a.getX(), b.getX()) >> 4, Math.min(a.getZ(), b.getZ()) >> 4, Math.max(a.getX(), b.getX()) >> 4, Math.max(a.getZ(), b.getZ()) >> 4};
	}

	static void rescan(GameTestHelper h, int x0, int z0, int x1, int z1) {
		int[] c = chunks(h, x0, z0, x1, z1);
		SurfaceReservoirs.get(h.getLevel()).rescan(h.getLevel(), c[0], c[1], c[2], c[3]);
	}

	static SurfaceReservoirs.Reservoir res(GameTestHelper h, int x, int y, int z) {
		return SurfaceReservoirs.get(h.getLevel()).reservoirOf(h.absolutePos(new BlockPos(x, y, z)));
	}

	/**
	 * Rule 2. A trough of water across at least 3 chunks: one reservoir, closed (every chunk around is known). Its
	 * middle chunk forgotten (as if never generated): two parts, each open. The chunk known again: one closed
	 * reservoir. A stone dam across it: two closed reservoirs; the dam taken away: one again.
	 */
	@GameTest(environment = "ocwo-gametest:cycle_index", maxTicks = 40, padding = 32)
	public void reservoirIndexFollowsTheWater(GameTestHelper h) {
		final int L = 48;
		ServerLevel level = h.getLevel();
		var sea = seaAt(h, 3, L + 1, 5);
		trough(h, L);
		h.runAfterDelay(5, () -> {
			try {
				var index = SurfaceReservoirs.get(level);
				rescan(h, 0, 0, L + 1, 5);
				var a = res(h, 1, 2, 1);
				if (a == null || a != res(h, L, 2, 4)) throw new IllegalStateException("the trough is not one reservoir: " + a + " / " + res(h, L, 2, 4));
				if (a.surface() != L * 4 || !a.closed()) throw new IllegalStateException("surface " + a.surface() + " (expected " + L * 4 + "), closed " + a.closed());
				// the middle chunk is forgotten
				int[] mid = chunks(h, L / 2, 0, L / 2, 5);
				index.forget(level, mid[0], mid[1], mid[2], mid[3]);
				var p = res(h, 1, 2, 1);
				var q = res(h, L, 2, 4);
				if (p == null || q == null || p == q) throw new IllegalStateException("a forgotten middle chunk should split the trough: " + p + " / " + q);
				if (p.closed() || q.closed()) throw new IllegalStateException("parts touching a chunk not known should be open");
				// known again: one closed reservoir
				rescan(h, L / 2, 0, L / 2, 5);
				var r = res(h, 1, 2, 1);
				if (r == null || r != res(h, L, 2, 4) || r.surface() != L * 4 || !r.closed()) throw new IllegalStateException("the trough did not join again: " + r);
				// a dam
				for (int z = 1; z <= 4; z++) level.setBlock(h.absolutePos(new BlockPos(L / 2, 2, z)), Blocks.STONE.defaultBlockState(), 2);
				rescan(h, 0, 0, L + 1, 5);
				var d1 = res(h, 1, 2, 1);
				var d2 = res(h, L, 2, 4);
				if (d1 == null || d2 == null || d1 == d2) throw new IllegalStateException("a dam should cut the trough in two");
				if (d1.surface() + d2.surface() != (L - 1) * 4 || !d1.closed() || !d2.closed()) throw new IllegalStateException("parts " + d1.surface() + " + " + d2.surface());
				for (int z = 1; z <= 4; z++) level.setBlock(h.absolutePos(new BlockPos(L / 2, 2, z)), Blocks.WATER.defaultBlockState(), 2);
				rescan(h, 0, 0, L + 1, 5);
				var m = res(h, 1, 2, 1);
				if (m == null || m != res(h, L, 2, 4) || m.surface() != L * 4) throw new IllegalStateException("the dam taken away should join the trough again");
				System.out.println("[OCWO-TEST] reservoir index: " + index.reservoirCount() + " reservoirs, " + index.summaryCount() + " chunks with surface water");
			} catch (IllegalStateException e) {
				clearTrough(h, L, sea);
				h.fail(e.getMessage());
				return;
			}
			clearTrough(h, L, sea);
			h.succeed();
		});
	}

	/** The trough emptied (no water left in the index for the next tests) and the sea level given back. */
	static void clearTrough(GameTestHelper h, int length, WaterCycle.SeaOverride sea) {
		ServerLevel level = h.getLevel();
		io.github.nagsfov.ocwo.fluids.WaterRest.suppress(true);
		try {
			for (int x = 0; x <= length + 1; x++)
				for (int z = 0; z <= 5; z++)
					for (int y = 0; y <= 12; y++) level.setBlock(h.absolutePos(new BlockPos(x, y, z)), Blocks.AIR.defaultBlockState(), 2);
		} finally {
			io.github.nagsfov.ocwo.fluids.WaterRest.suppress(false);
		}
		rescan(h, 0, 0, length + 1, 5);
		WaterCycle.OVERRIDES.remove(sea);
	}
}
