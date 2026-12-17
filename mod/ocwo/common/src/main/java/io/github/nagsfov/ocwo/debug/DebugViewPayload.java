package io.github.nagsfov.ocwo.debug;

import io.github.nagsfov.ocwo.Ocwo;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Server to client, only while the player has at least one debug layer on ({@code /ocwo debug <layer>}): what the
 * layers show around the player. {@code marks}: packed block positions, each with a {@code style} (what to draw, see
 * {@link #style}); {@code labels}: floating labels. An empty payload turns the display off.
 */
public record DebugViewPayload(int layers, long[] marks, int[] styles, List<Label> labels) implements CustomPacketPayload {

	/** Line along the borders given by {@code sides} (bits N, S, W, E), on top of the block (a surface). */
	public static final int EDGE = 1;
	/** A dot on top of the block. */
	public static final int DOT = 2;
	/** A column of light from the block up (sources). */
	public static final int COLUMN = 3;
	/** Dots on the faces of the block (sealed ground). */
	public static final int BOX = 4;
	/** A tall post (corners of zones). */
	public static final int POST = 5;

	/** A style: what to draw (kind), on which sides (for EDGE), and its colour (RGB). */
	public static int style(int kind, int sides, int rgb) {
		return (kind << 28) | ((sides & 15) << 24) | (rgb & 0xFFFFFF);
	}

	public static int kind(int style) {
		return style >>> 28;
	}

	public static int sides(int style) {
		return (style >>> 24) & 15;
	}

	public static int rgb(int style) {
		return style & 0xFFFFFF;
	}

	/** A floating label at x, y, z: lines encoded like the F3 lines ({@link DebugPayload#line}), and its colour. */
	public record Label(float x, float y, float z, List<String> lines, int rgb) {
		static final StreamCodec<ByteBuf, Label> CODEC = StreamCodec.composite(
				ByteBufCodecs.FLOAT, Label::x, ByteBufCodecs.FLOAT, Label::y, ByteBufCodecs.FLOAT, Label::z,
				ByteBufCodecs.STRING_UTF8.apply(ByteBufCodecs.list(16)), Label::lines, ByteBufCodecs.INT, Label::rgb, Label::new);
	}

	public static final Type<DebugViewPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath(Ocwo.MOD_ID, "debug_view"));
	public static final StreamCodec<ByteBuf, DebugViewPayload> STREAM_CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_INT, DebugViewPayload::layers,
			ByteBufCodecs.LONG_ARRAY, DebugViewPayload::marks,
			ByteBufCodecs.VAR_INT.apply(ByteBufCodecs.list()).map(l -> l.stream().mapToInt(Integer::intValue).toArray(),
					a -> Arrays.stream(a).boxed().toList()), DebugViewPayload::styles,
			Label.CODEC.apply(ByteBufCodecs.list(256)), DebugViewPayload::labels,
			DebugViewPayload::new);

	public static final DebugViewPayload EMPTY = new DebugViewPayload(0, new long[0], new int[0], List.of());

	public boolean isEmpty() {
		return marks.length == 0 && labels.isEmpty();
	}

	/** Same content (arrays compared by content, for the tests). */
	public boolean sameAs(DebugViewPayload o) {
		return layers == o.layers && Arrays.equals(marks, o.marks) && Arrays.equals(styles, o.styles) && labels.equals(o.labels);
	}

	/** Positions of the marks of one kind and colour (tests). */
	public List<Long> marksOf(int kind, int rgb) {
		List<Long> out = new ArrayList<>();
		for (int i = 0; i < marks.length; i++) if (kind(styles[i]) == kind && rgb(styles[i]) == rgb) out.add(marks[i]);
		return out;
	}

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	/** Collects marks and labels. */
	public static final class Builder {
		private final it.unimi.dsi.fastutil.longs.LongArrayList marks = new it.unimi.dsi.fastutil.longs.LongArrayList();
		private final it.unimi.dsi.fastutil.ints.IntArrayList styles = new it.unimi.dsi.fastutil.ints.IntArrayList();
		private final List<Label> labels = new ArrayList<>();
		private final int maxMarks;

		public Builder(int maxMarks) {
			this.maxMarks = maxMarks;
		}

		public boolean full() {
			return marks.size() >= maxMarks;
		}

		public void mark(long pos, int style) {
			if (marks.size() >= maxMarks) return;
			marks.add(pos);
			styles.add(style);
		}

		public void label(double x, double y, double z, List<String> lines, int rgb) {
			if (labels.size() < 256) labels.add(new Label((float) x, (float) y, (float) z, List.copyOf(lines), rgb));
		}

		public DebugViewPayload build(int layers) {
			return new DebugViewPayload(layers, marks.toLongArray(), styles.toIntArray(), List.copyOf(labels));
		}
	}
}
