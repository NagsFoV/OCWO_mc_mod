package io.github.nagsfov.ocwo.debug;

import io.github.nagsfov.ocwo.cycle.SurfaceReservoirs;
import io.github.nagsfov.ocwo.fluids.CustomFluidTicks;
import io.github.nagsfov.ocwo.fluids.WaterReserves;
import io.github.nagsfov.ocwo.fluids.WaterReservoirs;
import io.github.nagsfov.ocwo.moisture.Moisture;
import io.github.nagsfov.ocwo.moisture.MoistureData;
import io.github.nagsfov.ocwo.moisture.MoistureProps;
import io.github.nagsfov.ocwo.sponge.OcwoSponges;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static io.github.nagsfov.ocwo.debug.DebugPayload.key;
import static io.github.nagsfov.ocwo.debug.DebugPayload.line;
import static io.github.nagsfov.ocwo.debug.DebugViewPayload.BOX;
import static io.github.nagsfov.ocwo.debug.DebugViewPayload.COLUMN;
import static io.github.nagsfov.ocwo.debug.DebugViewPayload.DOT;
import static io.github.nagsfov.ocwo.debug.DebugViewPayload.EDGE;
import static io.github.nagsfov.ocwo.debug.DebugViewPayload.POST;
import static io.github.nagsfov.ocwo.debug.DebugViewPayload.style;

/**
 * The layers of the debug display in the world ({@code /ocwo debug <layer>}): each OCWO element that can be seen in
 * the world is a layer, turned on and off on its own, that adds its marks and labels around the player. A new element
 * of OCWO only needs a new constant here (its name, its translation keys {@code ocwo.debug.layer.<name>}) and its
 * {@link Collector}.
 */
public enum DebugLayers {
	/** Seas, lakes and other water that pays out of its surface; the saturated ground that feeds them. */
	RESERVOIRS("reservoirs", DebugLayers::reservoirs),
	/** Zone sources (where the reserve of a zone comes out). */
	SOURCES("sources", DebugLayers::sources),
	/** Sealed ground (lake beds: moisture goes through it as through clay). */
	SEALED("sealed", DebugLayers::sealed),
	/** Zones of 4 x 4 chunks: their limits, their reserve (the ground water), their clouds. */
	ZONES("zones", DebugLayers::zones),
	/** Sponges of OCWO and vanilla sponges. */
	SPONGES("sponges", DebugLayers::sponges);

	// colours (RGB) of the display, also read by the tests
	public static final int SEA = 0x2D5BFF, LAKE = 0x30D8FF, OPEN = 0xB050FF, SMALL = 0xFF70C8, PLAIN = 0x7CFFD4,
			SATURATED = 0xFF9020, SOURCE = 0x30FF60, SEALED_GROUND = 0xA0703A, ZONE = 0xFFF040, SPONGE = 0xFF3838;

	/** Most marks and labels in one payload. */
	public static final int MAX_MARKS = 6000, MAX_LABELS = 48;
	/** Limits of the slow scans (blocks around the player). */
	static final int SEALED_RADIUS = 24, SATURATED_RADIUS = 24, SPONGE_RADIUS = 32;

	public final String id;
	private final Collector collector;

	DebugLayers(String id, Collector collector) {
		this.id = id;
		this.collector = collector;
	}

	public int bit() {
		return 1 << ordinal();
	}

	public static final int ALL = (1 << values().length) - 1;

	/** Adds what a layer shows around a player. */
	@FunctionalInterface
	interface Collector {
		void collect(Context ctx);
	}

	/** Where and for whom the display is made. */
	record Context(ServerLevel level, BlockPos at, int radius, DebugViewPayload.Builder out, List<Labelled> labels) {
		boolean inRange(int x, int z) {
			return Math.abs(x - at.getX()) <= radius && Math.abs(z - at.getZ()) <= radius;
		}

		/** A label, kept if among the {@link #MAX_LABELS} nearest. */
		void label(double x, double y, double z, int rgb, String... lines) {
			double d = (x - at.getX()) * (x - at.getX()) + (z - at.getZ()) * (z - at.getZ());
			labels.add(new Labelled(d, x, y, z, rgb, List.of(lines)));
		}
	}

	record Labelled(double dist, double x, double y, double z, int rgb, List<String> lines) {
	}

	/** Builds the display of these layers (bits of {@link #bit()}) around pos, in a radius of blocks. */
	public static DebugViewPayload build(ServerLevel level, BlockPos at, int layers, int radius) {
		DebugViewPayload.Builder out = new DebugViewPayload.Builder(MAX_MARKS);
		List<Labelled> labels = new ArrayList<>();
		Context ctx = new Context(level, at, radius, out, labels);
		for (DebugLayers l : values()) if ((layers & l.bit()) != 0) l.collector.collect(ctx);
		labels.sort(java.util.Comparator.comparingDouble(Labelled::dist));
		for (int i = 0; i < Math.min(MAX_LABELS, labels.size()); i++) {
			Labelled l = labels.get(i);
			out.label(l.x, l.y, l.z, l.lines, l.rgb);
		}
		return out.build(layers);
	}

	/** Its id in the commands ({@code /ocwo debug <id>}), or null. */
	public static DebugLayers byId(String id) {
		for (DebugLayers l : values()) if (l.id.equals(id)) return l;
		return null;
	}

	// ------------------------------------------------------------------ formatting

	static String levels(long units) {
		return String.format(Locale.ROOT, "%.1f", units / (double) Moisture.UNITS_PER_LEVEL);
	}

	static String thousands(long n) {
		return String.format(Locale.ROOT, "%,d", n).replace(',', ' ');
	}

	/** Colour of a kind of large reservoir. */
	public static int colour(SurfaceReservoirs.Kind kind) {
		return switch (kind) {
			case SEA -> SEA;
			case LAKE -> LAKE;
			case OPEN -> OPEN;
			case SMALL -> SMALL;
		};
	}

	/**
	 * The lines that describe a reservoir (labels, {@code /ocwo reservoirs info}): number and kind; open or closed and
	 * chunks; surface; total volume (water of its columns plus stock) in blocks and levels; stock or debt; level.
	 */
	public static List<String> describe(ServerLevel level, SurfaceReservoirs.Reservoir r) {
		SurfaceReservoirs index = SurfaceReservoirs.get(level);
		SurfaceReservoirs.Kind kind = SurfaceReservoirs.kind(level, r);
		long water = index.waterLevels(level, r);
		long stockLevels = r.stock() / SurfaceReservoirs.U;
		long volume = Math.max(0, water + stockLevels);
		List<String> out = new ArrayList<>();
		out.add(line("ocwo.debug.view.res.title", r.id(), key(kind.key())));
		out.add(line("ocwo.debug.view.res.state", key(r.closed() ? "ocwo.debug.res.large.closed" : "ocwo.debug.res.large.open"), r.chunks()));
		out.add(line("ocwo.debug.view.res.surface", thousands(r.surface())));
		out.add(line("ocwo.debug.view.res.volume", thousands(volume / 8), thousands(volume)));
		out.add(line(r.stock() >= 0 ? "ocwo.debug.view.res.stock" : "ocwo.debug.view.res.debt",
				String.format(Locale.ROOT, "%.1f", Math.abs(r.stock()) / (double) SurfaceReservoirs.U)));
		out.add(line("ocwo.debug.view.res.level", String.format(Locale.ROOT, "%+d", r.levelOffset())));
		return out;
	}

	// ------------------------------------------------------------------ reservoirs

	private static void reservoirs(Context ctx) {
		ServerLevel level = ctx.level();
		BlockPos at = ctx.at();
		int r = ctx.radius();
		SurfaceReservoirs index = SurfaceReservoirs.get(level);
		// large reservoirs (and the small ones of the index): their borders, loaded chunks or not
		Map<SurfaceReservoirs.Reservoir, double[]> seen = new HashMap<>(); // sum x, sum z, count, top, colour
		LongOpenHashSet indexed = new LongOpenHashSet();
		index.columns((at.getX() - r) >> 4, (at.getZ() - r) >> 4, (at.getX() + r) >> 4, (at.getZ() + r) >> 4, (res, x, top, z, borders) -> {
			if (!ctx.inRange(x, z)) return;
			double[] s = seen.computeIfAbsent(res, k -> new double[]{0, 0, 0, Integer.MIN_VALUE, colour(SurfaceReservoirs.kind(level, k))});
			s[0] += x;
			s[1] += z;
			s[2]++;
			s[3] = Math.max(s[3], top);
			indexed.add(BlockPos.asLong(x, 0, z));
			if (borders != 0) ctx.out().mark(BlockPos.asLong(x, top, z), style(EDGE, borders, (int) s[4]));
		});
		for (var e : seen.entrySet()) {
			double[] s = e.getValue();
			List<String> lines = describe(level, e.getKey());
			ctx.label(s[0] / s[2] + 0.5, s[3] + 3.0, s[1] / s[2] + 0.5, (int) s[4], lines.toArray(String[]::new));
		}
		// water that pays out of its surface without being in the index (made by players...): its borders
		LongOpenHashSet surface = new LongOpenHashSet();
		List<BlockPos> starts = new ArrayList<>();
		if (!level.getFluidState(at).isEmpty()) starts.add(at);
		for (int dx = -r; dx <= r; dx += 8)
			for (int dz = -r; dz <= r; dz += 8) {
				BlockPos.MutableBlockPos m = at.mutable().move(dx, r / 2, dz);
				if (!level.isLoaded(m)) continue;
				for (int i = 0; i <= r * 3 / 2; i++, m.move(net.minecraft.core.Direction.DOWN)) {
					if (!level.getFluidState(m).isEmpty()) {
						starts.add(m.immutable());
						break;
					}
				}
			}
		for (BlockPos s : starts) {
			if (ctx.out().full()) break;
			if (surface.contains(s.asLong()) || indexed.contains(BlockPos.asLong(s.getX(), 0, s.getZ()))) continue;
			var in = WaterReservoirs.inspect(level, s, level.getFluidState(s).getType(), 2048);
			if (in.kind() != WaterReservoirs.Kind.RESERVOIR) continue;
			LongOpenHashSet cells = new LongOpenHashSet(in.cells());
			double sx = 0, sz = 0;
			int n = 0, top = Integer.MIN_VALUE;
			for (long c : in.cells()) {
				if (!surface.add(c)) continue;
				int x = BlockPos.getX(c), y = BlockPos.getY(c), z = BlockPos.getZ(c);
				if (!ctx.inRange(x, z) || indexed.contains(BlockPos.asLong(x, 0, z))) continue;
				sx += x;
				sz += z;
				n++;
				top = Math.max(top, y);
				int borders = 0;
				if (!cells.contains(BlockPos.asLong(x, y, z - 1))) borders |= 1;
				if (!cells.contains(BlockPos.asLong(x, y, z + 1))) borders |= 2;
				if (!cells.contains(BlockPos.asLong(x - 1, y, z))) borders |= 4;
				if (!cells.contains(BlockPos.asLong(x + 1, y, z))) borders |= 8;
				if (borders != 0) ctx.out().mark(c, style(EDGE, borders, PLAIN));
			}
			if (n > 0) ctx.label(sx / n + 0.5, top + 3.0, sz / n + 0.5, PLAIN,
					line("ocwo.debug.view.plain.title"),
					line("ocwo.debug.view.plain.surface", thousands(in.surface()), thousands(in.canGoDown())));
		}
		// saturated ground that feeds them
		int g = Math.min(r, SATURATED_RADIUS);
		for (long c : CustomFluidTicks.get(level).moisture().saturatedAround(at, g, 1024)) ctx.out().mark(c, style(DOT, 0, SATURATED));
	}

	// ------------------------------------------------------------------ zone sources

	/** The zones that the square of the display touches. */
	private static List<Long> zonesAround(Context ctx) {
		List<Long> out = new ArrayList<>();
		int r = ctx.radius();
		int zx0 = (ctx.at().getX() - r) >> 6, zx1 = (ctx.at().getX() + r) >> 6;
		int zz0 = (ctx.at().getZ() - r) >> 6, zz1 = (ctx.at().getZ() + r) >> 6;
		for (int zx = zx0; zx <= zx1; zx++)
			for (int zz = zz0; zz <= zz1; zz++) out.add(WaterReserves.zone(zx, zz));
		return out;
	}

	private static void sources(Context ctx) {
		var ledger = WaterReserves.get(ctx.level());
		for (long zone : zonesAround(ctx)) {
			var list = ledger.sourcesOf(zone);
			for (int i = 0; i < list.size(); i++) {
				long p = list.getLong(i);
				if (!ctx.inRange(BlockPos.getX(p), BlockPos.getZ(p))) continue;
				ctx.out().mark(p, style(COLUMN, 0, SOURCE));
				ctx.label(BlockPos.getX(p) + 0.5, BlockPos.getY(p) + 2.6, BlockPos.getZ(p) + 0.5, SOURCE,
						line("ocwo.debug.view.source", WaterReserves.zoneX(zone), WaterReserves.zoneZ(zone)));
			}
		}
	}

	// ------------------------------------------------------------------ sealed ground

	private static void sealed(Context ctx) {
		ServerLevel level = ctx.level();
		var moisture = CustomFluidTicks.get(level).moisture();
		int r = Math.min(ctx.radius(), SEALED_RADIUS);
		BlockPos at = ctx.at();
		BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
		for (int cx = (at.getX() - r) >> 4; cx <= (at.getX() + r) >> 4; cx++)
			for (int cz = (at.getZ() - r) >> 4; cz <= (at.getZ() + r) >> 4; cz++) {
				LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
				if (chunk == null) continue;
				for (int x = Math.max(at.getX() - r, cx << 4); x <= Math.min(at.getX() + r, (cx << 4) + 15); x++)
					for (int z = Math.max(at.getZ() - r, cz << 4); z <= Math.min(at.getZ() + r, (cz << 4) + 15); z++)
						for (int y = at.getY() - r / 2; y <= at.getY() + r / 2; y++) {
							if (ctx.out().full()) return;
							m.set(x, y, z);
							BlockState s = chunk.getBlockState(m);
							MoistureProps p = MoistureData.get(s);
							if (p == null || !p.holdsMoisture() || !moisture.isSealed(m)) continue;
							ctx.out().mark(m.asLong(), style(BOX, 0, SEALED_GROUND));
						}
			}
	}

	// ------------------------------------------------------------------ zones

	private static void zones(Context ctx) {
		ServerLevel level = ctx.level();
		var ledger = WaterReserves.get(level);
		BlockPos at = ctx.at();
		int r = ctx.radius();
		for (long zone : zonesAround(ctx)) {
			int zx = WaterReserves.zoneX(zone), zz = WaterReserves.zoneZ(zone);
			int x0 = zx << 6, z0 = zz << 6, x1 = x0 + 63, z1 = z0 + 63;
			// its limits: a line every 2 blocks along its sides, at the surface, and posts at its corners
			for (int i = 0; i < 64; i += 2) {
				edge(ctx, x0 + i, z0, 1);
				edge(ctx, x0 + i, z1, 2);
				edge(ctx, x0, z0 + i, 4);
				edge(ctx, x1, z0 + i, 8);
			}
			for (int[] c : new int[][]{{x0, z0}, {x1, z0}, {x0, z1}, {x1, z1}})
				if (ctx.inRange(c[0], c[1]) && level.isLoaded(new BlockPos(c[0], at.getY(), c[1])))
					ctx.out().mark(BlockPos.asLong(c[0], surface(level, c[0], c[1]), c[1]), style(POST, 0, ZONE));
			// its label: where the display comes nearest to its centre
			int lx = Math.clamp(x0 + 32, at.getX() - r, at.getX() + r), lz = Math.clamp(z0 + 32, at.getZ() - r, at.getZ() + r);
			lx = Math.clamp(lx, x0, x1);
			lz = Math.clamp(lz, z0, z1);
			long reserve = ledger.reserveOf(zone), clouds = ledger.cloudsOf(zone);
			int y = level.isLoaded(new BlockPos(lx, at.getY(), lz)) ? surface(level, lx, lz) : at.getY();
			ctx.label(lx + 0.5, Math.max(y, at.getY()) + 6.0, lz + 0.5, ZONE,
					line("ocwo.debug.view.zone.title", zx, zz),
					line(reserve >= 0 ? "ocwo.debug.view.zone.reserve" : "ocwo.debug.view.zone.debt", levels(Math.abs(reserve))),
					line("ocwo.debug.view.zone.clouds", levels(clouds)),
					line("ocwo.debug.view.zone.sources", ledger.sourcesOf(zone).size()));
		}
	}

	private static void edge(Context ctx, int x, int z, int side) {
		if (!ctx.inRange(x, z)) return;
		ServerLevel level = ctx.level();
		if (!level.isLoaded(new BlockPos(x, ctx.at().getY(), z))) return;
		ctx.out().mark(BlockPos.asLong(x, surface(level, x, z), z), style(EDGE, side, ZONE));
	}

	/** The highest block (not air) of a loaded column. */
	private static int surface(ServerLevel level, int x, int z) {
		return level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1;
	}

	// ------------------------------------------------------------------ sponges

	private static void sponges(Context ctx) {
		ServerLevel level = ctx.level();
		int r = Math.min(ctx.radius(), SPONGE_RADIUS);
		BlockPos at = ctx.at();
		BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
		for (int cx = (at.getX() - r) >> 4; cx <= (at.getX() + r) >> 4; cx++)
			for (int cz = (at.getZ() - r) >> 4; cz <= (at.getZ() + r) >> 4; cz++) {
				LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
				if (chunk == null) continue;
				LevelChunkSection[] sections = chunk.getSections();
				for (int i = 0; i < sections.length; i++) {
					LevelChunkSection section = sections[i];
					if (section.hasOnlyAir() || !section.getStates().maybeHas(OcwoSponges::isAnySponge)) continue;
					int sy = chunk.getSectionYFromSectionIndex(i) << 4;
					if (sy + 15 < at.getY() - r || sy > at.getY() + r) continue;
					for (int k = 0; k < 4096; k++) {
						BlockState s = section.getBlockState(k & 15, k >> 8, (k >> 4) & 15);
						if (!OcwoSponges.isAnySponge(s)) continue;
						m.set((cx << 4) | (k & 15), sy | (k >> 8), (cz << 4) | ((k >> 4) & 15));
						if (!ctx.inRange(m.getX(), m.getZ()) || Math.abs(m.getY() - at.getY()) > r) continue;
						ctx.out().mark(m.asLong(), style(BOX, 0, SPONGE));
					}
				}
			}
	}
}
