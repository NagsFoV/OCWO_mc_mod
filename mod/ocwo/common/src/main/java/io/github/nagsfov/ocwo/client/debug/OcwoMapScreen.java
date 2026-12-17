package io.github.nagsfov.ocwo.client.debug;

import io.github.nagsfov.ocwo.cycle.SurfaceReservoirs;
import io.github.nagsfov.ocwo.debug.DebugLayers;
import io.github.nagsfov.ocwo.debug.DebugMapPayload;
import io.github.nagsfov.ocwo.moisture.Moisture;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import static io.github.nagsfov.ocwo.debug.DebugMapPayload.CELL;
import static io.github.nagsfov.ocwo.debug.DebugMapPayload.CELLS;

/**
 * The OCWO map, seen from above (a key of OCWO, operators): the reservoirs of the index (chunks loaded or not), each
 * cell of 4 x 4 blocks coloured by the kind of the largest reservoir in it, the chunks not generated yet, the zones of
 * 4 x 4 chunks (limits and values) and their sources, the player. Every layer can be turned off. Dragging moves the
 * map, the wheel zooms, a click on a reservoir writes its details in the chat. The game goes on behind it.
 */
public final class OcwoMapScreen extends Screen {

	private static final int BAR = 24;
	private static final int UNKNOWN = 0xFF2A2A2A, KNOWN = 0xFF141A22, BACK = 0xFF000000, GRID = 0x30FFFFFF;

	/** The layers shown (kept while the game runs). */
	private static boolean showReservoirs = true, showZones = true, showSources = true, showUnknown = true, showChunks = false;
	private static int radius = 16;
	/** Last map received (kept: the screen opens on it at once). */
	private static volatile DebugMapPayload map;

	private final Consumer<DebugMapPayload.Request> send;
	/** Centre of the view, in blocks. */
	private double centreX, centreZ;
	private boolean dragging;
	private double dragX, dragY;
	private int ticks;
	private boolean asked;

	public OcwoMapScreen(Consumer<DebugMapPayload.Request> send) {
		super(Component.translatable("ocwo.map.title"));
		this.send = send;
	}

	/** A map came from the server. */
	public static void receive(DebugMapPayload payload) {
		map = payload;
	}

	public static void reset() {
		map = null;
	}

	@Override
	protected void init() {
		if (!asked && minecraft.player != null) {
			centreX = minecraft.player.getX();
			centreZ = minecraft.player.getZ();
			ask();
			asked = true;
		}
		int x = 4;
		x = toggle(x, "ocwo.map.layer.reservoirs", showReservoirs, v -> showReservoirs = v);
		x = toggle(x, "ocwo.map.layer.zones", showZones, v -> showZones = v);
		x = toggle(x, "ocwo.map.layer.sources", showSources, v -> showSources = v);
		x = toggle(x, "ocwo.map.layer.unknown", showUnknown, v -> showUnknown = v);
		x = toggle(x, "ocwo.map.layer.chunks", showChunks, v -> showChunks = v);
		addRenderableWidget(Button.builder(Component.translatable("ocwo.map.me"), b -> {
			if (minecraft.player == null) return;
			centreX = minecraft.player.getX();
			centreZ = minecraft.player.getZ();
			ask();
		}).bounds(x, 2, 60, 20).build());
	}

	private int toggle(int x, String key, boolean value, Consumer<Boolean> set) {
		int w = Math.max(70, font.width(Component.translatable(key)) + 40);
		addRenderableWidget(CycleButton.onOffBuilder(value).create(x, 2, w, 20, Component.translatable(key), (b, v) -> set.accept(v)));
		return x + w + 2;
	}

	private void ask() {
		send.accept(new DebugMapPayload.Request(Math.floorDiv((int) Math.floor(centreX), 16), Math.floorDiv((int) Math.floor(centreZ), 16), radius));
	}

	@Override
	public void tick() {
		if (++ticks % 40 == 0) ask(); // every 2 seconds: the values move
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	// ------------------------------------------------------------------ view

	/** Pixels per block. */
	private double scale() {
		int size = Math.min(width, height - BAR);
		return size / (double) ((2 * radius + 1) * 16);
	}

	private double screenX(double blockX) {
		return width / 2.0 + (blockX - centreX) * scale();
	}

	private double screenY(double blockZ) {
		return BAR + (height - BAR) / 2.0 + (blockZ - centreZ) * scale();
	}

	private double blockX(double sx) {
		return centreX + (sx - width / 2.0) / scale();
	}

	private double blockZ(double sy) {
		return centreZ + (sy - BAR - (height - BAR) / 2.0) / scale();
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
		g.fill(0, 0, width, height, BACK);
		DebugMapPayload m = map;
		if (m == null) {
			g.centeredText(font, Component.translatable("ocwo.map.waiting").getString(), width / 2, height / 2, 0xFFFFFFFF);
		} else if (m.denied()) {
			g.centeredText(font, Component.translatable("ocwo.map.denied").getString(), width / 2, height / 2, 0xFFFF6060);
		} else {
			drawMap(g, m);
		}
		super.extractRenderState(g, mouseX, mouseY, partialTick);
		if (m != null && !m.denied() && mouseY > BAR) tooltip(g, m, mouseX, mouseY);
		g.text(font, Component.translatable("ocwo.map.help", radius), 4, height - 10, 0xFFA0A0A0);
	}

	private void drawMap(GuiGraphicsExtractor g, DebugMapPayload m) {
		int side = m.side();
		int bx0 = (m.cx() - m.radius()) << 4, bz0 = (m.cz() - m.radius()) << 4;
		double s = scale();
		// chunks: known or not
		for (int j = 0; j < side; j++)
			for (int i = 0; i < side; i++) {
				boolean known = m.known()[j * side + i] != 0;
				if (!known && !showUnknown) continue;
				rect(g, bx0 + i * 16, bz0 + j * 16, 16, 16, known ? KNOWN : UNKNOWN);
			}
		// reservoirs
		if (showReservoirs) {
			int cellSide = side * CELLS;
			for (int j = 0; j < cellSide; j++)
				for (int i = 0; i < cellSide; i++) {
					int c = m.cells()[j * cellSide + i];
					if (c == 0) continue;
					DebugMapPayload.Res r = m.reservoirs().get(c - 1);
					rect(g, bx0 + i * CELL, bz0 + j * CELL, CELL, CELL, 0xFF000000 | colour(r));
				}
		}
		// chunk grid
		if (showChunks && s * 16 >= 4) {
			for (int i = 0; i <= side; i++) {
				int x = (int) Math.round(screenX(bx0 + i * 16));
				g.fill(x, BAR, x + 1, height, GRID);
				int y = (int) Math.round(screenY(bz0 + i * 16));
				if (y >= BAR) g.fill(0, y, width, y + 1, GRID);
			}
		}
		// zones: limits and values
		if (showZones) {
			for (DebugMapPayload.Zone z : m.zones()) {
				int x0 = (int) Math.round(screenX(z.zx() << 6)), x1 = (int) Math.round(screenX((z.zx() + 1) << 6));
				int y0 = (int) Math.round(screenY(z.zz() << 6)), y1 = (int) Math.round(screenY((z.zz() + 1) << 6));
				int c = 0xC0000000 | DebugLayers.ZONE;
				g.fill(x0, Math.max(BAR, y0), x0 + 1, y1, c);
				if (y0 >= BAR) g.fill(x0, y0, x1, y0 + 1, c);
				if (x1 - x0 >= 70 && y1 - y0 >= 30) {
					int tx = Math.max(x0 + 3, 2), ty = Math.max(y0 + 3, BAR + 2);
					g.text(font, Component.translatable("ocwo.map.zone.reserve", levels(z.reserve())), tx, ty, 0xFFFFF080);
					g.text(font, Component.translatable("ocwo.map.zone.clouds", levels(z.clouds())), tx, ty + 10, 0xFFE0E0E0);
				}
			}
		}
		// sources
		if (showSources) {
			for (long p : m.sources()) {
				int x = (int) Math.round(screenX(BlockPos.getX(p) + 0.5)), y = (int) Math.round(screenY(BlockPos.getZ(p) + 0.5));
				if (y >= BAR) g.fill(x - 2, y - 2, x + 2, y + 2, 0xFF000000 | DebugLayers.SOURCE);
			}
		}
		// the player
		if (minecraft.player != null) {
			int x = (int) Math.round(screenX(minecraft.player.getX())), y = (int) Math.round(screenY(minecraft.player.getZ()));
			if (y >= BAR) {
				g.fill(x - 3, y - 3, x + 3, y + 3, 0xFF000000);
				g.fill(x - 2, y - 2, x + 2, y + 2, 0xFFFFFFFF);
				double a = Math.toRadians(minecraft.player.getYRot());
				int dx = (int) Math.round(-Math.sin(a) * 8), dy = (int) Math.round(Math.cos(a) * 8);
				g.fill(x + dx - 1, y + dy - 1, x + dx + 1, y + dy + 1, 0xFFFFFFFF);
			}
		}
	}

	/** A rectangle of blocks (bx, bz, w x h blocks), clipped under the bar. */
	private void rect(GuiGraphicsExtractor g, int bx, int bz, int w, int h, int argb) {
		int x0 = (int) Math.floor(screenX(bx)), x1 = (int) Math.floor(screenX(bx + w));
		int y0 = (int) Math.floor(screenY(bz)), y1 = (int) Math.floor(screenY(bz + h));
		if (x1 < 0 || x0 > width || y1 < BAR || y0 > height) return;
		if (x1 == x0) x1++;
		if (y1 == y0) y1++;
		g.fill(x0, Math.max(BAR, y0), x1, y1, argb);
	}

	private static int colour(DebugMapPayload.Res r) {
		SurfaceReservoirs.Kind[] kinds = SurfaceReservoirs.Kind.values();
		return r.kind() >= 0 && r.kind() < kinds.length ? DebugLayers.colour(kinds[r.kind()]) : 0xFFFFFF;
	}

	private static String levels(long units) {
		return String.format(Locale.ROOT, "%.1f", units / (double) Moisture.UNITS_PER_LEVEL);
	}

	private static String thousands(long n) {
		return String.format(Locale.ROOT, "%,d", n).replace(',', ' ');
	}

	/** What is under the mouse: the block, its reservoir, its zone. */
	private void tooltip(GuiGraphicsExtractor g, DebugMapPayload m, int mouseX, int mouseY) {
		int bx = (int) Math.floor(blockX(mouseX)), bz = (int) Math.floor(blockZ(mouseY));
		List<Component> lines = new ArrayList<>();
		lines.add(Component.translatable("ocwo.map.at", bx, bz));
		DebugMapPayload.Res r = under(m, bx, bz);
		if (r != null && showReservoirs) {
			SurfaceReservoirs.Kind kind = SurfaceReservoirs.Kind.values()[Math.clamp(r.kind(), 0, SurfaceReservoirs.Kind.values().length - 1)];
			lines.add(Component.translatable("ocwo.debug.view.res.title", r.id(), Component.translatable(kind.key())).withColor(colour(r)));
			lines.add(Component.translatable("ocwo.debug.view.res.state",
					Component.translatable(r.closed() ? "ocwo.debug.res.large.closed" : "ocwo.debug.res.large.open"), r.chunks()));
			lines.add(Component.translatable("ocwo.debug.view.res.surface", thousands(r.surface())));
			lines.add(Component.translatable("ocwo.debug.view.res.volume", thousands(r.volumeLevels() / 8), thousands(r.volumeLevels())));
			lines.add(Component.translatable(r.stockUnits() >= 0 ? "ocwo.debug.view.res.stock" : "ocwo.debug.view.res.debt",
					String.format(Locale.ROOT, "%.1f", Math.abs(r.stockUnits()) / (double) SurfaceReservoirs.U)));
			lines.add(Component.translatable("ocwo.debug.view.res.level", String.format(Locale.ROOT, "%+d", r.level())));
			lines.add(Component.translatable("ocwo.map.click"));
		}
		if (showZones) {
			int zx = bx >> 6, zz = bz >> 6;
			for (DebugMapPayload.Zone z : m.zones()) {
				if (z.zx() != zx || z.zz() != zz) continue;
				lines.add(Component.translatable("ocwo.debug.view.zone.title", zx, zz).withColor(DebugLayers.ZONE));
				lines.add(Component.translatable(z.reserve() >= 0 ? "ocwo.debug.view.zone.reserve" : "ocwo.debug.view.zone.debt", levels(Math.abs(z.reserve()))));
				lines.add(Component.translatable("ocwo.debug.view.zone.clouds", levels(z.clouds())));
				lines.add(Component.translatable("ocwo.debug.view.zone.sources", z.sources()));
			}
		}
		g.setTooltipForNextFrame(font, lines.stream().map(Component::getVisualOrderText).toList(), mouseX, mouseY);
	}

	private static DebugMapPayload.Res under(DebugMapPayload m, int bx, int bz) {
		int c = m.cellIndex(bx, bz);
		if (c < 0 || m.cells()[c] == 0) return null;
		return m.reservoirs().get(m.cells()[c] - 1);
	}

	// ------------------------------------------------------------------ mouse

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (super.mouseClicked(event, doubleClick)) return true;
		if (event.y() <= BAR || event.button() != 0) return false;
		dragging = true;
		dragX = event.x();
		dragY = event.y();
		return true;
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
		if (dragging) {
			centreX -= dx / scale();
			centreZ -= dy / scale();
			return true;
		}
		return super.mouseDragged(event, dx, dy);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (dragging) {
			dragging = false;
			boolean moved = Math.abs(event.x() - dragX) > 3 || Math.abs(event.y() - dragY) > 3;
			if (moved) ask();
			else click(event.x(), event.y());
			return true;
		}
		return super.mouseReleased(event);
	}

	/** A click on a reservoir: its details in the chat (as /ocwo reservoirs info). */
	private void click(double sx, double sy) {
		DebugMapPayload m = map;
		if (m == null || m.denied() || !showReservoirs || minecraft.getConnection() == null) return;
		DebugMapPayload.Res r = under(m, (int) Math.floor(blockX(sx)), (int) Math.floor(blockZ(sy)));
		if (r != null) minecraft.getConnection().sendCommand("ocwo reservoirs info " + r.id());
	}

	@Override
	public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
		int r = radius;
		if (scrollY > 0) radius = Math.max(4, radius * 3 / 4);
		else if (scrollY < 0) radius = Math.min(DebugMapPayload.MAX_RADIUS, Math.max(radius + 1, radius * 4 / 3));
		if (r != radius) ask();
		return true;
	}
}
