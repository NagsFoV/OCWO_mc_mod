package io.github.nagsfov.ocwo.debug;

import io.github.nagsfov.ocwo.Ocwo;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.VarLong;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Server to client, answer to a {@link Request} (the OCWO map, seen from above): the chunks from {@code cx - radius}
 * to {@code cx + radius} (same in z), each cut into {@link #CELLS} x {@link #CELLS} cells of {@link #CELL} blocks.
 * {@code known}: one byte per chunk (1: known by the index of the reservoirs, that is generated); {@code cells}: per
 * cell, 0 or 1 + the index in {@code reservoirs} of the largest reservoir that has a column there (rows of cells from
 * north to south, west to east). {@code zones}: the zones of 4 x 4 chunks that the map touches; {@code sources}: zone
 * sources (packed block positions). {@code denied}: the player may not see the map (not an operator).
 */
public record DebugMapPayload(int cx, int cz, int radius, boolean denied, byte[] known, int[] cells, List<Res> reservoirs,
		List<Zone> zones, long[] sources) implements CustomPacketPayload {

	/** Blocks of a side of a cell, cells of a side of a chunk. */
	public static final int CELL = 4, CELLS = 16 / CELL;
	/** Largest radius (chunks). */
	public static final int MAX_RADIUS = 32;

	/** A reservoir: id, kind ({@link io.github.nagsfov.ocwo.cycle.SurfaceReservoirs.Kind} ordinal), values. */
	public record Res(long id, int kind, boolean closed, int surface, int chunks, long volumeLevels, long stockUnits, int level, int y) {
	}

	/** A zone: its coordinates (in zones), reserve and clouds (units), number of sources. */
	public record Zone(int zx, int zz, long reserve, long clouds, int sources) {
	}

	public static final Type<DebugMapPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath(Ocwo.MOD_ID, "debug_map"));

	public static final StreamCodec<ByteBuf, DebugMapPayload> STREAM_CODEC = StreamCodec.of((buf, p) -> {
		VarInt.write(buf, p.cx);
		VarInt.write(buf, p.cz);
		VarInt.write(buf, p.radius);
		buf.writeBoolean(p.denied);
		VarInt.write(buf, p.known.length);
		buf.writeBytes(p.known);
		VarInt.write(buf, p.cells.length);
		for (int c : p.cells) VarInt.write(buf, c);
		VarInt.write(buf, p.reservoirs.size());
		for (Res r : p.reservoirs) {
			VarLong.write(buf, r.id);
			VarInt.write(buf, r.kind);
			buf.writeBoolean(r.closed);
			VarInt.write(buf, r.surface);
			VarInt.write(buf, r.chunks);
			VarLong.write(buf, r.volumeLevels);
			buf.writeLong(r.stockUnits);
			VarInt.write(buf, r.level);
			VarInt.write(buf, r.y);
		}
		VarInt.write(buf, p.zones.size());
		for (Zone z : p.zones) {
			VarInt.write(buf, z.zx);
			VarInt.write(buf, z.zz);
			buf.writeLong(z.reserve);
			buf.writeLong(z.clouds);
			VarInt.write(buf, z.sources);
		}
		VarInt.write(buf, p.sources.length);
		for (long s : p.sources) buf.writeLong(s);
	}, buf -> {
		int cx = VarInt.read(buf), cz = VarInt.read(buf), radius = VarInt.read(buf);
		boolean denied = buf.readBoolean();
		byte[] known = new byte[check(VarInt.read(buf), 70_000)];
		buf.readBytes(known);
		int[] cells = new int[check(VarInt.read(buf), 70_000 * CELLS * CELLS)];
		for (int i = 0; i < cells.length; i++) cells[i] = VarInt.read(buf);
		int n = check(VarInt.read(buf), 1_000_000);
		List<Res> res = new ArrayList<>(Math.min(n, 4096));
		for (int i = 0; i < n; i++)
			res.add(new Res(VarLong.read(buf), VarInt.read(buf), buf.readBoolean(), VarInt.read(buf), VarInt.read(buf), VarLong.read(buf),
					buf.readLong(), VarInt.read(buf), VarInt.read(buf)));
		n = check(VarInt.read(buf), 10_000);
		List<Zone> zones = new ArrayList<>(n);
		for (int i = 0; i < n; i++) zones.add(new Zone(VarInt.read(buf), VarInt.read(buf), buf.readLong(), buf.readLong(), VarInt.read(buf)));
		long[] sources = new long[check(VarInt.read(buf), 100_000)];
		for (int i = 0; i < sources.length; i++) sources[i] = buf.readLong();
		return new DebugMapPayload(cx, cz, radius, denied, known, cells, res, zones, sources);
	});

	private static int check(int n, int max) {
		if (n < 0 || n > max) throw new IllegalArgumentException("OCWO map: bad size " + n);
		return n;
	}

	/** Chunks of a side. */
	public int side() {
		return 2 * radius + 1;
	}

	/** Same content (arrays compared by content, for the tests). */
	public boolean sameAs(DebugMapPayload o) {
		return cx == o.cx && cz == o.cz && radius == o.radius && denied == o.denied && Arrays.equals(known, o.known)
				&& Arrays.equals(cells, o.cells) && reservoirs.equals(o.reservoirs) && zones.equals(o.zones) && Arrays.equals(sources, o.sources);
	}

	/** The cell (in cells from the north-west corner of the map) of block x, z, or -1 outside. */
	public int cellIndex(int x, int z) {
		int side = side() * CELLS;
		int i = Math.floorDiv(x - ((cx - radius) << 4), CELL), j = Math.floorDiv(z - ((cz - radius) << 4), CELL);
		if (i < 0 || j < 0 || i >= side || j >= side) return -1;
		return j * side + i;
	}

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	/** Client to server: the map around chunk cx, cz, in a radius of chunks. */
	public record Request(int cx, int cz, int radius) implements CustomPacketPayload {
		public static final Type<Request> TYPE = new Type<>(Identifier.fromNamespaceAndPath(Ocwo.MOD_ID, "debug_map_request"));
		public static final StreamCodec<ByteBuf, Request> STREAM_CODEC = StreamCodec.of((buf, r) -> {
			VarInt.write(buf, r.cx);
			VarInt.write(buf, r.cz);
			VarInt.write(buf, r.radius);
		}, buf -> new Request(VarInt.read(buf), VarInt.read(buf), VarInt.read(buf)));

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}
}
