package io.github.nagsfov.ocwo.client.debug;

import io.github.nagsfov.ocwo.debug.DebugViewPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.util.Brightness;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;

import java.util.ArrayList;
import java.util.List;

/**
 * Display of the debug layers in the world ({@code /ocwo debug <layer>}). The marks are drawn with dust particles
 * and the labels are text displays that exist only on this client (no rendering code of our own: it works the same
 * with Sodium). The server sends the marks and labels every second while a layer is on, and an empty payload to turn
 * the display off.
 */
public final class DebugView {

	/** Ticks between two puffs of particles (they last about as long). */
	private static final int PERIOD = 10;
	/** Blocks around the camera that get particles. */
	private static final double RANGE = 72.0;
	/** Ids of the labels (negative: never those of the server's entities). */
	private static final int FIRST_ID = -0x0C30_0000;

	private static volatile DebugViewPayload current = DebugViewPayload.EMPTY;
	private static int ticks;
	private static final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<DustParticleOptions> DUSTS = new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
	/** The labels shown, and the lines each shows. */
	private static final List<Display.TextDisplay> labels = new ArrayList<>();
	private static final List<DebugViewPayload.Label> shown = new ArrayList<>();
	private static ClientLevel labelLevel;
	private static boolean labelsDirty;

	private DebugView() {
	}

	public static void receive(DebugViewPayload payload) {
		current = payload;
		labelsDirty = true;
	}

	/** Connection or disconnection: forgets everything (the labels went with their level). */
	public static void reset() {
		current = DebugViewPayload.EMPTY;
		labels.clear();
		shown.clear();
		labelLevel = null;
		labelsDirty = false;
	}

	/** Every client tick. */
	public static void tick(Minecraft mc) {
		DebugViewPayload view = current;
		if (mc.level == null || mc.player == null) return;
		if (labelLevel != mc.level) { // another dimension: the old labels went with their level
			labels.clear();
			shown.clear();
			labelLevel = mc.level;
			labelsDirty = true;
		}
		if (labelsDirty) {
			labelsDirty = false;
			syncLabels(mc.level, view.labels());
		}
		if (view.isEmpty() || mc.isPaused()) return;
		if (++ticks % PERIOD != 0) return;
		double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
		double r2 = RANGE * RANGE;
		long[] marks = view.marks();
		int[] styles = view.styles();
		for (int i = 0; i < marks.length; i++) {
			int x = BlockPos.getX(marks[i]), y = BlockPos.getY(marks[i]), z = BlockPos.getZ(marks[i]);
			double dx = x + 0.5 - px, dy = y + 0.5 - py, dz = z + 0.5 - pz;
			if (dx * dx + dy * dy + dz * dz > r2) continue;
			int style = styles[i];
			DustParticleOptions dust = dust(DebugViewPayload.rgb(style), DebugViewPayload.kind(style));
			switch (DebugViewPayload.kind(style)) {
				case DebugViewPayload.EDGE -> {
					int sides = DebugViewPayload.sides(style);
					double top = y + 1.0;
					if ((sides & 1) != 0) line(mc.level, dust, x + 0.25, top, z + 0.02, x + 0.75, top, z + 0.02);
					if ((sides & 2) != 0) line(mc.level, dust, x + 0.25, top, z + 0.98, x + 0.75, top, z + 0.98);
					if ((sides & 4) != 0) line(mc.level, dust, x + 0.02, top, z + 0.25, x + 0.02, top, z + 0.75);
					if ((sides & 8) != 0) line(mc.level, dust, x + 0.98, top, z + 0.25, x + 0.98, top, z + 0.75);
				}
				case DebugViewPayload.DOT -> mc.level.addAlwaysVisibleParticle(dust, x + 0.5, y + 1.02, z + 0.5, 0, 0, 0);
				case DebugViewPayload.COLUMN -> {
					for (int k = 0; k < 4; k++) mc.level.addAlwaysVisibleParticle(dust, x + 0.5, y + 0.25 + k * 0.5, z + 0.5, 0, 0, 0);
				}
				case DebugViewPayload.BOX -> {
					mc.level.addAlwaysVisibleParticle(dust, x + 0.1, y + 1.02, z + 0.1, 0, 0, 0);
					mc.level.addAlwaysVisibleParticle(dust, x + 0.9, y + 1.02, z + 0.9, 0, 0, 0);
					mc.level.addAlwaysVisibleParticle(dust, x + 0.5, y + 0.5, z + 0.5, 0, 0, 0);
				}
				case DebugViewPayload.POST -> {
					for (int k = 0; k < 10; k++) mc.level.addAlwaysVisibleParticle(dust, x + 0.5, y + 1.0 + k * 0.8, z + 0.5, 0, 0, 0);
				}
				default -> {
				}
			}
		}
	}

	/** Two particles along a side of a block. */
	private static void line(ClientLevel level, DustParticleOptions dust, double x0, double y0, double z0, double x1, double y1, double z1) {
		level.addAlwaysVisibleParticle(dust, x0, y0, z0, 0, 0, 0);
		level.addAlwaysVisibleParticle(dust, x1, y1, z1, 0, 0, 0);
	}

	private static DustParticleOptions dust(int rgb, int kind) {
		float scale = kind == DebugViewPayload.COLUMN || kind == DebugViewPayload.POST ? 1.5F : 1.0F;
		return DUSTS.computeIfAbsent(rgb | (kind << 24), k -> new DustParticleOptions(rgb, scale));
	}

	// ------------------------------------------------------------------ labels

	/** Makes the shown labels those of the payload: moves, rewrites, adds or removes text displays. */
	private static void syncLabels(ClientLevel level, List<DebugViewPayload.Label> wanted) {
		for (int i = 0; i < wanted.size(); i++) {
			DebugViewPayload.Label l = wanted.get(i);
			Display.TextDisplay e;
			if (i < labels.size()) {
				e = labels.get(i);
				if (!shown.get(i).lines().equals(l.lines()) || shown.get(i).rgb() != l.rgb()) load(level, e, l);
				shown.set(i, l);
			} else {
				e = new Display.TextDisplay(net.minecraft.world.entity.EntityTypes.TEXT_DISPLAY, level);
				e.setId(FIRST_ID - i);
				load(level, e, l);
				labels.add(e);
				shown.add(l);
				e.snapTo(l.x(), l.y(), l.z());
				level.addEntity(e);
			}
			if (e.getX() != l.x() || e.getY() != l.y() || e.getZ() != l.z()) e.snapTo(l.x(), l.y(), l.z());
		}
		while (labels.size() > wanted.size()) {
			int i = labels.size() - 1;
			Entity e = labels.remove(i);
			shown.remove(i);
			level.removeEntity(e.getId(), Entity.RemovalReason.DISCARDED);
		}
	}

	/** The text and the look of a label: facing the camera, seen through blocks, lit, on a dark background. */
	private static void load(ClientLevel level, Display.TextDisplay e, DebugViewPayload.Label l) {
		net.minecraft.network.chat.MutableComponent text = Component.empty();
		for (int i = 0; i < l.lines().size(); i++) {
			if (i > 0) text.append("\n");
			Component line = Component.literal(OcwoDebugEntries.translate(l.lines().get(i)));
			text.append(i == 0 ? line.copy().withColor(l.rgb()) : line);
		}
		TagValueOutput out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
		out.store("text", ComponentSerialization.CODEC, text);
		out.putString("billboard", "center");
		out.putBoolean("see_through", true);
		out.putBoolean("shadow", true);
		out.putInt("background", 0x90000000);
		out.putInt("line_width", 400);
		out.putFloat("view_range", 4.0F);
		out.store("brightness", Brightness.CODEC, Brightness.FULL_BRIGHT);
		double x = e.getX(), y = e.getY(), z = e.getZ();
		e.load(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), out.buildResult()));
		e.snapTo(x, y, z);
	}
}
