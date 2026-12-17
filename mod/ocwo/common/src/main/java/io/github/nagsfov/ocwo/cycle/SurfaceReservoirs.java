package io.github.nagsfov.ocwo.cycle;

import com.mojang.serialization.Codec;
import io.github.nagsfov.ocwo.Ocwo;
import io.github.nagsfov.ocwo.fluids.OcwoFluidGameRules;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ExtraCodecs;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * <b>Large reservoirs</b>: seas and lakes as a whole (07-cycle-de-l-eau.md, rules 2 to 5).
 * <p>
 * <b>Chunk summary</b>: when a chunk is born (or first seen by this version, for older worlds), it records its
 * <i>surface columns</i>: columns whose top block is generated water (full, not falling) at or above the original sea
 * level minus one (the sea surface). One {@link Layer} per surface height, as a mask of the 256 columns. Kept for the
 * whole dimension in this saved data, so that chunks that are not loaded count too. A chunk known without surface
 * water costs one bit (map per region of 32 x 32 chunks).
 * <p>
 * <b>Reservoir</b>: the surface columns of one height, connected from column to column (inside a chunk, and through
 * the chunk borders), loaded or not. A chunk can hold several parts of one height (a dam in the middle): each is a
 * {@link Node}. <b>Closed</b> when every border it crosses leads to a known chunk, <b>open</b> when it touches a chunk
 * that is not generated yet. <b>Large</b> from {@code ocwo:reservoir_min_surface} surface blocks.
 */
public final class SurfaceReservoirs extends SavedData {

	public static final int U = io.github.nagsfov.ocwo.moisture.Moisture.UNITS_PER_LEVEL;
	public static final Codec<SurfaceReservoirs> CODEC = ExtraCodecs.NBT.xmap(SurfaceReservoirs::fromNbt, SurfaceReservoirs::toNbt);
	public static final SavedDataType<SurfaceReservoirs> TYPE = new SavedDataType<>(
			Identifier.fromNamespaceAndPath(Ocwo.MOD_ID, "surface_reservoirs"), SurfaceReservoirs::new, CODEC, null);

	public static SurfaceReservoirs get(ServerLevel level) {
		return level.getDataStorage().computeIfAbsent(TYPE);
	}

	/** Smallest large reservoir, in surface blocks ({@code ocwo:reservoir_min_surface}; 0 = none). */
	public static int minSurface(ServerLevel level) {
		return OcwoFluidGameRules.RESERVOIR_MIN_SURFACE == null ? 1024 : level.getGameRules().get(OcwoFluidGameRules.RESERVOIR_MIN_SURFACE);
	}

	// ------------------------------------------------------------------ data

	/** The surface columns of one height in one chunk. Column index: z << 4 | x. */
	static final class Layer {
		final int y;
		final long[] mask = new long[4];
		/** Level offset applied to each column (relative to its generated surface), or null: all 0. */
		int[] applied;
		/** Lowest block of water of each column (its bottom when the chunk was summarized), or null: its surface. */
		short[] bottom;
		/** Steps already charged to the stock for a column while its chunk was not loaded, or null. */
		int[] prepaid;
		/** Part (component) of each column, -1 if not a surface column (transient). */
		final int[] comp = new int[256];
		/** The parts (transient). */
		Node[] nodes = new Node[0];

		Layer(int y) {
			this.y = y;
		}

		boolean has(int c) {
			return (mask[c >> 6] & (1L << (c & 63))) != 0;
		}

		void set(int c, boolean on) {
			if (on) mask[c >> 6] |= 1L << (c & 63);
			else mask[c >> 6] &= ~(1L << (c & 63));
		}

		int count() {
			return Long.bitCount(mask[0]) + Long.bitCount(mask[1]) + Long.bitCount(mask[2]) + Long.bitCount(mask[3]);
		}

		boolean empty() {
			return (mask[0] | mask[1] | mask[2] | mask[3]) == 0;
		}

		int applied(int c) {
			return applied == null ? 0 : applied[c];
		}

		int bottom(int c) {
			return bottom == null ? y : bottom[c];
		}

		void setBottom(int c, int b) {
			if (bottom == null) {
				if (b == y) return;
				bottom = new short[256];
				java.util.Arrays.fill(bottom, (short) y);
			}
			bottom[c] = (short) b;
		}
	}

	/** What a chunk records (rule 2). */
	static final class Summary {
		final long chunk;
		/** Heat factor of the chunk's biome at the surface (evaporation) and whether it rains or snows there. */
		float heat = 1f;
		boolean precipitation = true;
		final List<Layer> layers = new ArrayList<>(1);

		Summary(long chunk) {
			this.chunk = chunk;
		}

		Layer layer(int y) {
			for (Layer l : layers) if (l.y == y) return l;
			return null;
		}
	}

	/** One part of a layer: connected surface columns of one height inside one chunk. */
	static final class Node {
		final Summary summary;
		final Layer layer;
		final int comp;
		int count;
		/** Borders (N, S, W, E) this part crosses: 16 bits each, one per column along the border. */
		final int[] border = new int[4];
		/** Borders it crosses that lead to a chunk not known yet. */
		int open;
		Reservoir res;

		Node(Summary summary, Layer layer, int comp) {
			this.summary = summary;
			this.layer = layer;
			this.comp = comp;
		}
	}

	/** A reservoir: connected parts of one height (rule 2) with one stock (rule 3). */
	public static final class Reservoir {
		final long id;
		final int y0;
		final ArrayList<Node> nodes = new ArrayList<>();
		int surface;
		int open;
		/** Stock in units: water that came in (positive) or was taken (negative, a debt), rule 3. */
		long stock;
		/** Levels (1/8 block) the reservoir went up (positive) or down since its generation. */
		int lv;
		/** Fraction of a unit already evaporated (rule 4). */
		double evaporating;

		Reservoir(long id, int y0) {
			this.id = id;
			this.y0 = y0;
		}

		public boolean closed() {
			return open == 0;
		}

		public int surface() {
			return surface;
		}

		public long stock() {
			return stock;
		}

		public int levelOffset() {
			return lv;
		}

		public int y0() {
			return y0;
		}

		public int chunks() {
			return nodes.size();
		}

		public long id() {
			return id;
		}

		/** Debug: real water of its columns (levels, from their bottom to their top) and when it was counted. */
		long waterLevels = -1, waterCountedAt = Long.MIN_VALUE;
	}

	/** Kinds of reservoirs, for the debug display. */
	public enum Kind {
		/** The sea at its original height (its surface just under the sea level). */
		SEA,
		/** A closed lake (above the sea level). */
		LAKE,
		/** Open: it touches chunks not generated yet. */
		OPEN,
		/** Smaller than a large reservoir: ordinary water. */
		SMALL;

		public String key() {
			return "ocwo.debug.kind." + name().toLowerCase(java.util.Locale.ROOT);
		}
	}

	/** The kind of a reservoir. */
	public static Kind kind(ServerLevel level, Reservoir r) {
		if (r.surface < minSurface(level)) return Kind.SMALL;
		if (!r.closed()) return Kind.OPEN;
		BlockPos col = anyColumn(r);
		return col != null && r.y0 == WaterCycle.seaLevel(level, col.getX(), col.getZ()) - 1 ? Kind.SEA : Kind.LAKE;
	}

	/**
	 * Real water of a reservoir, in levels: each column from its bottom to its top, loaded or not (counted again at
	 * most once a second). The stock comes on top of it.
	 */
	public long waterLevels(ServerLevel level, Reservoir r) {
		long now = level.getGameTime();
		if (r.waterLevels >= 0 && now - r.waterCountedAt < 20) return r.waterLevels;
		long sum = 0;
		for (Node n : r.nodes) {
			Layer l = n.layer;
			for (int c = 0; c < 256; c++)
				if (l.has(c) && l.comp[c] == n.comp) sum += Math.max(0, height(l, c) - l.bottom(c) * 8);
		}
		r.waterLevels = sum;
		r.waterCountedAt = now;
		return sum;
	}

	/** A reservoir by its id, or null. */
	public Reservoir byId(long id) {
		return reservoirs.get(id);
	}

	/** A surface block of a reservoir (debug: where to go to see it), or null. */
	public static BlockPos somewhere(Reservoir r) {
		return anyColumn(r);
	}

	/** Seen from a column: its reservoir, where its top is, and which of its 4 sides (N, S, W, E bits) are a border. */
	public interface ColumnVisitor {
		void visit(Reservoir r, int x, int top, int z, int borders);
	}

	/**
	 * Every surface column of the chunks cx0..cx1, cz0..cz1 (loaded or not), with its borders: a side is a border when
	 * the column next to it is not of the same reservoir (debug display).
	 */
	public void columns(int cx0, int cz0, int cx1, int cz1, ColumnVisitor visitor) {
		columns(cx0, cz0, cx1, cz1, visitor, true);
	}

	/** Same, without the borders (0) when withBorders is false (faster: the map). */
	public void columns(int cx0, int cz0, int cx1, int cz1, ColumnVisitor visitor, boolean withBorders) {
		for (int cx = cx0; cx <= cx1; cx++)
			for (int cz = cz0; cz <= cz1; cz++) {
				Summary s = summaries.get(ChunkPos.pack(cx, cz));
				if (s == null) continue;
				for (Layer l : s.layers)
					for (int c = 0; c < 256; c++) {
						if (!l.has(c)) continue;
						Reservoir r = l.nodes[l.comp[c]].res;
						int x = (cx << 4) | (c & 15), z = (cz << 4) | (c >> 4);
						int borders = 0;
						if (withBorders) for (int side = 0; side < 4; side++)
							if (reservoirAt(x + DX[side], l.y, z + DZ[side]) != r) borders |= 1 << side;
						visitor.visit(r, x, topY(l, c), z, borders);
					}
			}
	}

	private final Long2ObjectOpenHashMap<Summary> summaries = new Long2ObjectOpenHashMap<>();
	/** Known chunks (summarized): region key -> 1024 bits. */
	private final Long2ObjectOpenHashMap<long[]> known = new Long2ObjectOpenHashMap<>();
	/** Every reservoir, by id (insertion order: deterministic). */
	private final Long2ObjectLinkedOpenHashMap<Reservoir> reservoirs = new Long2ObjectLinkedOpenHashMap<>();
	private long nextId = 1;

	/** Diagnostics: chunks summarized, and their time (since the server started). */
	public static long summarized, summaryNanos;

	// ------------------------------------------------------------------ known chunks

	private static long region(int cx, int cz) {
		return ChunkPos.pack(cx >> 5, cz >> 5);
	}

	public boolean isKnown(int cx, int cz) {
		long[] bits = known.get(region(cx, cz));
		if (bits == null) return false;
		int i = ((cz & 31) << 5) | (cx & 31);
		return (bits[i >> 6] & (1L << (i & 63))) != 0;
	}

	private void setKnown(int cx, int cz, boolean on) {
		long r = region(cx, cz);
		long[] bits = known.get(r);
		if (bits == null) {
			if (!on) return;
			bits = new long[16];
			known.put(r, bits);
		}
		int i = ((cz & 31) << 5) | (cx & 31);
		if (on) bits[i >> 6] |= 1L << (i & 63);
		else bits[i >> 6] &= ~(1L << (i & 63));
	}

	// ------------------------------------------------------------------ summaries

	/** Sides: N (z - 1), S (z + 1), W (x - 1), E (x + 1). */
	private static final int[] DX = {0, 0, -1, 1}, DZ = {-1, 1, 0, 0};

	private static int opposite(int side) {
		return side ^ 1;
	}

	/** Column at index i (0..15) along a border. */
	private static int borderColumn(int side, int i) {
		return switch (side) {
			case 0 -> i; // z = 0
			case 1 -> (15 << 4) | i; // z = 15
			case 2 -> i << 4; // x = 0
			default -> (i << 4) | 15; // x = 15
		};
	}

	/** Is this cell a surface cell of generated water: full water, not falling, no water above it? */
	private static boolean surfaceCell(LevelChunk c, int x, int y, int z) {
		FluidState fs = c.getFluidState(x, y, z);
		if (fs.isEmpty() || !fs.getType().isSame(Fluids.WATER) || fs.getAmount() < 8) return false;
		if (fs.hasProperty(net.minecraft.world.level.material.FlowingFluid.FALLING) && fs.getValue(net.minecraft.world.level.material.FlowingFluid.FALLING)) return false;
		FluidState above = c.getFluidState(x, y + 1, z);
		return above.isEmpty() || !above.getType().isSame(Fluids.WATER);
	}

	/**
	 * The summary of a chunk as it is now. {@code full}: every water cell at or above the sea surface is looked at (tests,
	 * commands); otherwise only the top of each column (motion blocking height map: cheap, for the generation).
	 */
	Summary summarize(ServerLevel level, LevelChunk c, boolean full) {
		ChunkPos cp = c.getPos();
		Summary s = new Summary(cp.pack());
		int x0 = cp.getMinBlockX(), z0 = cp.getMinBlockZ();
		int sea = WaterCycle.seaLevel(level, x0 + 8, z0 + 8);
		if (full) {
			int low = sea;
			for (int z = 0; z < 16; z++)
				for (int x = 0; x < 16; x++) low = Math.min(low, WaterCycle.seaLevel(level, x0 + x, z0 + z));
			LevelChunkSection[] sections = c.getSections();
			for (int i = sections.length - 1; i >= 0; i--) {
				int sy = c.getSectionYFromSectionIndex(i) << 4;
				if (sy + 15 < low - 1) break;
				LevelChunkSection sec = sections[i];
				if (sec.hasOnlyAir() || !sec.maybeHas(st -> !st.getFluidState().isEmpty())) continue;
				for (int z = 0; z < 16; z++)
					for (int x = 0; x < 16; x++) {
						int min = WaterCycle.seaLevel(level, x0 + x, z0 + z) - 1;
						for (int y = Math.max(sy, min); y < sy + 16; y++)
							if (surfaceCell(c, x0 + x, y, z0 + z)) {
								int b = y;
								while (b > y - 255 && c.getFluidState(x0 + x, b - 1, z0 + z).getType().isSame(Fluids.WATER)) b--;
								addColumn(s, y, (z << 4) | x, b);
							}
					}
			}
		} else {
			boolean overrides = !WaterCycle.OVERRIDES.isEmpty();
			for (int z = 0; z < 16; z++)
				for (int x = 0; x < 16; x++) {
					int y = c.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
					int min = (overrides ? WaterCycle.seaLevel(level, x0 + x, z0 + z) : sea) - 1;
					if (y < min || !surfaceCell(c, x0 + x, y, z0 + z)) continue;
					addColumn(s, y, (z << 4) | x, Math.max(y - 255, Math.min(y, c.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) + 1)));
				}
		}
		if (!s.layers.isEmpty()) {
			BlockPos mid = new BlockPos(x0 + 8, sea, z0 + 8);
			var biome = level.getBiome(mid).value();
			s.heat = (float) WaterCycle.heat(biome);
			s.precipitation = biome.hasPrecipitation();
		}
		return s;
	}

	private static void addColumn(Summary s, int y, int c, int bottom) {
		Layer l = s.layer(y);
		if (l == null) {
			l = new Layer(y);
			s.layers.add(l);
		}
		l.set(c, true);
		l.setBottom(c, bottom);
	}

	/**
	 * A chunk becomes full (end of its generation, or loaded): first time, its summary is made and joins the
	 * reservoirs; otherwise its columns catch up with the level of their reservoir (rule 3).
	 */
	public static void onChunkPromoted(ServerLevel level, LevelChunk c) {
		if (!enabled(level)) return;
		SurfaceReservoirs r = get(level);
		ChunkPos cp = c.getPos();
		if (!r.keptUnknown.isEmpty() && r.keptUnknown.contains(cp.pack())) return;
		if (!r.isKnown(cp.x(), cp.z())) {
			long t0 = System.nanoTime();
			r.add(level, r.summarize(level, c, false));
			summarized++;
			summaryNanos += System.nanoTime() - t0;
		} else {
			r.onLoaded(level, c);
		}
	}

	static boolean enabled(ServerLevel level) {
		return io.github.nagsfov.ocwo.OcwoBootConfig.INSTANCE.isFluidPhysicsEnabled();
	}

	// ------------------------------------------------------------------ graph

	/** Parts of a layer: 4-connected columns of its mask, in a fixed order. */
	private static void parts(Summary s, Layer l) {
		java.util.Arrays.fill(l.comp, -1);
		List<Node> nodes = new ArrayList<>();
		int[] queue = new int[256];
		for (int c0 = 0; c0 < 256; c0++) {
			if (!l.has(c0) || l.comp[c0] >= 0) continue;
			int id = nodes.size();
			Node n = new Node(s, l, id);
			int head = 0, tail = 0;
			queue[tail++] = c0;
			l.comp[c0] = id;
			while (head < tail) {
				int c = queue[head++];
				n.count++;
				int x = c & 15, z = c >> 4;
				if (z == 0) n.border[0] |= 1 << x;
				if (z == 15) n.border[1] |= 1 << x;
				if (x == 0) n.border[2] |= 1 << z;
				if (x == 15) n.border[3] |= 1 << z;
				for (int d = 0; d < 4; d++) {
					int nx = x + DX[d], nz = z + DZ[d];
					if (nx < 0 || nx > 15 || nz < 0 || nz > 15) continue;
					int nc = (nz << 4) | nx;
					if (l.has(nc) && l.comp[nc] < 0) {
						l.comp[nc] = id;
						queue[tail++] = nc;
					}
				}
			}
			nodes.add(n);
		}
		l.nodes = nodes.toArray(new Node[0]);
	}

	/** The parts of the neighbour chunks, same height, linked to n through its borders (in a fixed order). */
	private List<Node> links(Node n) {
		List<Node> out = new ArrayList<>(2);
		int cx = ChunkPos.getX(n.summary.chunk), cz = ChunkPos.getZ(n.summary.chunk);
		for (int side = 0; side < 4; side++) {
			if (n.border[side] == 0) continue;
			Summary o = summaries.get(ChunkPos.pack(cx + DX[side], cz + DZ[side]));
			if (o == null) continue;
			Layer ol = o.layer(n.layer.y);
			if (ol == null) continue;
			int opp = opposite(side);
			for (Node m : ol.nodes) if ((m.border[opp] & n.border[side]) != 0 && !out.contains(m)) out.add(m);
		}
		return out;
	}

	/** Borders of n that lead to a chunk not known yet. */
	private int openSides(Node n) {
		int cx = ChunkPos.getX(n.summary.chunk), cz = ChunkPos.getZ(n.summary.chunk), open = 0;
		for (int side = 0; side < 4; side++)
			if (n.border[side] != 0 && !isKnown(cx + DX[side], cz + DZ[side])) open++;
		return open;
	}

	private Reservoir newReservoir(int y0) {
		Reservoir r = new Reservoir(nextId++, y0);
		reservoirs.put(r.id, r);
		return r;
	}

	/** Adds a new chunk's summary: its parts join (and join together) the reservoirs of its neighbours. */
	void add(ServerLevel level, Summary s) {
		int cx = ChunkPos.getX(s.chunk), cz = ChunkPos.getZ(s.chunk);
		setKnown(cx, cz, true);
		List<Node> closing = new ArrayList<>();
		// the neighbours' borders facing this chunk are no longer open
		for (int side = 0; side < 4; side++) {
			Summary o = summaries.get(ChunkPos.pack(cx + DX[side], cz + DZ[side]));
			if (o == null) continue;
			int opp = opposite(side);
			for (Layer ol : o.layers)
				for (Node m : ol.nodes)
					if (m.border[opp] != 0) {
						m.open--;
						m.res.open--;
						closing.add(m);
					}
		}
		if (!s.layers.isEmpty()) {
			summaries.put(s.chunk, s);
			for (Layer l : s.layers) {
				parts(s, l);
				for (Node n : l.nodes) {
					Reservoir r = newReservoir(l.y);
					attach(r, n);
				}
			}
			for (Layer l : s.layers)
				for (Node n : l.nodes)
					for (Node m : links(n)) union(level, n.res, m.res);
		}
		setDirty();
		// a reservoir that was open (it crossed into this chunk, unknown until now) and is now closed
		List<Reservoir> closed = new ArrayList<>();
		for (Node m : closing) if (m.res.closed() && !closed.contains(m.res)) closed.add(m.res);
		for (Reservoir r : closed) onClosed(level, r);
	}

	private void attach(Reservoir r, Node n) {
		n.res = r;
		n.open = openSides(n);
		r.nodes.add(n);
		r.surface += n.count;
		r.open += n.open;
	}

	/** Two reservoirs join: the smaller one joins the larger one, their stocks add up (rule 5). */
	private Reservoir union(ServerLevel level, Reservoir a, Reservoir b) {
		if (a == b) return a;
		Reservoir big = a.nodes.size() >= b.nodes.size() ? a : b, small = big == a ? b : a;
		// the level of the larger surface; the other part's columns follow it, paid out of the stock
		int lv = small.surface > big.surface ? small.lv : big.lv;
		big.stock -= (long) (lv - big.lv) * big.surface * U + (long) (lv - small.lv) * small.surface * U;
		big.lv = lv;
		for (Node n : small.nodes) {
			n.res = big;
			big.nodes.add(n);
		}
		big.surface += small.surface;
		big.open += small.open;
		big.stock += small.stock;
		big.evaporating += small.evaporating;
		reservoirs.remove(small.id);
		touchedReservoirs.add(big.id);
		needSync.add(big.id);
		return big;
	}

	/**
	 * Rule 3: a reservoir just closed (the last chunk it crossed into is known now). Its stock is spread over its
	 * surface: whole levels up or down; what is left of a surplus goes to the clouds.
	 */
	void onClosed(ServerLevel level, Reservoir r) {
		if (r.surface < minSurface(level) || r.surface == 0) return;
		long perLevel = (long) r.surface * U;
		long levels = r.stock / perLevel;
		if (levels != 0) {
			r.stock -= levels * perLevel;
			r.lv += (int) levels;
			needSync.add(r.id);
		}
		if (r.stock > 0) {
			BlockPos at = anyColumn(r);
			if (at != null) {
				io.github.nagsfov.ocwo.fluids.WaterReserves.toClouds(level, at, r.stock);
				closingToClouds += r.stock;
				r.stock = 0;
			}
		}
		setDirty();
	}

	/** Diagnostics and tests: units sent to the clouds when a reservoir closed, or by the sea (since the server started). */
	public static long closingToClouds, seaEvaporated;

	/** A known chunk is loaded again: its columns catch up with the level of their reservoir (next tick). */
	void onLoaded(ServerLevel level, LevelChunk c) {
		if (summaries.containsKey(c.getPos().pack())) loadedChunks.add(c.getPos().pack());
	}

	// ------------------------------------------------------------------ queries

	/** The reservoir of a surface column of this height at pos, or null. */
	public Reservoir reservoirAt(int x, int y, int z) {
		Summary s = summaries.get(ChunkPos.pack(x >> 4, z >> 4));
		if (s == null) return null;
		Layer l = s.layer(y);
		int c = ((z & 15) << 4) | (x & 15);
		if (l == null || !l.has(c)) return null;
		return l.nodes[l.comp[c]].res;
	}

	/**
	 * The reservoir that the water at pos belongs to: pos is in a surface column of a known chunk, at or under its top
	 * (the column's surface, with the level offset applied), or null.
	 */
	public Reservoir reservoirOf(BlockPos pos) {
		Summary s = summaries.get(ChunkPos.pack(pos.getX() >> 4, pos.getZ() >> 4));
		if (s == null) return null;
		int c = ((pos.getZ() & 15) << 4) | (pos.getX() & 15);
		for (Layer l : s.layers) {
			if (!l.has(c)) continue;
			if (pos.getY() <= topY(l, c)) return l.nodes[l.comp[c]].res;
		}
		return null;
	}

	/** Height (in levels) of the top of a surface column: its generated surface plus the offset applied to it. */
	static int height(Layer l, int c) {
		return (l.y + 1) * 8 + l.applied(c);
	}

	/** Block of the top of a surface column. */
	static int topY(Layer l, int c) {
		return Math.floorDiv(height(l, c) - 1, 8);
	}

	public int reservoirCount() {
		return reservoirs.size();
	}

	public int summaryCount() {
		return summaries.size();
	}

	/** Surfaces of every reservoir (measures). */
	public int[] surfaces() {
		int[] out = new int[reservoirs.size()];
		int i = 0;
		for (Reservoir r : reservoirs.values()) out[i++] = r.surface;
		return out;
	}

	/** Every reservoir (read only: tests and measures). */
	public java.util.Collection<Reservoir> all() {
		return java.util.Collections.unmodifiableCollection(reservoirs.values());
	}

	// ------------------------------------------------------------------ tests and commands

	/**
	 * Summarizes the chunks of an area (again) from the world as it is now, every water cell looked at (tests, after
	 * building a lake like the generation; commands). Their reservoirs are rebuilt (stocks kept, shared by surface).
	 */
	public void rescan(ServerLevel level, int cx0, int cz0, int cx1, int cz1) {
		rescanBox(level, cx0 << 4, cz0 << 4, (cx1 << 4) + 15, (cz1 << 4) + 15);
	}

	/**
	 * The same for the columns of a box of blocks only (x0, z0 to x1, z1): the other columns of its chunks stay as
	 * they were (tests side by side).
	 */
	public void rescanBlocks(ServerLevel level, int x0, int z0, int x1, int z1) {
		rescanBox(level, x0, z0, x1, z1);
	}

	private void rescanBox(ServerLevel level, int x0, int z0, int x1, int z1) {
		for (int cx = x0 >> 4; cx <= x1 >> 4; cx++)
			for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) {
				LevelChunk c = level.getChunk(cx, cz);
				if (c == null) continue;
				keptUnknown.remove(ChunkPos.pack(cx, cz));
				Summary fresh = summarize(level, c, true);
				Summary old = summaries.get(ChunkPos.pack(cx, cz));
				// columns outside the box: as they were
				for (Layer l : new ArrayList<>(fresh.layers)) {
					for (int col = 0; col < 256; col++) {
						int x = (cx << 4) | (col & 15), z = (cz << 4) | (col >> 4);
						if (x < x0 || x > x1 || z < z0 || z > z1) l.set(col, false);
					}
					if (l.empty()) fresh.layers.remove(l);
				}
				if (old != null) for (Layer l : old.layers)
					for (int col = 0; col < 256; col++) {
						int x = (cx << 4) | (col & 15), z = (cz << 4) | (col >> 4);
						if (!l.has(col) || (x >= x0 && x <= x1 && z >= z0 && z <= z1)) continue;
						addColumn(fresh, l.y, col, l.bottom(col));
						Layer fl = fresh.layer(l.y);
						if (l.applied(col) != 0) {
							if (fl.applied == null) fl.applied = new int[256];
							fl.applied[col] = l.applied(col);
						}
					}
				if (isKnown(cx, cz)) replace(level, c.getPos().pack(), fresh);
				else add(level, fresh);
			}
	}

	/** Tests: the chunks of an area are forgotten (as if never generated), their reservoirs rebuilt. */
	public void forget(ServerLevel level, int cx0, int cz0, int cx1, int cz1) {
		for (int cx = cx0; cx <= cx1; cx++)
			for (int cz = cz0; cz <= cz1; cz++) {
				replace(level, ChunkPos.pack(cx, cz), null);
				setKnown(cx, cz, false);
				keptUnknown.add(ChunkPos.pack(cx, cz));
			}
		rebuildOpen();
	}

	/** Replaces the summary of a chunk (null: none, the chunk stays known) and rebuilds the reservoirs it touched. */
	void replace(ServerLevel level, long chunk, Summary s) {
		Set<Reservoir> touched = new LinkedHashSet<>();
		Summary old = summaries.remove(chunk);
		if (old != null) {
			for (Layer l : old.layers)
				for (Node n : l.nodes) touched.add(n.res);
			// keep the level offsets of the columns that are still there
			if (s != null) for (Layer l : old.layers) {
				Layer nl = s.layer(l.y);
				if (nl == null || l.applied == null) continue;
				nl.applied = l.applied.clone();
				if (l.bottom != null && nl.bottom == null) nl.bottom = l.bottom.clone();
			}
		}
		boolean wasKnown = isKnown(ChunkPos.getX(chunk), ChunkPos.getZ(chunk));
		setKnown(ChunkPos.getX(chunk), ChunkPos.getZ(chunk), true);
		List<Node> fresh = new ArrayList<>();
		if (s != null && !s.layers.isEmpty()) {
			summaries.put(chunk, s);
			for (Layer l : s.layers) {
				parts(s, l);
				for (Node n : l.nodes) {
					fresh.add(n);
					for (Node m : links(n)) touched.add(m.res);
				}
			}
		}
		Set<Node> removed = new java.util.HashSet<>();
		if (old != null) for (Layer l : old.layers) java.util.Collections.addAll(removed, l.nodes);
		repartition(level, touched, removed, fresh);
		if (!wasKnown) rebuildOpen();
		setDirty();
	}

	/**
	 * Rebuilds reservoirs after a change: the parts of the touched reservoirs (without the removed ones, with the
	 * fresh ones) are grouped again by their links. Rule 5: the stock of the touched reservoirs is pooled and shared.
	 */
	void repartition(ServerLevel level, Set<Reservoir> touched, Set<Node> removed, List<Node> fresh) {
		List<Node> all = new ArrayList<>();
		BlockPos fallback = null;
		for (Reservoir r : touched) if (fallback == null) fallback = anyColumn(r);
		long pool = 0;
		double evaporating = 0;
		it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<Node> oldLevel = new it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<>();
		it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<Node> oldSurface = new it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<>();
		for (Reservoir r : touched) {
			pool += r.stock;
			evaporating += r.evaporating;
			for (Node n : r.nodes) {
				pool += pending(n, r.lv) * U; // levels paid but not yet in the column: back to the pool
				oldLevel.put(n, r.lv);
				oldSurface.put(n, r.surface);
				if (!removed.contains(n)) all.add(n);
			}
			reservoirs.remove(r.id);
		}
		all.addAll(fresh);
		java.util.Set<Node> seen = new java.util.HashSet<>();
		List<Reservoir> made = new ArrayList<>();
		for (Node start : all) {
			if (!seen.add(start)) continue;
			Reservoir r = newReservoir(start.layer.y);
			ArrayDeque<Node> queue = new ArrayDeque<>();
			queue.add(start);
			int bestSurface = -1;
			while (!queue.isEmpty()) {
				Node n = queue.poll();
				int os = oldSurface.getOrDefault(n, -1);
				if (os > bestSurface) {
					bestSurface = os;
					r.lv = oldLevel.getInt(n);
				}
				attach(r, n);
				for (Node m : links(n)) if (seen.add(m)) queue.add(m);
			}
			made.add(r);
		}
		share(level, made, pool, evaporating, fallback);
		for (Reservoir r : made) {
			for (Node n : r.nodes) r.stock -= pending(n, r.lv) * U; // the columns follow its level
			touchedReservoirs.add(r.id);
			needSync.add(r.id);
		}
	}

	/** Levels a part still has to go up (down if negative) to reach the level lv. */
	static long pending(Node n, int lv) {
		long p = 0;
		Layer l = n.layer;
		for (int c = 0; c < 256; c++) if (l.has(c) && l.comp[c] == n.comp) p += lv - l.applied(c);
		return p;
	}

	/**
	 * Rule 5: the pooled stock (and the evaporation under way) goes to the large parts, by their surface (the
	 * remainder to the largest one). A small part keeps only its real water. When no part is large, the surplus goes
	 * to the clouds and the debt to the ground reserve of the zone (it was taken from the water of the world).
	 */
	void share(ServerLevel level, List<Reservoir> made, long pool, double evaporating, BlockPos fallback) {
		if (pool == 0 && evaporating == 0) return;
		int min = minSurface(level);
		long large = 0;
		Reservoir biggest = null;
		for (Reservoir r : made) {
			if (r.surface < min) continue;
			large += r.surface;
			if (biggest == null || r.surface > biggest.surface) biggest = r;
		}
		if (biggest == null) {
			Reservoir any = null;
			for (Reservoir r : made) if (any == null || r.surface > any.surface) any = r;
			BlockPos at = any == null ? null : anyColumn(any);
			if (at == null) at = fallback; // nothing left of it (ran dry)
			if (at == null) return;
			if (pool > 0) io.github.nagsfov.ocwo.fluids.WaterReserves.toClouds(level, at, pool);
			else io.github.nagsfov.ocwo.fluids.WaterReserves.get(level).addUnits(level, at, pool);
			return;
		}
		long given = 0;
		for (Reservoir r : made) {
			if (r.surface < min || r == biggest) continue;
			long part = pool * r.surface / large;
			r.stock += part;
			r.evaporating += evaporating * r.surface / large;
			given += part;
		}
		biggest.stock += pool - given;
		biggest.evaporating += evaporating * biggest.surface / large;
	}

	/** A surface block of a reservoir (its first part), or null. */
	static BlockPos anyColumn(Reservoir r) {
		for (Node n : r.nodes)
			for (int c = 0; c < 256; c++)
				if (n.layer.has(c) && n.layer.comp[c] == n.comp)
					return new BlockPos((ChunkPos.getX(n.summary.chunk) << 4) | (c & 15), topY(n.layer, c), (ChunkPos.getZ(n.summary.chunk) << 4) | (c >> 4));
		return null;
	}

	/** Recounts the open borders of every reservoir (after chunks are forgotten). */
	private void rebuildOpen() {
		for (Reservoir r : reservoirs.values()) {
			r.open = 0;
			for (Node n : r.nodes) {
				n.open = openSides(n);
				r.open += n.open;
			}
		}
	}

	// ------------------------------------------------------------------ saving

	private static SurfaceReservoirs fromNbt(Tag tag) {
		SurfaceReservoirs r = new SurfaceReservoirs();
		CompoundTag root = tag.asCompound().orElse(null);
		if (root == null) return r;
		long[] kr = root.getLongArray("knownRegions").orElse(new long[0]);
		long[] kb = root.getLongArray("knownBits").orElse(new long[0]);
		for (int i = 0; i < kr.length && (i + 1) * 16 <= kb.length; i++) r.known.put(kr[i], java.util.Arrays.copyOfRange(kb, i * 16, i * 16 + 16));
		for (Tag t : root.getListOrEmpty("chunks")) {
			CompoundTag ct = t.asCompound().orElse(null);
			if (ct == null) continue;
			Summary s = new Summary(ct.getLongOr("c", 0L));
			s.heat = ct.getFloatOr("heat", 1f);
			s.precipitation = ct.getBooleanOr("rain", true);
			for (Tag lt : ct.getListOrEmpty("layers")) {
				CompoundTag lc = lt.asCompound().orElse(null);
				if (lc == null) continue;
				Layer l = new Layer(lc.getIntOr("y", 0));
				long[] m = lc.getLongArray("m").orElse(new long[4]);
				System.arraycopy(m, 0, l.mask, 0, Math.min(4, m.length));
				int[] a = lc.getIntArray("a").orElse(null);
				if (a != null && a.length == 256) l.applied = a;
				int[] b = lc.getIntArray("b").orElse(null);
				if (b != null && b.length == 256) {
					l.bottom = new short[256];
					for (int i = 0; i < 256; i++) l.bottom[i] = (short) b[i];
				}
				int[] p = lc.getIntArray("p").orElse(null);
				if (p != null && p.length == 256) l.prepaid = p;
				if (!l.empty()) s.layers.add(l);
			}
			if (!s.layers.isEmpty()) r.summaries.put(s.chunk, s);
		}
		// the reservoirs are made again from the summaries; their stocks come back through a column of each
		for (Summary s : r.summaries.values())
			for (Layer l : s.layers) parts(s, l);
		for (Summary s : r.summaries.values())
			for (Layer l : s.layers)
				for (Node n : l.nodes) {
					if (n.res != null) continue;
					Reservoir res = r.newReservoir(l.y);
					ArrayDeque<Node> queue = new ArrayDeque<>();
					queue.add(n);
					n.res = res;
					while (!queue.isEmpty()) {
						Node m = queue.poll();
						m.res = null;
						r.attach(res, m);
						for (Node k : r.links(m)) if (k.res == null) {
							k.res = res;
							queue.add(k);
						}
					}
				}
		for (Tag t : root.getListOrEmpty("reservoirs")) {
			CompoundTag rt = t.asCompound().orElse(null);
			if (rt == null) continue;
			Reservoir res = r.reservoirAt(rt.getIntOr("x", 0), rt.getIntOr("y", 0), rt.getIntOr("z", 0));
			if (res == null) continue;
			res.stock += rt.getLongOr("stock", 0L);
			res.lv = rt.getIntOr("lv", 0);
			res.evaporating += rt.getDoubleOr("evap", 0.0);
		}
		r.nextId = Math.max(r.nextId, root.getLongOr("nextId", 1L));
		return r;
	}

	private Tag toNbt() {
		CompoundTag root = new CompoundTag();
		long[] kr = known.keySet().toLongArray();
		long[] kb = new long[kr.length * 16];
		for (int i = 0; i < kr.length; i++) System.arraycopy(known.get(kr[i]), 0, kb, i * 16, 16);
		root.put("knownRegions", new LongArrayTag(kr));
		root.put("knownBits", new LongArrayTag(kb));
		ListTag chunks = new ListTag();
		for (Summary s : summaries.values()) {
			CompoundTag ct = new CompoundTag();
			ct.putLong("c", s.chunk);
			ct.putFloat("heat", s.heat);
			ct.putBoolean("rain", s.precipitation);
			ListTag layers = new ListTag();
			for (Layer l : s.layers) {
				CompoundTag lc = new CompoundTag();
				lc.putInt("y", l.y);
				lc.put("m", new LongArrayTag(l.mask.clone()));
				if (l.applied != null) lc.put("a", new IntArrayTag(l.applied.clone()));
				if (l.bottom != null) {
					int[] b = new int[256];
					for (int i = 0; i < 256; i++) b[i] = l.bottom[i];
					lc.put("b", new IntArrayTag(b));
				}
				if (l.prepaid != null) lc.put("p", new IntArrayTag(l.prepaid.clone()));
				layers.add(lc);
			}
			ct.put("layers", layers);
			chunks.add(ct);
		}
		root.put("chunks", chunks);
		ListTag res = new ListTag();
		for (Reservoir r : reservoirs.values()) {
			if (r.stock == 0 && r.lv == 0 && r.evaporating == 0) continue;
			Node n = r.nodes.isEmpty() ? null : r.nodes.get(0);
			if (n == null) continue;
			int c = -1;
			for (int i = 0; i < 256 && c < 0; i++) if (n.layer.has(i) && n.layer.comp[i] == n.comp) c = i;
			if (c < 0) continue;
			CompoundTag rt = new CompoundTag();
			rt.putInt("x", (ChunkPos.getX(n.summary.chunk) << 4) | (c & 15));
			rt.putInt("y", n.layer.y);
			rt.putInt("z", (ChunkPos.getZ(n.summary.chunk) << 4) | (c >> 4));
			rt.putLong("stock", r.stock);
			rt.putInt("lv", r.lv);
			rt.putDouble("evap", r.evaporating);
			res.add(rt);
		}
		root.put("reservoirs", res);
		root.putLong("nextId", nextId);
		return root;
	}

	/** Marks the data to be saved (the reservoirs changed). */
	void changed() {
		setDirty();
	}

	/** Reservoirs whose stock or shape changed (thresholds to look at), in order. */
	final LongLinkedOpenHashSet touchedReservoirs = new LongLinkedOpenHashSet();
	/** Reservoirs whose loaded columns may not be at their level. */
	final LongLinkedOpenHashSet needSync = new LongLinkedOpenHashSet();
	/** Chunks loaded again, to bring to the level of their reservoirs. */
	final LongLinkedOpenHashSet loadedChunks = new LongLinkedOpenHashSet();

	// ------------------------------------------------------------------ rule 3: one stock per reservoir

	/** On while this class changes water itself (its changes are real, not taken by a stock). */
	private static boolean applying;

	/** The layer of the column of pos whose water pos belongs to (pos between its bottom and one block above its top), or null. */
	private static Layer columnLayer(ServerLevel level, Summary s, BlockPos pos, int c) {
		Layer best = null;
		int bestTop = Integer.MAX_VALUE;
		for (Layer l : s.layers) {
			if (!l.has(c)) continue;
			int top = topY(l, c);
			if (pos.getY() > top + 1 || pos.getY() < l.bottom(c) || top >= bestTop) continue;
			best = l;
			bestTop = top;
		}
		if (best == null || pos.getY() >= bestTop) return best;
		// under the top: only through water all the way up (a cave under the sea floor is not the sea)
		BlockPos.MutableBlockPos m = pos.mutable();
		for (int y = pos.getY() + 1; y <= bestTop; y++) {
			m.setY(y);
			if (!level.getFluidState(m).getType().isSame(Fluids.WATER)) return null;
		}
		return best;
	}

	/**
	 * Rule 3. The simulation (flow, pressure, moisture) changes the water at pos from {@code from} to {@code to}. In a
	 * column of a large reservoir, the column keeps the level of its reservoir: water that comes in beyond it goes into
	 * the stock, water taken from it is a debt of the stock (the level itself moves for the whole reservoir at once,
	 * see {@link #tick}). A column below its level (a hole) fills up for real. Returns true when the change was taken
	 * care of here (the caller does not change the block).
	 */
	public static boolean absorb(ServerLevel level, BlockPos pos, FluidState from, FluidState to) {
		if (applying) return false;
		boolean fromWater = !from.isEmpty() && from.getType().isSame(Fluids.WATER), toWater = !to.isEmpty() && to.getType().isSame(Fluids.WATER);
		if ((!from.isEmpty() && !fromWater) || (!to.isEmpty() && !toWater) || (!fromWater && !toWater)) return false;
		SurfaceReservoirs index = get(level);
		if (index.summaries.isEmpty()) return false;
		Summary s = index.summaries.get(ChunkPos.pack(pos.getX() >> 4, pos.getZ() >> 4));
		if (s == null) return false;
		int c = ((pos.getZ() & 15) << 4) | (pos.getX() & 15);
		Layer l = columnLayer(level, s, pos, c);
		if (l == null) return false;
		Reservoir r = l.nodes[l.comp[c]].res;
		if (r.surface < minSurface(level)) return false;
		int a0 = fromWater ? from.getAmount() : 0, a1 = toWater ? to.getAmount() : 0;
		int e = Math.max(0, Math.min(8, height(l, c) - pos.getY() * 8));
		int keep = Math.max(Math.min(a0, e), Math.min(a1, Math.max(a0, e)));
		int delta = a1 - keep;
		if (delta == 0) return false;
		r.stock += (long) delta * U;
		index.touchedReservoirs.add(r.id);
		index.setDirty();
		if (keep == a0) {
			// the block keeps its level, but its neighbours go on as if it had changed (the water it gave flows on):
			// at the end of the tick, when the water it gave is where it went
			if (delta < 0) index.flowedFrom.add(pos.asLong());
			return true;
		}
		// part of the change is real (a hole fills up to the level of the column): made here, and it wakes as usual
		applying = true;
		try {
			io.github.nagsfov.ocwo.fluids.FluidUtils.setFluid(level, pos, (net.minecraft.world.level.material.FlowingFluid) Fluids.WATER, keep, false);
		} finally {
			applying = false;
		}
		return true;
	}

	/** Is this class changing water itself (the change is real: no stock takes it)? */
	public static boolean isApplying() {
		return applying;
	}

	/** Sets the water at pos for real (amount 0: none), without its stock taking it and without waking it. */
	private static void set(ServerLevel level, BlockPos pos, int amount) {
		applying = true;
		io.github.nagsfov.ocwo.fluids.WaterRest.suppress(true);
		try {
			io.github.nagsfov.ocwo.fluids.FluidUtils.setFluid(level, pos, (net.minecraft.world.level.material.FlowingFluid) Fluids.WATER, amount, false);
		} finally {
			io.github.nagsfov.ocwo.fluids.WaterRest.suppress(false);
			applying = false;
		}
	}

	/** Most whole levels a closed reservoir moves in one tick. */
	private static final int LEVELS_PER_TICK = 8;

	/**
	 * End of every tick: closed large reservoirs whose stock reached one level over their whole surface go up or down
	 * by one level (rule 3; the debt of a closed reservoir never grows past one level: it is no endless source);
	 * every second, the sea at its original level sends its surplus up to the clouds (rule 4); loaded columns are
	 * brought to the level of their reservoir.
	 */
	public static void tick(ServerLevel level) {
		if (!enabled(level)) return;
		SurfaceReservoirs index = get(level);
		if (index.reservoirs.isEmpty()) return;
		int min = minSurface(level);
		if (!index.touchedReservoirs.isEmpty()) {
			long[] ids = index.touchedReservoirs.toLongArray();
			index.touchedReservoirs.clear();
			for (long id : ids) {
				Reservoir r = index.reservoirs.get(id);
				if (r == null || r.surface < min || !r.closed()) continue;
				for (int i = 0; i < LEVELS_PER_TICK && r.surface > 0; i++) {
					long perLevel = (long) r.surface * U;
					if (r.stock >= perLevel) {
						r.stock -= perLevel;
						r.lv++;
					} else if (r.stock <= -perLevel) {
						r.stock += perLevel;
						r.lv--;
					} else break;
					index.needSync.add(r.id);
					index.syncReservoir(level, r);
					if (!index.dried.isEmpty()) index.reshapeDried(level);
					r = index.reservoirs.get(id);
					if (r == null || r.surface < min) break;
				}
				if (r != null && r.surface >= min && Math.abs(r.stock) >= (long) r.surface * U) index.touchedReservoirs.add(r.id);
			}
		}
		if (level.getGameTime() % 20 == 0) index.evaporate(level, min);
		if (!index.needSync.isEmpty()) {
			long[] ids = index.needSync.toLongArray();
			index.needSync.clear();
			for (long id : ids) {
				Reservoir r = index.reservoirs.get(id);
				if (r != null && r.surface >= min) index.syncReservoir(level, r);
			}
		}
		if (!index.loadedChunks.isEmpty()) {
			long[] chunks = index.loadedChunks.toLongArray();
			index.loadedChunks.clear();
			for (long ch : chunks) {
				Summary s = index.summaries.get(ch);
				LevelChunk c = level.getChunkSource().getChunkNow(ChunkPos.getX(ch), ChunkPos.getZ(ch));
				if (s == null || c == null) continue;
				for (Layer l : s.layers)
					for (Node n : l.nodes) if (n.res.surface >= min) index.syncNode(level, n);
			}
		}
		if (!index.dried.isEmpty()) index.reshapeDried(level);
		if (!index.flowedFrom.isEmpty()) {
			long[] from = index.flowedFrom.toLongArray();
			index.flowedFrom.clear();
			BlockPos.MutableBlockPos q = new BlockPos.MutableBlockPos();
			for (long p : from)
				for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
					q.set(BlockPos.getX(p) + d.getStepX(), BlockPos.getY(p) + d.getStepY(), BlockPos.getZ(p) + d.getStepZ());
					if (!level.isLoaded(q)) continue;
					FluidState qf = level.getFluidState(q);
					if (!qf.isEmpty() && !level.getFluidTicks().hasScheduledTick(q, qf.getType())) level.scheduleTick(q.immutable(), qf.getType(), qf.getType().getTickDelay(level));
				}
		}
	}

	/** Blocks that kept their level while giving water this tick (their neighbours get a tick at its end). */
	final LongLinkedOpenHashSet flowedFrom = new LongLinkedOpenHashSet();
	/** Tests: chunks kept unknown (as if never generated) even if they are loaded again. */
	final it.unimi.dsi.fastutil.longs.LongOpenHashSet keptUnknown = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

	/** Brings every loaded column of a reservoir to its level. */
	void syncReservoir(ServerLevel level, Reservoir r) {
		for (int i = 0; i < r.nodes.size(); i++) {
			Node n = r.nodes.get(i);
			if (level.getChunkSource().getChunkNow(ChunkPos.getX(n.summary.chunk), ChunkPos.getZ(n.summary.chunk)) != null) syncNode(level, n);
		}
	}

	/** Columns that ran dry while going down (chunk -> layer y -> columns), to take out of their layer. */
	final Long2ObjectOpenHashMap<it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<it.unimi.dsi.fastutil.ints.IntArrayList>> dried = new Long2ObjectOpenHashMap<>();

	/** Brings the columns of a loaded part to the level of its reservoir, one level at a time. */
	void syncNode(ServerLevel level, Node n) {
		Reservoir r = n.res;
		Layer l = n.layer;
		int cx = ChunkPos.getX(n.summary.chunk), cz = ChunkPos.getZ(n.summary.chunk);
		BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
		for (int c = 0; c < 256; c++) {
			if (!l.has(c) || l.comp[c] != n.comp) continue;
			int x = (cx << 4) | (c & 15), z = (cz << 4) | (c >> 4);
			boolean raised = false;
			while (l.applied(c) != r.lv) {
				if (l.applied == null) l.applied = new int[256];
				int h = height(l, c);
				if (l.applied[c] < r.lv) {
					// up: one level on the top block, or a new block of one level above a full one
					int y = Math.floorDiv(h, 8), have = h - y * 8;
					m.set(x, y, z);
					FluidState fs = level.getFluidState(m);
					boolean water = fs.getType().isSame(Fluids.WATER);
					var bs = level.getBlockState(m);
					if (water ? fs.getAmount() == have && bs.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock
							: have == 0 && (bs.isAir() || (bs.canBeReplaced() && fs.isEmpty()))) {
						set(level, m.immutable(), have + 1);
						raised = true;
					} else {
						r.stock += U; // the column cannot go up (a ceiling, a block in the way): the level stays in the stock
					}
					l.applied[c]++;
				} else {
					// down: one level less on the top block
					int y = Math.floorDiv(h - 1, 8), have = h - y * 8;
					m.set(x, y, z);
					FluidState fs = level.getFluidState(m);
					if (fs.getType().isSame(Fluids.WATER) && level.getBlockState(m).getBlock() instanceof net.minecraft.world.level.block.LiquidBlock) {
						set(level, m.immutable(), fs.getAmount() - 1);
					} else {
						r.stock -= U; // nothing to take there: the debt stays in the stock
					}
					l.applied[c]--;
					if (height(l, c) <= l.bottom(c) * 8) {
						// down to its bottom: the column ran dry
						markDry(n.summary.chunk, l.y, c);
						break;
					}
				}
			}
			if (raised) wakeEdges(level, x, topY(l, c), z);
		}
		setDirty();
	}

	private void markDry(long chunk, int y, int c) {
		dried.computeIfAbsent(chunk, k -> new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>())
				.computeIfAbsent(y, k -> new it.unimi.dsi.fastutil.ints.IntArrayList()).add(c);
	}

	/** A raised top block next to room for water outside the reservoir wakes up: the water spills over for real. */
	private static void wakeEdges(ServerLevel level, int x, int y, int z) {
		BlockPos p = new BlockPos(x, y, z);
		for (var d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
			BlockPos q = p.relative(d);
			if (!level.isLoaded(q)) continue;
			FluidState fs = level.getFluidState(q);
			var bs = level.getBlockState(q);
			if ((fs.isEmpty() && (bs.isAir() || bs.canBeReplaced())) || (fs.getType().isSame(Fluids.WATER) && fs.getAmount() < level.getFluidState(p).getAmount())) {
				io.github.nagsfov.ocwo.fluids.WaterRest.wake(level, p);
				FluidState here = level.getFluidState(p);
				if (!here.isEmpty()) level.scheduleTick(p, here.getType(), here.getType().getTickDelay(level));
				return;
			}
		}
	}

	/** Columns that ran dry leave their layer; their reservoirs are made again (rule 5). */
	void reshapeDried(ServerLevel level) {
		var all = new Long2ObjectOpenHashMap<>(dried);
		dried.clear();
		for (var e : all.long2ObjectEntrySet()) {
			Summary s = summaries.get(e.getLongKey());
			if (s == null) continue;
			for (var le : e.getValue().int2ObjectEntrySet()) {
				Layer l = s.layer(le.getIntKey());
				if (l == null) continue;
				Layer nl = copy(l);
				for (int c : le.getValue()) nl.set(c, false);
				reshape(level, s, l, nl);
			}
		}
	}

	/** A copy of a layer (mask and level offsets), to be changed and put in its place. */
	private static Layer copy(Layer l) {
		Layer nl = new Layer(l.y);
		System.arraycopy(l.mask, 0, nl.mask, 0, 4);
		if (l.applied != null) nl.applied = l.applied.clone();
		if (l.bottom != null) nl.bottom = l.bottom.clone();
		return nl;
	}

	/** Puts {@code nl} in the place of the layer {@code l} of s (or adds it if l is null), and makes the reservoirs again. */
	void reshape(ServerLevel level, Summary s, Layer l, Layer nl) {
		Set<Reservoir> touched = new LinkedHashSet<>();
		Set<Node> removed = new java.util.HashSet<>();
		if (l != null) {
			for (Node n : l.nodes) {
				touched.add(n.res);
				removed.add(n);
			}
			s.layers.remove(l);
		}
		List<Node> fresh = new ArrayList<>();
		if (!nl.empty()) {
			s.layers.add(nl);
			parts(s, nl);
			for (Node n : nl.nodes) {
				fresh.add(n);
				for (Node m : links(n)) touched.add(m.res);
			}
		}
		if (s.layers.isEmpty()) summaries.remove(s.chunk);
		else if (!summaries.containsKey(s.chunk)) summaries.put(s.chunk, s);
		repartition(level, touched, removed, fresh);
		setDirty();
	}

	// ------------------------------------------------------------------ rule 4: the sea sends its surplus up

	/**
	 * Every second: a large reservoir that is the sea at its original level (its surface at the sea level, not moved)
	 * sends its surplus up to the clouds of the zones it covers, by share of surface and with the heat of each part
	 * ({@code ocwo:sea_evaporation} units per 100 surface blocks in a temperate biome), nothing where it rains.
	 */
	void evaporate(ServerLevel level, int min) {
		int rate = OcwoFluidGameRules.SEA_EVAPORATION == null ? 4 : level.getGameRules().get(OcwoFluidGameRules.SEA_EVAPORATION);
		if (rate <= 0) return;
		boolean raining = level.isRaining();
		for (Reservoir r : reservoirs.values()) {
			if (r.stock <= 0 || r.lv != 0 || r.surface < min || r.nodes.isEmpty()) continue;
			BlockPos col = anyColumn(r);
			if (col == null || r.y0 != WaterCycle.seaLevel(level, col.getX(), col.getZ()) - 1) continue; // a lake: it keeps its water
			for (Node n : r.nodes) {
				if (r.stock <= 0) break;
				if (raining && n.summary.precipitation) continue;
				r.evaporating += rate * n.count * n.summary.heat / 100.0;
				long units = Math.min(r.stock, (long) Math.floor(r.evaporating));
				if (units <= 0) continue;
				r.evaporating -= units;
				r.stock -= units;
				seaEvaporated += units;
				int nx = ChunkPos.getX(n.summary.chunk), nz = ChunkPos.getZ(n.summary.chunk);
				io.github.nagsfov.ocwo.fluids.WaterReserves.toClouds(level, new BlockPos((nx << 4) + 8, n.layer.y, (nz << 4) + 8), units);
			}
			if (r.stock <= 0) r.evaporating = 0;
			setDirty();
		}
	}

	// ------------------------------------------------------------------ rule 5: dams, cuts and joins

	/** Can water not go through this block (a dam)? */
	private static boolean blocksWater(net.minecraft.world.level.block.state.BlockState s) {
		return !s.isAir() && !s.canBeReplaced() && s.getFluidState().isEmpty()
				&& !(s.getBlock() instanceof net.minecraft.world.level.block.LiquidBlockContainer);
	}

	/**
	 * A block changed for real (a player, a piston...). A block that stops water put on the top of a column of a
	 * reservoir takes the column out (a dam); a block that stops water taken away next to the top of a column at the
	 * same height lets a new column in (the water flows in for real, out of the reservoir's stock). The reservoirs are
	 * made again: cut in two, joined (rule 5).
	 */
	public static void onBlockChanged(ServerLevel level, BlockPos pos, net.minecraft.world.level.block.state.BlockState oldState, net.minecraft.world.level.block.state.BlockState newState) {
		boolean was = blocksWater(oldState), is = blocksWater(newState);
		if (was == is) return;
		SurfaceReservoirs index = get(level);
		if (index.summaries.isEmpty()) return;
		long ch = ChunkPos.pack(pos.getX() >> 4, pos.getZ() >> 4);
		Summary s = index.summaries.get(ch);
		int c = ((pos.getZ() & 15) << 4) | (pos.getX() & 15);
		if (is) {
			if (s == null) return;
			for (Layer l : new ArrayList<>(s.layers)) {
				if (!l.has(c) || topY(l, c) != pos.getY()) continue;
				Layer nl = copy(l);
				nl.set(c, false);
				index.reshape(level, s, l, nl);
				return;
			}
			return;
		}
		// taken away: a column joins the layer of a neighbour column whose top is at this height
		if (s != null) for (Layer l : s.layers) if (l.has(c) && topY(l, c) >= pos.getY()) return; // already a column
		for (var d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
			int nx = pos.getX() + d.getStepX(), nz = pos.getZ() + d.getStepZ();
			Summary ns = index.summaries.get(ChunkPos.pack(nx >> 4, nz >> 4));
			if (ns == null) continue;
			int nc = ((nz & 15) << 4) | (nx & 15);
			for (Layer nl0 : ns.layers) {
				if (!nl0.has(nc) || topY(nl0, nc) != pos.getY()) continue;
				if (s == null) s = new Summary(ch);
				Layer l = s.layer(nl0.y);
				Layer nl = l == null ? new Layer(nl0.y) : copy(l);
				nl.set(c, true);
				nl.setBottom(c, Math.min(pos.getY(), nl0.y));
				if (nl0.applied(nc) != 0) {
					if (nl.applied == null) nl.applied = new int[256];
					nl.applied[c] = nl0.applied(nc);
				}
				index.reshape(level, s, l, nl);
				return;
			}
		}
	}

	// ------------------------------------------------------------------ tests

	/** Tests: adds units to the stock of the reservoir of pos (as if water had come in). */
	public void addStock(ServerLevel level, BlockPos pos, long units) {
		Reservoir r = reservoirOf(pos);
		if (r == null) throw new IllegalStateException("no reservoir at " + pos.toShortString());
		r.stock += units;
		touchedReservoirs.add(r.id);
		setDirty();
	}
// end
}
