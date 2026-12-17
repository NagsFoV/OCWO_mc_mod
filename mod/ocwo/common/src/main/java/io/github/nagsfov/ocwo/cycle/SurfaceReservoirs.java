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
							if (surfaceCell(c, x0 + x, y, z0 + z)) addColumn(s, y, (z << 4) | x);
					}
			}
		} else {
			boolean overrides = !WaterCycle.OVERRIDES.isEmpty();
			for (int z = 0; z < 16; z++)
				for (int x = 0; x < 16; x++) {
					int y = c.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
					int min = (overrides ? WaterCycle.seaLevel(level, x0 + x, z0 + z) : sea) - 1;
					if (y < min || !surfaceCell(c, x0 + x, y, z0 + z)) continue;
					addColumn(s, y, (z << 4) | x);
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

	private static void addColumn(Summary s, int y, int c) {
		Layer l = s.layer(y);
		if (l == null) {
			l = new Layer(y);
			s.layers.add(l);
		}
		l.set(c, true);
	}

	/**
	 * A chunk becomes full (end of its generation, or loaded): first time, its summary is made and joins the
	 * reservoirs; otherwise its columns catch up with the level of their reservoir (rule 3).
	 */
	public static void onChunkPromoted(ServerLevel level, LevelChunk c) {
		if (!enabled(level)) return;
		SurfaceReservoirs r = get(level);
		ChunkPos cp = c.getPos();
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
		if (small.surface > big.surface) big.lv = small.lv; // the level of the larger surface
		for (Node n : small.nodes) {
			n.res = big;
			big.nodes.add(n);
		}
		big.surface += small.surface;
		big.open += small.open;
		big.stock += small.stock;
		big.evaporating += small.evaporating;
		reservoirs.remove(small.id);
		onMerged(level, big);
		return big;
	}

	/** Rule 3: a reservoir just closed. */
	void onClosed(ServerLevel level, Reservoir r) {
	}

	/** Rule 5: reservoirs joined. */
	void onMerged(ServerLevel level, Reservoir r) {
	}

	/** A known chunk is loaded again. */
	void onLoaded(ServerLevel level, LevelChunk c) {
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
		for (int cx = cx0; cx <= cx1; cx++)
			for (int cz = cz0; cz <= cz1; cz++) {
				LevelChunk c = level.getChunk(cx, cz);
				if (c == null) continue;
				if (isKnown(cx, cz)) replace(level, c.getPos().pack(), summarize(level, c, true));
				else add(level, summarize(level, c, true));
			}
	}

	/** Tests: the chunks of an area are forgotten (as if never generated), their reservoirs rebuilt. */
	public void forget(ServerLevel level, int cx0, int cz0, int cx1, int cz1) {
		for (int cx = cx0; cx <= cx1; cx++)
			for (int cz = cz0; cz <= cz1; cz++) {
				replace(level, ChunkPos.pack(cx, cz), null);
				setKnown(cx, cz, false);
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
		long pool = 0;
		double evaporating = 0;
		it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<Node> oldLevel = new it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<>();
		it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<Node> oldSurface = new it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<>();
		for (Reservoir r : touched) {
			pool += r.stock;
			evaporating += r.evaporating;
			for (Node n : r.nodes) {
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
		share(level, made, pool, evaporating);
	}

	/**
	 * Rule 5: the pooled stock (and the evaporation under way) goes to the large parts, by their surface (the
	 * remainder to the largest one). A small part keeps only its real water. When no part is large, the surplus goes
	 * to the clouds and the debt to the ground reserve of the zone (it was taken from the water of the world).
	 */
	void share(ServerLevel level, List<Reservoir> made, long pool, double evaporating) {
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
			if (at == null) return; // nothing left of it: tests only (forget)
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
		for (Reservoir r : made) if (r.stock != 0) dirtyReservoirs.add(r.id);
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

	/** Unused set kept for the order of the dirty work (rule 3). */
	final LongLinkedOpenHashSet dirtyReservoirs = new LongLinkedOpenHashSet();
}
