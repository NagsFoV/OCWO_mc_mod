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
		BlockPos a = h.absolutePos(new BlockPos(x0, 0, z0)), b = h.absolutePos(new BlockPos(x1, 0, z1));
		SurfaceReservoirs.get(h.getLevel()).rescanBlocks(h.getLevel(), Math.min(a.getX(), b.getX()), Math.min(a.getZ(), b.getZ()),
				Math.max(a.getX(), b.getX()), Math.max(a.getZ(), b.getZ()));
	}

	static SurfaceReservoirs.Reservoir res(GameTestHelper h, int x, int y, int z) {
		return SurfaceReservoirs.get(h.getLevel()).reservoirOf(h.absolutePos(new BlockPos(x, y, z)));
	}

	/**
	 * Rule 2. A trough of water across at least 3 chunks: one reservoir, closed (every chunk around is known). Its
	 * middle chunk forgotten (as if never generated): two parts, each open. The chunk known again: one closed
	 * reservoir. A stone dam across it: two closed reservoirs; the dam taken away: one again.
	 */
	@GameTest(environment = "ocwo-gametest:cycle_index", maxTicks = 40, padding = 128)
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
				rescan(h, 0, 0, L + 1, 5); // the middle chunk is known again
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

	// ------------------------------------------------------------------ rules 3 and 4: the stock

	/** The reservoirs of the columns of a relative box, by their generation surface yLayer (distinct, in order). */
	static java.util.List<SurfaceReservoirs.Reservoir> reservoirs(GameTestHelper h, int x0, int z0, int x1, int z1, int yLayer) {
		var index = SurfaceReservoirs.get(h.getLevel());
		java.util.List<SurfaceReservoirs.Reservoir> out = new java.util.ArrayList<>();
		for (int x = x0; x <= x1; x++)
			for (int z = z0; z <= z1; z++) {
				BlockPos p = h.absolutePos(new BlockPos(x, yLayer, z));
				var r = index.reservoirAt(p.getX(), p.getY(), p.getZ());
				if (r != null && !out.contains(r)) out.add(r);
			}
		return out;
	}

	/** Reserves + clouds of every zone of the chunks of a relative box (the clouds get water at chunk centres). */
	static long zonesOf(GameTestHelper h, int x0, int z0, int x1, int z1) {
		var r = io.github.nagsfov.ocwo.fluids.WaterReserves.get(h.getLevel());
		int[] c = chunks(h, x0 - 3, z0 - 3, x1 + 3, z1 + 3);
		java.util.Set<Long> zones = new java.util.LinkedHashSet<>();
		for (int cx = c[0]; cx <= c[2]; cx++)
			for (int cz = c[1]; cz <= c[3]; cz++) zones.add(io.github.nagsfov.ocwo.fluids.WaterReserves.zone(new BlockPos((cx << 4) + 8, 0, (cz << 4) + 8)));
		long sum = 0;
		for (long z : zones) sum += r.reserveOf(z) + r.cloudsOf(z);
		return sum;
	}

	static String lastDetail = "";

	/** Water of a relative box: blocks + moisture, zones, stocks of the reservoirs of its layer yLayer. */
	static long total(GameTestHelper h, int x1, int y1, int z1, int yLayer, long[] lastStock) {
		return total(h, 0, x1, y1, z1, yLayer, lastStock);
	}

	static long total(GameTestHelper h, int x0, int x1, int y1, int z1, int yLayer, long[] lastStock) {
		long stock = 0;
		for (var r : reservoirs(h, x0, 0, x1, z1, yLayer)) stock += r.stock();
		lastStock[0] = stock;
		long blocks = WaterCount.blockUnits(h, x0, 0, 0, x1, y1, z1), zones = zonesOf(h, x0, 0, x1, z1);
		lastDetail = "blocks " + blocks + ", zones " + zones + ", stock " + stock;
		return blocks + zones + stock;
	}

	/**
	 * Rule 3. A closed trough of sea water (48 x 4, sea level) gets eight levels of surplus over its whole surface: it
	 * goes up a whole block at once, every column. A notch in its wall one block up lets the water spill into a basin
	 * for real; what leaves is a debt of the stock. Every tick: blocks + zones + stock constant.
	 */
	@GameTest(environment = "ocwo-gametest:cycle_index", maxTicks = 400, padding = 128)
	public void closedSeaOverflows(GameTestHelper h) {
		final int L = 48, X0 = -6, X1 = L + 1, Y1 = 4, Z1 = 5;
		ServerLevel level = h.getLevel();
		var sea = seaAt(h, 3, X1, Z1);
		trough(h, L);
		// the basin before the first wall (near the test: its chunks tick), and a notch at y 3 in that wall
		for (int x = X0; x <= -1; x++)
			for (int z = 0; z <= Z1; z++)
				for (int y = 1; y <= 4; y++) {
					boolean inside = x > X0 && z >= 1 && z <= 4 && y >= 2;
					level.setBlock(h.absolutePos(new BlockPos(x, y, z)), inside ? Blocks.AIR.defaultBlockState() : Blocks.STONE.defaultBlockState(), 2);
				}
		level.setBlock(h.absolutePos(new BlockPos(0, 3, 2)), Blocks.AIR.defaultBlockState(), 2);
		long[] start = {-1}, stock = {0};
		int[] maxLv = {0};
		h.onEachTick(() -> {
			if (start[0] < 0) return;
			long now = total(h, X0, X1, Y1, Z1, 2, stock);
			if (now != start[0]) {
				long was = start[0];
				start[0] = -1;
				clearBox(h, X0, X1, Y1, Z1, sea);
				h.fail("water not conserved (units): " + was + " -> " + now + " (" + lastDetail + ") at tick " + h.getTick());
			}
			var r = res(h, 1, 2, 1);
			if (r != null) maxLv[0] = Math.max(maxLv[0], r.levelOffset());
		});
		h.runAfterDelay(5, () -> {
			rescan(h, 0, 0, X1, Z1);
			var r = res(h, 1, 2, 1);
			if (r == null || !r.closed() || r.surface() != L * 4) {
				start[0] = -1;
				clearBox(h, X0, X1, Y1, Z1, sea);
				h.fail("the trough is not one closed reservoir: " + r);
				return;
			}
			SurfaceReservoirs.get(level).addStock(level, h.absolutePos(new BlockPos(1, 2, 1)), 8L * L * 4 * SurfaceReservoirs.U);
			start[0] = total(h, X0, X1, Y1, Z1, 2, stock);
		});
		h.runAfterDelay(7, () -> {
			int raised = 0;
			for (int x = 1; x <= L; x++)
				for (int z = 1; z <= 4; z++) if (WaterCount.liquidLevels(h, new BlockPos(x, 3, z)) > 0) raised++;
			if (raised < L * 4 - 8) {
				start[0] = -1;
				clearBox(h, X0, X1, Y1, Z1, sea);
				h.fail("the surplus did not raise the whole trough: " + raised + " columns of " + L * 4 + " got water at y 3");
			}
		});
		h.runAfterDelay(380, () -> {
			int basin = 0;
			for (int x = X0 + 1; x <= -1; x++)
				for (int z = 1; z <= 4; z++)
					for (int y = 2; y <= 3; y++) basin += WaterCount.liquidLevels(h, new BlockPos(x, y, z));
			var r = res(h, 1, 2, 1);
			System.out.println("[OCWO-TEST] closed sea overflow: went up " + maxLv[0] + " levels, " + basin + " levels spilled into the basin, now level "
					+ (r == null ? "?" : r.levelOffset()) + ", stock " + stock[0]);
			start[0] = -1;
			clearBox(h, X0, X1, Y1, Z1, sea);
			if (maxLv[0] != 8) h.fail("the closed sea went up " + maxLv[0] + " levels instead of 8 (a whole block)");
			if (basin <= 0) h.fail("no water spilled over the notch");
			h.succeed();
		});
	}

	/** Empties a relative box (no water left in the index for the next tests) and gives the sea level back. */
	static void clearBox(GameTestHelper h, int x1, int y1, int z1, WaterCycle.SeaOverride sea) {
		clearBox(h, 0, x1, y1, z1, sea);
	}

	static void clearBox(GameTestHelper h, int x0, int x1, int y1, int z1, WaterCycle.SeaOverride sea) {
		ServerLevel level = h.getLevel();
		io.github.nagsfov.ocwo.fluids.WaterRest.suppress(true);
		try {
			for (int x = x0; x <= x1; x++)
				for (int z = 0; z <= z1; z++)
					for (int y = 0; y <= y1 + 2; y++) level.setBlock(h.absolutePos(new BlockPos(x, y, z)), Blocks.AIR.defaultBlockState(), 2);
		} finally {
			io.github.nagsfov.ocwo.fluids.WaterRest.suppress(false);
		}
		rescan(h, x0, 0, x1, z1);
		WaterCycle.OVERRIDES.remove(sea);
	}

	/**
	 * A lake (48 x 4, two blocks deep at y 5 and 6, above the sea level) on a stone floor at y 4, over a cave: the
	 * whole cave (y 1 to 3) when {@code bigCave}, else one room of 8 x 4 at y 3.
	 */
	static void lakeOverCave(GameTestHelper h, int L, boolean bigCave) {
		ServerLevel level = h.getLevel();
		for (int x = 0; x <= L + 1; x++)
			for (int z = 0; z <= 5; z++)
				for (int y = 0; y <= 7; y++) {
					boolean inside = x >= 1 && x <= L && z >= 1 && z <= 4;
					BlockState s = Blocks.STONE.defaultBlockState();
					if (inside && (y == 5 || y == 6)) s = Blocks.WATER.defaultBlockState();
					else if (inside && y == 7) s = Blocks.AIR.defaultBlockState();
					else if (inside && y >= 1 && y <= 3 && (bigCave || (y == 3 && x >= 20 && x <= 27))) s = Blocks.AIR.defaultBlockState();
					level.setBlock(h.absolutePos(new BlockPos(x, y, z)), s, 2);
				}
	}

	/**
	 * Rule 3, no endless source. A closed lake pierced toward a cave under it: the water really goes down into the
	 * cave, the lake goes down level by level, then a whole block, then runs dry; its columns leave it; the water is
	 * all in the cave (what the last debt took comes out of the zone's ground water). Every tick: blocks + zones +
	 * stock constant.
	 */
	@GameTest(environment = "ocwo-gametest:cycle_index", maxTicks = 3000, padding = 128)
	public void piercedClosedLakeEmpties(GameTestHelper h) {
		final int L = 48, X1 = L + 1, Y1 = 7, Z1 = 5;
		ServerLevel level = h.getLevel();
		var sea = seaAt(h, 0, X1, Z1);
		lakeOverCave(h, L, true);
		long[] start = {-1}, stock = {0}, startLake = {0};
		h.onEachTick(() -> {
			if (start[0] < 0) return;
			long now = total(h, X1, Y1, Z1, 6, stock);
			if (now != start[0]) {
				long was = start[0];
				start[0] = -1;
				clearBox(h, X1, Y1, Z1, sea);
				h.fail("water not conserved (units): " + was + " -> " + now + " (" + lastDetail + ") at tick " + h.getTick());
				return;
			}
			if (h.getTick() < 40 || h.getTick() % 20 != 0) return;
			int lake = 0;
			for (int x = 1; x <= L; x++)
				for (int z = 1; z <= 4; z++)
					for (int y = 5; y <= 6; y++) lake += WaterCount.liquidLevels(h, new BlockPos(x, y, z));
			if (lake > 0) return;
			int cave = 0;
			for (int x = 1; x <= L; x++)
				for (int z = 1; z <= 4; z++)
					for (int y = 1; y <= 4; y++) cave += WaterCount.liquidLevels(h, new BlockPos(x, y, z));
			System.out.println("[OCWO-TEST] pierced lake: empty at tick " + h.getTick() + ", " + cave + " levels in the cave for " + startLake[0]
					+ " in the lake, " + reservoirs(h, 1, 1, L, 4, 6).size() + " reservoirs left");
			start[0] = -1;
			clearBox(h, X1, Y1, Z1, sea);
			if (cave < startLake[0]) h.fail("the cave got " + cave + " levels, the lake had " + startLake[0]);
			if (cave > startLake[0] + L * 4) h.fail("the cave got " + cave + " levels, more than the lake (" + startLake[0] + ") and one level of debt");
			h.succeed();
		});
		h.runAfterDelay(5, () -> {
			rescan(h, 0, 0, X1, Z1);
			var r = res(h, 1, 6, 1);
			if (r == null || !r.closed() || r.surface() != L * 4) {
				start[0] = -1;
				clearBox(h, X1, Y1, Z1, sea);
				h.fail("the lake is not one closed reservoir: " + r);
				return;
			}
			startLake[0] = L * 4 * 16;
			start[0] = total(h, X1, Y1, Z1, 6, stock);
			level.setBlock(h.absolutePos(new BlockPos(24, 4, 2)), Blocks.AIR.defaultBlockState(), 3); // the hole
		});
		h.runAfterDelay(2990, () -> {
			int lake = 0;
			for (int x = 1; x <= L; x++)
				for (int z = 1; z <= 4; z++)
					for (int y = 5; y <= 6; y++) lake += WaterCount.liquidLevels(h, new BlockPos(x, y, z));
			var r = res(h, 1, 6, 1);
			start[0] = -1;
			clearBox(h, X1, Y1, Z1, sea);
			h.fail("the pierced lake did not empty: " + lake + " levels left, level " + (r == null ? "?" : r.levelOffset()));
		});
	}

	/**
	 * Rule 3. The same lake over a small room: the room fills up (32 blocks), the lake pays it by going down one
	 * level over its whole surface (192 blocks), the rest stays a debt of less than one level.
	 */
	@GameTest(environment = "ocwo-gametest:cycle_index", maxTicks = 1200, padding = 128)
	public void piercedClosedLakeGoesDownOneLevel(GameTestHelper h) {
		final int L = 48, X1 = L + 1, Y1 = 7, Z1 = 5;
		ServerLevel level = h.getLevel();
		var sea = seaAt(h, 0, X1, Z1);
		lakeOverCave(h, L, false);
		long[] start = {-1}, stock = {0};
		h.onEachTick(() -> {
			if (start[0] < 0) return;
			long now = total(h, X1, Y1, Z1, 6, stock);
			if (now != start[0]) {
				long was = start[0];
				start[0] = -1;
				clearBox(h, X1, Y1, Z1, sea);
				h.fail("water not conserved (units): " + was + " -> " + now + " (" + lastDetail + ") at tick " + h.getTick());
			}
		});
		h.runAfterDelay(5, () -> {
			rescan(h, 0, 0, X1, Z1);
			start[0] = total(h, X1, Y1, Z1, 6, stock);
			level.setBlock(h.absolutePos(new BlockPos(24, 4, 2)), Blocks.AIR.defaultBlockState(), 3);
		});
		h.runAfterDelay(1100, () -> {
			int room = 0, top = 0;
			for (int x = 20; x <= 27; x++)
				for (int z = 1; z <= 4; z++) room += WaterCount.liquidLevels(h, new BlockPos(x, 3, z));
			room += WaterCount.liquidLevels(h, new BlockPos(24, 4, 2));
			for (int x = 1; x <= L; x++)
				for (int z = 1; z <= 4; z++) top += WaterCount.liquidLevels(h, new BlockPos(x, 6, z));
			var r = res(h, 1, 6, 1);
			System.out.println("[OCWO-TEST] pierced lake, small room: " + room + " levels in the room, lake level " + (r == null ? "?" : r.levelOffset())
					+ ", top layer " + top + " levels, stock " + stock[0]);
			start[0] = -1;
			clearBox(h, X1, Y1, Z1, sea);
			if (room < 32 * 8) h.fail("the room did not fill up: " + room + " levels");
			if (r == null || r.levelOffset() != -1) h.fail("the lake should have gone down exactly one level: " + (r == null ? "no reservoir" : r.levelOffset()));
			if (top != L * 4 * 7) h.fail("the top layer of the lake holds " + top + " levels instead of " + L * 4 * 7);
			h.succeed();
		});
	}

	/**
	 * Rule 3. An open trough of sea (its middle chunk not known: two open parts) gets one and a half levels of surplus
	 * (over the whole trough) in one part: open, nothing moves. The middle chunk becomes known: one closed reservoir,
	 * one level up everywhere, the half level left goes to the clouds.
	 */
	@GameTest(environment = "ocwo-gametest:cycle_index", maxTicks = 40, padding = 128)
	public void openSeaCloses(GameTestHelper h) {
		final int L = 48, X1 = L + 1, Y1 = 4, Z1 = 5;
		ServerLevel level = h.getLevel();
		var sea = seaAt(h, 3, X1, Z1);
		trough(h, L);
		long[] start = {-1}, stock = {0};
		h.runAfterDelay(5, () -> {
			var index = SurfaceReservoirs.get(level);
			rescan(h, 0, 0, X1, Z1);
			int[] mid = chunks(h, L / 2, 0, L / 2, 5);
			index.forget(level, mid[0], mid[1], mid[2], mid[3]);
			// the larger of the two parts (the chunk borders fall anywhere in the trough)
			var a = res(h, 1, 2, 1);
			var b = res(h, L, 2, 4);
			BlockPos at = a != null && (b == null || a.surface() >= b.surface()) ? new BlockPos(1, 2, 1) : new BlockPos(L, 2, 4);
			var p = res(h, at.getX(), 2, at.getZ());
			if (p == null || p.closed()) {
				start[0] = -1;
				clearBox(h, X1, Y1, Z1, sea);
				h.fail("the part should be open: " + p);
				return;
			}
			long units = 3L * L * 4 * SurfaceReservoirs.U / 2;
			index.addStock(level, h.absolutePos(at), units);
			long clouds0 = SurfaceReservoirs.closingToClouds;
			start[0] = WaterCount.blockUnits(h, 0, 0, 0, X1, Y1, Z1) + zonesOf(h, 0, 0, X1, Z1) + units;
			rescan(h, 0, 0, L + 1, 5); // the middle chunk is known again
			var r = res(h, 1, 2, 1);
			long toClouds = SurfaceReservoirs.closingToClouds - clouds0;
			if (r == null || r != res(h, L, 2, 4) || !r.closed()) {
				start[0] = -1;
				clearBox(h, X1, Y1, Z1, sea);
				h.fail("the trough did not close: " + r);
				return;
			}
			if (r.levelOffset() != 1 || toClouds != L * 4 * SurfaceReservoirs.U / 2 || r.stock() != 0) {
				start[0] = -1;
				clearBox(h, X1, Y1, Z1, sea);
				h.fail("closing: level " + r.levelOffset() + " (1 expected), " + toClouds + " units to the clouds (" + L * 4 * SurfaceReservoirs.U / 2 + " expected), stock " + r.stock());
			}
		});
		h.runAfterDelay(8, () -> {
			long now = total(h, X1, Y1, Z1, 2, stock);
			int raised = 0;
			for (int x = 1; x <= L; x++)
				for (int z = 1; z <= 4; z++) if (WaterCount.liquidLevels(h, new BlockPos(x, 3, z)) == 1) raised++;
			System.out.println("[OCWO-TEST] open sea closes: " + raised + " columns one level up, total " + start[0] + " -> " + now);
			clearBox(h, X1, Y1, Z1, sea);
			if (now != start[0]) h.fail("water not conserved (units): " + start[0] + " -> " + now);
			if (raised != L * 4) h.fail(raised + " columns went up instead of " + L * 4);
			h.succeed();
		});
	}

	/**
	 * Rule 4. Half of a trough of sea, open (the chunk past it not known), gets a surplus: the sea is at its original
	 * level, so the surplus goes up to the clouds of its zones, second after second (no rain here), and nothing moves.
	 */
	@GameTest(environment = "ocwo-gametest:cycle_index", maxTicks = 200, padding = 128)
	public void seaSurplusEvaporates(GameTestHelper h) {
		final int L = 48, X1 = L + 1, Y1 = 4, Z1 = 5;
		ServerLevel level = h.getLevel();
		var sea = seaAt(h, 3, X1, Z1);
		trough(h, L);
		long[] start = {-1}, stock = {0}, ev0 = {0};
		BlockPos[] at = {null};
		h.runAfterDelay(5, () -> {
			var index = SurfaceReservoirs.get(level);
			rescan(h, 0, 0, X1, Z1);
			int[] mid = chunks(h, L / 2, 0, L / 2, 5);
			index.forget(level, mid[0], mid[1], mid[2], mid[3]);
			// the larger of the two parts (the chunk borders fall anywhere in the trough)
			var a = res(h, 1, 2, 1);
			var b = res(h, L, 2, 4);
			at[0] = a != null && (b == null || a.surface() >= b.surface()) ? new BlockPos(1, 2, 1) : new BlockPos(L, 2, 4);
			index.addStock(level, h.absolutePos(at[0]), 100_000);
			start[0] = total(h, X1, Y1, Z1, 2, stock);
			ev0[0] = SurfaceReservoirs.seaEvaporated;
		});
		h.runAfterDelay(106, () -> {
			long now = total(h, X1, Y1, Z1, 2, stock);
			long ev = SurfaceReservoirs.seaEvaporated - ev0[0];
			var p = res(h, at[0].getX(), 2, at[0].getZ());
			System.out.println("[OCWO-TEST] sea evaporation: " + ev + " units up in 5 seconds from " + (p == null ? 0 : p.surface()) + " surface blocks, stock " + stock[0]);
			// (read before the box is cleared: the clearing makes the chunk known again, which closes the sea)
			String moved = p == null ? "no reservoir" : p.levelOffset() != 0 ? "level " + p.levelOffset() + ", closed " + p.closed() : null;
			clearBox(h, X1, Y1, Z1, sea);
			if (now != start[0]) h.fail("water not conserved (units): " + start[0] + " -> " + now);
			if (ev <= 0 && !level.isRaining()) h.fail("the surplus of the sea did not go up");
			if (moved != null) h.fail("an open sea does not move: " + moved);
			h.succeed();
		});
	}
// end

	// ------------------------------------------------------------------ rule 5: dams, cuts and joins

	/** Puts a block across the trough at x (z 1 to 4, y 2), like a player (the reservoirs follow). */
	static void across(GameTestHelper h, int x, BlockState s) {
		for (int z = 1; z <= 4; z++) h.getLevel().setBlock(h.absolutePos(new BlockPos(x, 2, z)), s, 3);
	}

	/**
	 * Rule 5. A lake trough (48 x 4) with a surplus of 1 000 units; a dam cuts off its first 7 blocks (28 surface
	 * blocks, less than the 64 of a large reservoir here): that part is ordinary water, the large part keeps the whole
	 * surplus. Then the small part drains into a cave under it: the large part does not pay for it (its stock and its
	 * level do not move), and the water of the small part is all in the cave.
	 */
	@GameTest(environment = "ocwo-gametest:cycle_index", maxTicks = 600, padding = 128)
	public void damCutsOffASmallPartThenItEmpties(GameTestHelper h) {
		final int L = 48, X1 = L + 1, Y1 = 4, Z1 = 5;
		ServerLevel level = h.getLevel();
		var sea = seaAt(h, -2, X1, Z1);
		trough(h, L);
		// a cave under the first 7 blocks (y -2 to 0)
		for (int x = 0; x <= 8; x++)
			for (int z = 0; z <= 5; z++)
				for (int y = -3; y <= 0; y++) {
					boolean inside = x >= 1 && x <= 7 && z >= 1 && z <= 4 && y >= -2;
					level.setBlock(h.absolutePos(new BlockPos(x, y, z)), inside ? Blocks.AIR.defaultBlockState() : Blocks.STONE.defaultBlockState(), 2);
				}
		long[] stock0 = {0}, start = {-1}, stock = {0};
		h.runAfterDelay(5, () -> {
			rescan(h, 0, 0, X1, Z1);
			SurfaceReservoirs.get(level).addStock(level, h.absolutePos(new BlockPos(20, 2, 2)), 1000);
			across(h, 8, Blocks.STONE.defaultBlockState()); // the dam
			var small = res(h, 1, 2, 1);
			var big = res(h, L, 2, 4);
			String err = null;
			if (big == null || big.surface() != (L - 8) * 4) err = "the large part: " + (big == null ? "none" : big.surface() + " surface blocks");
			else if (big.stock() != 1000) err = "the large part should keep the whole surplus: " + big.stock();
			else if (small != null && small.surface() >= SurfaceReservoirs.minSurface(level)) err = "the small part is still large: " + small.surface();
			else if (small != null && small.stock() != 0) err = "the small part got stock: " + small.stock();
			if (err != null) {
				clearBox(h, 0, X1, Y1, Z1, sea);
				h.fail(err);
				return;
			}
			stock0[0] = big.stock();
			level.setBlock(h.absolutePos(new BlockPos(4, 1, 2)), Blocks.AIR.defaultBlockState(), 3); // the small part is pierced
			start[0] = WaterCount.blockUnits(h, 0, -3, 0, 8, 2, Z1);
		});
		h.onEachTick(() -> {
			if (start[0] < 0) return;
			long now = WaterCount.blockUnits(h, 0, -3, 0, 8, 2, Z1);
			if (now != start[0]) {
				long was = start[0];
				start[0] = -1;
				clearBox(h, 0, X1, Y1, Z1, sea);
				h.fail("the small part is not ordinary water any more (units): " + was + " -> " + now + " at tick " + h.getTick());
			}
		});
		h.runAfterDelay(500, () -> {
			int left = 0, cave = 0;
			for (int x = 1; x <= 7; x++)
				for (int z = 1; z <= 4; z++) {
					left += WaterCount.liquidLevels(h, new BlockPos(x, 2, z));
					for (int y = -2; y <= 1; y++) cave += WaterCount.liquidLevels(h, new BlockPos(x, y, z));
				}
			var big = res(h, L, 2, 4);
			System.out.println("[OCWO-TEST] dam: small part " + left + " levels left, " + cave + " in the cave; large part stock " + (big == null ? "?" : big.stock())
					+ ", level " + (big == null ? "?" : big.levelOffset()));
			start[0] = -1;
			clearBox(h, 0, X1, Y1, Z1, sea);
			if (left > 7 * 4) h.fail("the small part did not empty: " + left + " levels left");
			if (big == null || big.stock() != stock0[0] || big.levelOffset() != 0) h.fail("the large part paid for the small one");
			h.succeed();
		});
	}

	/**
	 * Rule 5. A lake trough (48 x 4) with a surplus of 1 000 units, cut in two large parts by a dam in its middle:
	 * they share the surplus by their surface. The dam taken away: one reservoir again, the stocks add up, the water
	 * flows into the place of the dam out of the stock. Every tick after that: blocks + stock constant.
	 */
	@GameTest(environment = "ocwo-gametest:cycle_index", maxTicks = 200, padding = 128)
	public void lakeCutInTwoThenJoined(GameTestHelper h) {
		final int L = 48, X1 = L + 1, Y1 = 4, Z1 = 5;
		ServerLevel level = h.getLevel();
		var sea = seaAt(h, -2, X1, Z1);
		trough(h, L);
		long[] start = {-1}, stock = {0};
		h.runAfterDelay(5, () -> {
			rescan(h, 0, 0, X1, Z1);
			SurfaceReservoirs.get(level).addStock(level, h.absolutePos(new BlockPos(20, 2, 2)), 1000);
			across(h, L / 2, Blocks.STONE.defaultBlockState());
			var p = res(h, 1, 2, 1);
			var q = res(h, L, 2, 4);
			String err = null;
			if (p == null || q == null || p == q) err = "the dam did not cut the lake in two";
			else if (p.stock() + q.stock() != 1000) err = "the surplus was not kept: " + p.stock() + " + " + q.stock();
			else if (Math.abs(p.stock() * q.surface() - q.stock() * p.surface()) > (long) p.surface() + q.surface()) err = "not shared by surface: " + p.stock() + " for " + p.surface() + ", " + q.stock() + " for " + q.surface();
			if (err != null) {
				clearBox(h, 0, X1, Y1, Z1, sea);
				h.fail(err);
				return;
			}
			System.out.println("[OCWO-TEST] cut: " + p.stock() + " units for " + p.surface() + " blocks, " + q.stock() + " for " + q.surface());
			across(h, L / 2, Blocks.AIR.defaultBlockState()); // the dam taken away
			var r = res(h, 1, 2, 1);
			if (r == null || r != res(h, L, 2, 4) || r.surface() != L * 4 || r.stock() != 1000) {
				clearBox(h, 0, X1, Y1, Z1, sea);
				h.fail("the lake did not join again: " + (r == null ? "none" : r.surface() + " blocks, stock " + r.stock()));
				return;
			}
			start[0] = total(h, X1, Y1, Z1, 2, stock);
		});
		h.onEachTick(() -> {
			if (start[0] < 0) return;
			long now = total(h, X1, Y1, Z1, 2, stock);
			if (now != start[0]) {
				long was = start[0];
				start[0] = -1;
				clearBox(h, 0, X1, Y1, Z1, sea);
				h.fail("water not conserved (units): " + was + " -> " + now + " (" + lastDetail + ") at tick " + h.getTick());
			}
		});
		h.runAfterDelay(150, () -> {
			int filled = 0;
			for (int z = 1; z <= 4; z++) filled += WaterCount.liquidLevels(h, new BlockPos(L / 2, 2, z));
			var r = res(h, 1, 2, 1);
			System.out.println("[OCWO-TEST] joined: the place of the dam holds " + filled + " levels, stock " + (r == null ? "?" : r.stock()));
			start[0] = -1;
			clearBox(h, 0, X1, Y1, Z1, sea);
			if (filled < 4 * 7) h.fail("the water did not flow into the place of the dam: " + filled + " levels");
			h.succeed();
		});
	}
// end

	// ------------------------------------------------------------------ debug display of the reservoirs

	/**
	 * Debug display (Valentin, 17/12/2026): a trough of 20 x 4 blocks of water 1 deep, at the sea level, is a sea of 80
	 * blocks of surface. Its label gives its volume (water of its columns plus stock) in blocks and levels, its stock
	 * or its debt; the reservoirs layer draws a line along its 44 border columns (the right sides only), with the colour
	 * of a sea; the payload survives encoding. The commands of the display and of the lists parse.
	 */
	@GameTest(environment = "ocwo-gametest:cycle_index", maxTicks = 40, padding = 128)
	public void reservoirsDisplayAndList(GameTestHelper h) {
		final int L = 20;
		ServerLevel level = h.getLevel();
		var sea = seaAt(h, 3, L + 1, 5);
		trough(h, L);
		h.runAfterDelay(5, () -> {
			try {
				var index = SurfaceReservoirs.get(level);
				rescan(h, 0, 0, L + 1, 5);
				var r = res(h, 1, 2, 1);
				if (r == null || r.surface() != L * 4) throw new IllegalStateException("the trough is not one reservoir of " + L * 4 + ": " + r);
				if (SurfaceReservoirs.kind(level, r) != SurfaceReservoirs.Kind.SEA) throw new IllegalStateException("kind " + SurfaceReservoirs.kind(level, r));
				final int U = SurfaceReservoirs.U;
				long before = r.stock();
				index.addStock(level, h.absolutePos(new BlockPos(1, 2, 1)), 16L * U - before);
				var lines = io.github.nagsfov.ocwo.debug.DebugLayers.describe(level, r);
				String sep = String.valueOf(io.github.nagsfov.ocwo.debug.DebugPayload.SEP);
				// water: 80 columns of 8 levels = 640 levels, plus 16 of stock = 656 levels = 82 blocks
				if (!lines.contains("ocwo.debug.view.res.volume" + sep + "82" + sep + "656")) throw new IllegalStateException("volume: " + lines);
				if (!lines.contains("ocwo.debug.view.res.stock" + sep + "16.0")) throw new IllegalStateException("stock: " + lines);
				if (!lines.contains("ocwo.debug.view.res.surface" + sep + "80")) throw new IllegalStateException("surface: " + lines);
				index.addStock(level, h.absolutePos(new BlockPos(1, 2, 1)), -24L * U);
				lines = io.github.nagsfov.ocwo.debug.DebugLayers.describe(level, r);
				if (!lines.contains("ocwo.debug.view.res.debt" + sep + "8.0")) throw new IllegalStateException("debt: " + lines);
				index.addStock(level, h.absolutePos(new BlockPos(1, 2, 1)), before + 8L * U);
				// the layer, from the middle of the trough
				BlockPos mid = h.absolutePos(new BlockPos(L / 2, 4, 2));
				int bit = io.github.nagsfov.ocwo.debug.DebugLayers.RESERVOIRS.bit();
				long t0 = System.nanoTime();
				var view = io.github.nagsfov.ocwo.debug.DebugLayers.build(level, mid, bit, 32);
				long nanos = System.nanoTime() - t0;
				java.util.Map<Long, Integer> edges = new java.util.HashMap<>();
				for (int i = 0; i < view.marks().length; i++) {
					int st = view.styles()[i];
					if (io.github.nagsfov.ocwo.debug.DebugViewPayload.kind(st) == io.github.nagsfov.ocwo.debug.DebugViewPayload.EDGE
							&& io.github.nagsfov.ocwo.debug.DebugViewPayload.rgb(st) == io.github.nagsfov.ocwo.debug.DebugLayers.SEA)
						edges.put(view.marks()[i], io.github.nagsfov.ocwo.debug.DebugViewPayload.sides(st));
				}
				for (int x = 1; x <= L; x++)
					for (int z = 1; z <= 4; z++) {
						int expected = (z == 1 ? 1 : 0) | (z == 4 ? 2 : 0) | (x == 1 ? 4 : 0) | (x == L ? 8 : 0);
						// (the absolute directions: the test structure is not rotated)
						Integer got = edges.get(h.absolutePos(new BlockPos(x, 2, z)).asLong());
						if ((got == null ? 0 : got) != expected) throw new IllegalStateException("border of " + x + " 2 " + z + ": " + got + " instead of " + expected);
					}
				if (edges.size() != 2 * L + 2 * 4 - 4) throw new IllegalStateException(edges.size() + " border marks instead of " + (2 * L + 4));
				boolean labelled = false;
				for (var l : view.labels()) labelled |= l.lines().get(0).equals("ocwo.debug.view.res.title" + sep + r.id() + sep + "#ocwo.debug.kind.sea");
				if (!labelled) throw new IllegalStateException("no label for the sea: " + view.labels());
				var buf = io.netty.buffer.Unpooled.buffer();
				io.github.nagsfov.ocwo.debug.DebugViewPayload.STREAM_CODEC.encode(buf, view);
				int bytes = buf.readableBytes();
				if (!io.github.nagsfov.ocwo.debug.DebugViewPayload.STREAM_CODEC.decode(buf).sameAs(view)) throw new IllegalStateException("payload changed on the way");
				// every layer, larger radius (the cost)
				// (best of 5: the first ones also load and compile the code)
				var all = view;
				long allNanos = Long.MAX_VALUE;
				for (int k = 0; k < 5; k++) {
					t0 = System.nanoTime();
					io.github.nagsfov.ocwo.debug.DebugLayers.build(level, mid, bit, 32);
					nanos = Math.min(nanos, System.nanoTime() - t0);
					t0 = System.nanoTime();
					all = io.github.nagsfov.ocwo.debug.DebugLayers.build(level, mid, io.github.nagsfov.ocwo.debug.DebugLayers.ALL, 96);
					allNanos = Math.min(allNanos, System.nanoTime() - t0);
				}
				boolean zoneLabel = false;
				for (var l : all.labels()) zoneLabel |= l.lines().get(0).startsWith("ocwo.debug.view.zone.title");
				if (!zoneLabel) throw new IllegalStateException("no zone label");
				// the map seen from above, around the trough: its cells are the sea (with its values), its chunks known
				BlockPos a = h.absolutePos(new BlockPos(1, 2, 1));
				var map = io.github.nagsfov.ocwo.debug.DebugMap.build(level, a.getX() >> 4, a.getZ() >> 4, 8);
				long mapNanos = io.github.nagsfov.ocwo.debug.DebugMap.lastNanos;
				for (int x = 1; x <= L; x++)
					for (int z = 1; z <= 4; z++) {
						BlockPos b = h.absolutePos(new BlockPos(x, 2, z));
						int c = map.cellIndex(b.getX(), b.getZ());
						if (c < 0 || map.cells()[c] == 0) throw new IllegalStateException("map: no reservoir at " + x + " 2 " + z);
						var mr = map.reservoirs().get(map.cells()[c] - 1);
						if (mr.id() != r.id()) throw new IllegalStateException("map: reservoir " + mr.id() + " at " + x + " 2 " + z + " instead of " + r.id());
					}
				var mr = map.reservoirs().get(map.cells()[map.cellIndex(a.getX(), a.getZ())] - 1);
				if (mr.surface() != L * 4 || mr.kind() != SurfaceReservoirs.Kind.SEA.ordinal() || mr.volumeLevels() != L * 4 * 8 + r.stock() / U)
					throw new IllegalStateException("map: values of the sea " + mr);
				if (map.known()[map.radius() * map.side() + map.radius()] != 1) throw new IllegalStateException("map: the chunk of the trough is not known");
				if (map.zones().stream().noneMatch(zn -> zn.zx() == a.getX() >> 6 && zn.zz() == a.getZ() >> 6)) throw new IllegalStateException("map: its zone is missing");
				var mbuf = io.netty.buffer.Unpooled.buffer();
				io.github.nagsfov.ocwo.debug.DebugMapPayload.STREAM_CODEC.encode(mbuf, map);
				int mapBytes = mbuf.readableBytes();
				if (!io.github.nagsfov.ocwo.debug.DebugMapPayload.STREAM_CODEC.decode(mbuf).sameAs(map)) throw new IllegalStateException("map payload changed on the way");
				var big = io.github.nagsfov.ocwo.debug.DebugMap.build(level, a.getX() >> 4, a.getZ() >> 4, 64);
				long bigNanos = io.github.nagsfov.ocwo.debug.DebugMap.lastNanos;
				if (big.radius() != io.github.nagsfov.ocwo.debug.DebugMapPayload.MAX_RADIUS) throw new IllegalStateException("map: radius not limited " + big.radius());
				var bbuf = io.netty.buffer.Unpooled.buffer();
				io.github.nagsfov.ocwo.debug.DebugMapPayload.STREAM_CODEC.encode(bbuf, big);
				System.out.println("[OCWO-TEST] map: radius 8 " + mapBytes + " bytes, " + String.format(java.util.Locale.ROOT, "%.2f", mapNanos / 1e6)
						+ " ms; radius 32 " + bbuf.readableBytes() + " bytes, " + String.format(java.util.Locale.ROOT, "%.2f", bigNanos / 1e6) + " ms");
				// the commands parse
				var dispatcher = level.getServer().getCommands().getDispatcher();
				var source = level.getServer().createCommandSourceStack();
				for (String c : new String[]{"ocwo debug reservoirs", "ocwo debug zones", "ocwo debug sealed", "ocwo debug sources", "ocwo debug sponges",
						"ocwo debug all", "ocwo debug off", "ocwo debug radius 64", "ocwo reservoirs list", "ocwo reservoirs list 2",
						"ocwo reservoirs info " + r.id(), "ocwo reservoirs goto " + r.id()}) {
					var parse = dispatcher.parse(c, source);
					if (parse.getReader().canRead() || !parse.getExceptions().isEmpty()) throw new IllegalStateException("command does not parse: " + c);
				}
				System.out.println("[OCWO-TEST] display: reservoirs r32 " + view.marks().length + " marks, " + view.labels().size() + " labels, "
						+ bytes + " bytes, " + String.format(java.util.Locale.ROOT, "%.2f", nanos / 1e6) + " ms; all layers r96 " + all.marks().length + " marks, "
						+ all.labels().size() + " labels, " + String.format(java.util.Locale.ROOT, "%.2f", allNanos / 1e6) + " ms");
			} catch (IllegalStateException e) {
				clearTrough(h, L, sea);
				h.fail(e.getMessage());
				return;
			}
			clearTrough(h, L, sea);
			h.succeed();
		});
	}
}
