package io.github.nagsfov.ocwo.debug;

import io.github.nagsfov.ocwo.cycle.SurfaceReservoirs;
import io.github.nagsfov.ocwo.fluids.WaterReserves;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static io.github.nagsfov.ocwo.debug.DebugMapPayload.CELL;
import static io.github.nagsfov.ocwo.debug.DebugMapPayload.CELLS;

/**
 * The OCWO map, seen from above ({@link DebugMapPayload}): made on request of a player who may see it (operators),
 * from the index of the reservoirs (chunks loaded or not) and the zone ledger. Nothing is made unless asked.
 */
public final class DebugMap {

	/** Time spent making the last map, and its size (cost, tests). */
	public static volatile long lastNanos;

	private DebugMap() {
	}

	public static DebugMapPayload denied(DebugMapPayload.Request r) {
		return new DebugMapPayload(r.cx(), r.cz(), 0, true, new byte[0], new int[0], List.of(), List.of(), new long[0]);
	}

	/** The map around chunk cx, cz in a radius of chunks (at most {@link DebugMapPayload#MAX_RADIUS}). */
	public static DebugMapPayload build(ServerLevel level, int cx, int cz, int radius) {
		long t0 = System.nanoTime();
		int r = Math.clamp(radius, 1, DebugMapPayload.MAX_RADIUS);
		int side = 2 * r + 1, cellSide = side * CELLS;
		int cx0 = cx - r, cz0 = cz - r, x0 = cx0 << 4, z0 = cz0 << 4;
		SurfaceReservoirs index = SurfaceReservoirs.get(level);
		byte[] known = new byte[side * side];
		for (int j = 0; j < side; j++)
			for (int i = 0; i < side; i++) known[j * side + i] = (byte) (index.isKnown(cx0 + i, cz0 + j) ? 1 : 0);
		// each cell: the largest reservoir with a column in it
		int[] cells = new int[cellSide * cellSide];
		Map<SurfaceReservoirs.Reservoir, Integer> order = new IdentityHashMap<>();
		List<SurfaceReservoirs.Reservoir> list = new ArrayList<>();
		index.columns(cx0, cz0, cx + r, cz + r, (res, x, top, z, borders) -> {
			int c = ((z - z0) / CELL) * cellSide + (x - x0) / CELL;
			Integer k = order.get(res);
			if (k == null) {
				k = list.size();
				order.put(res, k);
				list.add(res);
			}
			int old = cells[c];
			if (old == 0 || list.get(old - 1).surface() < res.surface()) cells[c] = k + 1;
		}, false);
		List<DebugMapPayload.Res> reservoirs = new ArrayList<>(list.size());
		for (SurfaceReservoirs.Reservoir res : list) {
			long volume = Math.max(0, index.waterLevels(level, res) + res.stock() / SurfaceReservoirs.U);
			reservoirs.add(new DebugMapPayload.Res(res.id(), SurfaceReservoirs.kind(level, res).ordinal(), res.closed(), res.surface(),
					res.chunks(), volume, res.stock(), res.levelOffset(), res.y0()));
		}
		// zones and their sources
		var ledger = WaterReserves.get(level);
		List<DebugMapPayload.Zone> zones = new ArrayList<>();
		LongArrayList sources = new LongArrayList();
		for (int zx = x0 >> 6; zx <= ((cx + r) << 4) + 15 >> 6; zx++)
			for (int zz = z0 >> 6; zz <= ((cz + r) << 4) + 15 >> 6; zz++) {
				long zone = WaterReserves.zone(zx, zz);
				var s = ledger.sourcesOf(zone);
				zones.add(new DebugMapPayload.Zone(zx, zz, ledger.reserveOf(zone), ledger.cloudsOf(zone), s.size()));
				for (int i = 0; i < s.size() && sources.size() < 100_000; i++) sources.add(s.getLong(i));
			}
		DebugMapPayload map = new DebugMapPayload(cx, cz, r, false, known, cells, reservoirs, zones, sources.toLongArray());
		lastNanos = System.nanoTime() - t0;
		return map;
	}
}
