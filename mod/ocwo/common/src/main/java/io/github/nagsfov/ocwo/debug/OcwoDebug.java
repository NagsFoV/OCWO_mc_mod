package io.github.nagsfov.ocwo.debug;

import com.mojang.brigadier.CommandDispatcher;
import io.github.nagsfov.ocwo.fluids.CustomFluidTicks;
import io.github.nagsfov.ocwo.fluids.FluidUtils;
import io.github.nagsfov.ocwo.fluids.OcwoFluidGameRules;
import io.github.nagsfov.ocwo.fluids.PressureSearch;
import io.github.nagsfov.ocwo.fluids.WaterBodies;
import io.github.nagsfov.ocwo.fluids.layer.FluidLayer;
import io.github.nagsfov.ocwo.moisture.Moisture;
import io.github.nagsfov.ocwo.moisture.MoistureData;
import io.github.nagsfov.ocwo.moisture.MoistureProps;
import io.github.nagsfov.ocwo.moisture.MoistureSimulation;
import io.github.nagsfov.ocwo.platform.Services;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static io.github.nagsfov.ocwo.debug.DebugPayload.key;
import static io.github.nagsfov.ocwo.debug.DebugPayload.line;

/**
 * OCWO lines of the F3 debug screen (water at head, block looked at, simulation, reservoirs). The client says which
 * OCWO entries it shows ({@link DebugSubscribePayload}, only while F3 shows at least one of them); the server
 * computes them every {@link #PERIOD} ticks for those players only (pressure and moisture only exist on the server).
 * Nothing is sent when the reducedDebugInfo game rule is on; the simulation and reservoirs groups are for operators
 * (and for the owner of a single player world).
 * <p>
 * {@code /ocwo debug <layer>} (same players) turns on or off a layer of the display in the world, around the player
 * ({@link DebugLayers}): sent every {@link #VIEW_PERIOD} ticks to that player only, while a layer is on
 * ({@link DebugViewPayload}). {@code /ocwo reservoirs list|info|goto} (same players; goto: operators or creative
 * mode) lists the reservoirs of the dimension, loaded or not.
 */
public final class OcwoDebug {

	private static final Map<UUID, Integer> SUBSCRIBED = new ConcurrentHashMap<>();
	/** Players who turned on layers of the display in the world: their layers (bits) and radius. */
	private static final Map<UUID, int[]> VIEWERS = new ConcurrentHashMap<>();
	/** Display: default radius (blocks around the player), and its limits. */
	public static final int VIEW_RADIUS = 32, VIEW_MIN_RADIUS = 8, VIEW_MAX_RADIUS = 128;
	/** Display: time spent building the payloads of the last second, size of the last one (cost, F3 and tests). */
	public static volatile long viewNanos, viewBytes;
	private static final int RESERVOIRS_PER_PAGE = 10;
	private static final int PERIOD = 10;
	private static final int VIEW_PERIOD = 20;
	/** Reservoirs group: how far the water looked at can be. */
	private static final double RESERVOIR_REACH = 32.0;
	private static final double REACH = 6.0;
	private static volatile boolean active;

	private OcwoDebug() {
	}

	/** True while a player shows the simulation group: the water code then measures its own time. */
	public static boolean isActive() {
		return active;
	}

	/**
	 * {@code /ocwo debug} only says where the debug information went; {@code /ocwo pressure queue} (operators) sums up
	 * the pressure queue of the current dimension.
	 */
	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		var debug = Commands.literal("debug");
		for (DebugLayers layer : DebugLayers.values())
			debug.then(Commands.literal(layer.id).executes(ctx -> toggleLayers(ctx.getSource(), layer.bit())));
		dispatcher.register(Commands.literal("ocwo")
				.then(debug
						.executes(ctx -> {
							ctx.getSource().sendSuccess(() -> Component.translatable("ocwo.debug.command"), false);
							return 1;
						})
						.then(Commands.literal("all").executes(ctx -> toggleLayers(ctx.getSource(), DebugLayers.ALL)))
						.then(Commands.literal("off").executes(ctx -> toggleLayers(ctx.getSource(), 0)))
						.then(Commands.literal("radius").then(Commands.argument("blocks",
										com.mojang.brigadier.arguments.IntegerArgumentType.integer(VIEW_MIN_RADIUS, VIEW_MAX_RADIUS))
								.executes(ctx -> setRadius(ctx.getSource(), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "blocks"))))))
				.then(Commands.literal("reservoirs")
						.then(Commands.literal("list")
								.executes(ctx -> listReservoirs(ctx.getSource(), 1))
								.then(Commands.argument("page", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1))
										.executes(ctx -> listReservoirs(ctx.getSource(), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "page")))))
						.then(Commands.literal("info").then(Commands.argument("id", com.mojang.brigadier.arguments.LongArgumentType.longArg(0))
								.executes(ctx -> reservoirInfo(ctx.getSource(), com.mojang.brigadier.arguments.LongArgumentType.getLong(ctx, "id")))))
						.then(Commands.literal("goto").then(Commands.argument("id", com.mojang.brigadier.arguments.LongArgumentType.longArg(0))
								.executes(ctx -> gotoReservoir(ctx.getSource(), com.mojang.brigadier.arguments.LongArgumentType.getLong(ctx, "id"))))))
				.then(Commands.literal("water")
						.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
						.then(Commands.literal("rest").then(Commands.argument("radius", com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 32))
								.executes(ctx -> {
									int r = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "radius");
									int n = io.github.nagsfov.ocwo.fluids.WaterRest.restAround(ctx.getSource().getLevel(), BlockPos.containing(ctx.getSource().getPosition()), r);
									ctx.getSource().sendSuccess(() -> Component.translatable("ocwo.water.rest", n, r), true);
									return n;
								})))
						.then(Commands.literal("info").then(Commands.argument("radius", com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 32))
								.executes(ctx -> {
									int r = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "radius");
									BlockPos at = BlockPos.containing(ctx.getSource().getPosition());
									int n = io.github.nagsfov.ocwo.fluids.WaterRest.awakeAround(ctx.getSource().getLevel(), at, r);
									var ledger = io.github.nagsfov.ocwo.fluids.WaterReserves.get(ctx.getSource().getLevel());
									long reserve = ledger.reserve(ctx.getSource().getLevel(), at);
									String clouds = levels(ledger.clouds(at));
									ctx.getSource().sendSuccess(() -> Component.translatable("ocwo.water.info", n, r, reserve, clouds), false);
									return n;
								})))
							.then(Commands.literal("ledger")
									.executes(ctx -> ledger(ctx.getSource()))))
				.then(Commands.literal("pressure")
						.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
						.then(Commands.literal("queue")
								.executes(ctx -> {
									List<String> lines = CustomFluidTicks.get(ctx.getSource().getLevel()).pressureReport(5);
									for (String l : lines) ctx.getSource().sendSuccess(() -> Component.literal(l), false);
									return lines.size();
								}))));
	}

	/** Units as water levels, one decimal. */
	private static String levels(long units) {
		return String.format(Locale.ROOT, "%.1f", units / (double) Moisture.UNITS_PER_LEVEL);
	}

	/**
	 * {@code /ocwo water ledger}: what the zone (4 x 4 chunks) of the source holds, counted in its loaded chunks:
	 * visible water, block moisture, reserve, clouds, and the total in units (03, "Registre d'eau par zone").
	 */
	private static int ledger(CommandSourceStack source) {
		ServerLevel level = source.getLevel();
		BlockPos at = BlockPos.containing(source.getPosition());
		var count = io.github.nagsfov.ocwo.fluids.WaterReserves.get(level).count(level, at);
		long zone = count.zone();
		int zx = io.github.nagsfov.ocwo.fluids.WaterReserves.zoneX(zone), zz = io.github.nagsfov.ocwo.fluids.WaterReserves.zoneZ(zone);
		source.sendSuccess(() -> Component.translatable("ocwo.water.ledger.zone", zx, zz, zx << 6, zz << 6, (zx << 6) + 63, (zz << 6) + 63,
				count.loadedChunks()), false);
		source.sendSuccess(() -> Component.translatable("ocwo.water.ledger.stocks", levels(count.liquidUnits()), levels(count.moistureUnits()),
				levels(count.reserveUnits()), levels(count.cloudUnits())), false);
		source.sendSuccess(() -> Component.translatable("ocwo.water.ledger.total", count.total(), levels(count.total())), false);
		var sources = io.github.nagsfov.ocwo.fluids.WaterReserves.get(level).sourcesOf(zone);
		StringBuilder list = new StringBuilder();
		for (int i = 0; i < Math.min(5, sources.size()); i++) list.append(i == 0 ? "" : "; ").append(BlockPos.of(sources.getLong(i)).toShortString());
		source.sendSuccess(() -> Component.translatable("ocwo.water.ledger.sources", sources.size(), list.toString()), false);
		return (int) Math.min(Integer.MAX_VALUE, count.total() / Moisture.UNITS_PER_LEVEL);
	}

	/** A player's client changed the OCWO entries shown in F3 (0 = none). */
	public static void onSubscribe(ServerPlayer player, int mask) {
		if (mask == 0) SUBSCRIBED.remove(player.getUUID());
		else SUBSCRIBED.put(player.getUUID(), mask);
		refreshActive();
	}

	public static void onPlayerLeft(UUID id) {
		SUBSCRIBED.remove(id);
		VIEWERS.remove(id);
		MAP_ASKED.remove(id);
		refreshActive();
	}

	/** Last map request of each player (game time), to answer at most 4 a second. */
	private static final Map<UUID, Long> MAP_ASKED = new ConcurrentHashMap<>();

	/** A player asked for the OCWO map (key of the client): the map, or a refusal if not an operator. */
	public static void onMapRequest(ServerPlayer player, DebugMapPayload.Request request) {
		ServerLevel level = (ServerLevel) player.level();
		long now = level.getGameTime();
		Long last = MAP_ASKED.get(player.getUUID());
		if (last != null && now - last < 5 && now >= last) return;
		MAP_ASKED.put(player.getUUID(), now);
		if (!mayUseSimulation(player)) {
			Services.PLATFORM.sendDebugMap(player, DebugMap.denied(request));
			return;
		}
		Services.PLATFORM.sendDebugMap(player, DebugMap.build(level, request.cx(), request.cz(), request.radius()));
	}

	/** Who may use the display and the lists of reservoirs (else a message and null). */
	private static ServerPlayer viewer(CommandSourceStack source) {
		ServerPlayer player = source.getPlayer();
		if (player == null) {
			source.sendFailure(Component.translatable("ocwo.debug.view.players"));
			return null;
		}
		if (!mayUseSimulation(player)) {
			source.sendFailure(Component.translatable("ocwo.debug.view.operators"));
			return null;
		}
		return player;
	}

	/**
	 * {@code /ocwo debug <layer>}: turns these layers on (if one of them is off) or off (if all are on); 0 turns all
	 * off.
	 */
	private static int toggleLayers(CommandSourceStack source, int bits) {
		ServerPlayer player = viewer(source);
		if (player == null) return 0;
		int now = layers(player);
		int next = bits == 0 ? 0 : (now & bits) == bits ? now & ~bits : now | bits;
		setLayers(player, next);
		List<String> names = new ArrayList<>();
		for (DebugLayers l : DebugLayers.values()) if ((next & l.bit()) != 0) names.add(l.id);
		if (next == 0) source.sendSuccess(() -> Component.translatable("ocwo.debug.view.off"), false);
		else source.sendSuccess(() -> Component.translatable("ocwo.debug.view.on", String.join(", ", names), radius(player)), false);
		for (DebugLayers l : DebugLayers.values())
			if ((bits & l.bit()) != 0 && (next & l.bit()) != 0)
				source.sendSuccess(() -> Component.translatable("ocwo.debug.layer." + l.id), false);
		return Integer.bitCount(next);
	}

	/** {@code /ocwo debug radius <blocks>}. */
	private static int setRadius(CommandSourceStack source, int blocks) {
		ServerPlayer player = viewer(source);
		if (player == null) return 0;
		VIEWERS.compute(player.getUUID(), (k, v) -> new int[]{v == null ? 0 : v[0], blocks});
		source.sendSuccess(() -> Component.translatable("ocwo.debug.view.radius", blocks), false);
		return blocks;
	}

	/** Turns these layers on for a player (0: off; one empty packet then clears the display on the client). */
	public static void setLayers(ServerPlayer player, int layers) {
		int r = radius(player);
		if (layers != 0) {
			VIEWERS.put(player.getUUID(), new int[]{layers, r});
		} else {
			int[] v = VIEWERS.get(player.getUUID());
			if (v == null) return;
			if (v[1] == VIEW_RADIUS) VIEWERS.remove(player.getUUID());
			else v[0] = 0;
			Services.PLATFORM.sendDebugView(player, DebugViewPayload.EMPTY);
		}
	}

	/** The layers a player shows (bits of {@link DebugLayers#bit()}). */
	public static int layers(ServerPlayer player) {
		int[] v = VIEWERS.get(player.getUUID());
		return v == null ? 0 : v[0];
	}

	public static int radius(ServerPlayer player) {
		int[] v = VIEWERS.get(player.getUUID());
		return v == null ? VIEW_RADIUS : v[1];
	}

	public static boolean isViewing(ServerPlayer player) {
		return layers(player) != 0;
	}

	/** What a player's display shows now (public for the tests). */
	public static DebugViewPayload view(ServerLevel level, ServerPlayer player) {
		return DebugLayers.build(level, player.blockPosition(), layers(player), radius(player));
	}

	// ------------------------------------------------------------------ list of the reservoirs

	/** {@code /ocwo reservoirs list [page]}: the reservoirs of the dimension, largest first, loaded or not. */
	private static int listReservoirs(CommandSourceStack source, int page) {
		ServerPlayer player = viewer(source);
		if (player == null) return 0;
		ServerLevel level = source.getLevel();
		var index = io.github.nagsfov.ocwo.cycle.SurfaceReservoirs.get(level);
		List<io.github.nagsfov.ocwo.cycle.SurfaceReservoirs.Reservoir> all = new ArrayList<>(index.all());
		all.sort((a, b) -> b.surface() != a.surface() ? Integer.compare(b.surface(), a.surface()) : Long.compare(a.id(), b.id()));
		int min = io.github.nagsfov.ocwo.cycle.SurfaceReservoirs.minSurface(level);
		long large = all.stream().filter(r -> r.surface() >= min).count();
		int pages = Math.max(1, (all.size() + RESERVOIRS_PER_PAGE - 1) / RESERVOIRS_PER_PAGE);
		int p = Math.min(page, pages);
		source.sendSuccess(() -> Component.translatable("ocwo.reservoirs.list.head", all.size(), large, min, p, pages), false);
		BlockPos at = player.blockPosition();
		for (int i = (p - 1) * RESERVOIRS_PER_PAGE; i < Math.min(all.size(), p * RESERVOIRS_PER_PAGE); i++) {
			var r = all.get(i);
			var kind = io.github.nagsfov.ocwo.cycle.SurfaceReservoirs.kind(level, r);
			long volume = Math.max(0, index.waterLevels(level, r) + r.stock() / io.github.nagsfov.ocwo.cycle.SurfaceReservoirs.U);
			BlockPos where = io.github.nagsfov.ocwo.cycle.SurfaceReservoirs.somewhere(r);
			Component far = where == null ? Component.literal("?") : distance(at, where);
			Component line = Component.translatable("ocwo.reservoirs.list.line", r.id(), Component.translatable(kind.key()),
							Component.translatable(r.closed() ? "ocwo.debug.res.large.closed" : "ocwo.debug.res.large.open"),
							DebugLayers.thousands(r.surface()), DebugLayers.thousands(volume / 8), DebugLayers.thousands(volume),
							String.format(Locale.ROOT, "%+.1f", r.stock() / (double) io.github.nagsfov.ocwo.cycle.SurfaceReservoirs.U),
							r.chunks(), far)
					.withStyle(st -> st.withColor(DebugLayers.colour(kind))
							.withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/ocwo reservoirs info " + r.id()))
							.withHoverEvent(new net.minecraft.network.chat.HoverEvent.ShowText(Component.translatable("ocwo.reservoirs.list.hover"))));
			source.sendSuccess(() -> line, false);
		}
		if (p < pages) {
			Component next = Component.translatable("ocwo.reservoirs.list.next", p + 1).withStyle(st -> st.withUnderlined(true)
					.withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/ocwo reservoirs list " + (p + 1))));
			source.sendSuccess(() -> next, false);
		}
		return all.size();
	}

	/** Distance and direction (N, NE...) from a to b, in blocks. */
	private static Component distance(BlockPos a, BlockPos b) {
		int dx = b.getX() - a.getX(), dz = b.getZ() - a.getZ();
		long d = Math.round(Math.sqrt((double) dx * dx + (double) dz * dz));
		if (d < 2) return Component.literal("0");
		String[] dirs = {"s", "sw", "w", "nw", "n", "ne", "e", "se"};
		int i = (int) Math.floorMod(Math.round(Math.atan2(-dx, dz) / (Math.PI / 4)), 8);
		return Component.translatable("ocwo.reservoirs.distance", d, Component.translatable("ocwo.dir." + dirs[i]));
	}

	/** {@code /ocwo reservoirs info <id>}. */
	private static int reservoirInfo(CommandSourceStack source, long id) {
		ServerPlayer player = viewer(source);
		if (player == null) return 0;
		ServerLevel level = source.getLevel();
		var r = io.github.nagsfov.ocwo.cycle.SurfaceReservoirs.get(level).byId(id);
		if (r == null) {
			source.sendFailure(Component.translatable("ocwo.reservoirs.unknown", id));
			return 0;
		}
		for (String l : DebugLayers.describe(level, r)) {
			Component c = translated(l);
			source.sendSuccess(() -> c, false);
		}
		BlockPos where = io.github.nagsfov.ocwo.cycle.SurfaceReservoirs.somewhere(r);
		if (where != null) {
			var line = Component.translatable("ocwo.reservoirs.info.where", where.toShortString(), distance(player.blockPosition(), where), r.y0());
			if (mayTeleport(player)) line.append(" ").append(Component.translatable("ocwo.reservoirs.info.goto").withStyle(st -> st.withUnderlined(true)
					.withColor(0x55FF55).withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/ocwo reservoirs goto " + id))));
			source.sendSuccess(() -> line, false);
		}
		return 1;
	}

	/** {@code /ocwo reservoirs goto <id>}: to a surface block of the reservoir (operators or creative mode). */
	private static int gotoReservoir(CommandSourceStack source, long id) {
		ServerPlayer player = viewer(source);
		if (player == null) return 0;
		if (!mayTeleport(player)) {
			source.sendFailure(Component.translatable("ocwo.reservoirs.goto.denied"));
			return 0;
		}
		ServerLevel level = source.getLevel();
		var r = io.github.nagsfov.ocwo.cycle.SurfaceReservoirs.get(level).byId(id);
		BlockPos where = r == null ? null : io.github.nagsfov.ocwo.cycle.SurfaceReservoirs.somewhere(r);
		if (where == null) {
			source.sendFailure(Component.translatable("ocwo.reservoirs.unknown", id));
			return 0;
		}
		player.teleportTo(level, where.getX() + 0.5, where.getY() + 3, where.getZ() + 0.5, java.util.Set.of(), player.getYRot(), player.getXRot(), true);
		source.sendSuccess(() -> Component.translatable("ocwo.reservoirs.goto.done", id, where.toShortString()), false);
		return 1;
	}

	/** Operators (permission to cheat), or players in creative or spectator mode. */
	private static boolean mayTeleport(ServerPlayer player) {
		if (player.isCreative() || player.isSpectator()) return true;
		return Commands.hasPermission(Commands.LEVEL_GAMEMASTERS).test(player.createCommandSourceStack());
	}

	/** A line encoded like the F3 lines, as a chat component (translated by the client). */
	private static Component translated(String encoded) {
		String[] parts = encoded.split(String.valueOf(DebugPayload.SEP), -1);
		Object[] args = new Object[parts.length - 1];
		for (int i = 1; i < parts.length; i++)
			args[i - 1] = parts[i].startsWith(DebugPayload.KEY) ? Component.translatable(parts[i].substring(DebugPayload.KEY.length())) : parts[i];
		return Component.translatable(parts[0], args);
	}

	private static void refreshActive() {
		boolean a = false;
		for (int m : SUBSCRIBED.values()) a |= (m & DebugSubscribePayload.SIM) != 0;
		active = a;
	}

	/** Number of players currently receiving OCWO debug lines (tests). */
	public static int subscribers() {
		return SUBSCRIBED.size();
	}

	private static boolean mayUseSimulation(ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		if (!server.isDedicatedServer() && server.isSingleplayerOwner(player.nameAndId())) return true;
		return Commands.hasPermission(Commands.LEVEL_GAMEMASTERS).test(player.createCommandSourceStack());
	}

	/** Called every tick for each level, at the end of its fluid tick. */
	public static void tick(ServerLevel level) {
		if (!VIEWERS.isEmpty() && level.getGameTime() % VIEW_PERIOD == 0) {
			for (ServerPlayer player : level.players()) {
				if (!isViewing(player)) continue;
				if (!mayUseSimulation(player)) {
					setLayers(player, 0); // no longer an operator
					continue;
				}
				long t0 = System.nanoTime();
				DebugViewPayload view = view(level, player);
				viewNanos = System.nanoTime() - t0;
				var buf = io.netty.buffer.Unpooled.buffer();
				DebugViewPayload.STREAM_CODEC.encode(buf, view);
				viewBytes = buf.readableBytes();
				buf.release();
				Services.PLATFORM.sendDebugView(player, view);
			}
		}
		if (SUBSCRIBED.isEmpty() || level.getGameTime() % PERIOD != 0) return;
		if (level.getGameRules().get(GameRules.REDUCED_DEBUG_INFO)) return;
		for (ServerPlayer player : level.players()) {
			Integer mask = SUBSCRIBED.get(player.getUUID());
			if (mask == null) continue;
			Services.PLATFORM.sendDebug(player, build(level, player, mask));
		}
	}

	/** The lines for these groups (public for the tests). */
	public static DebugPayload build(ServerLevel level, ServerPlayer player, int mask) {
		List<String> head = new ArrayList<>(), block = new ArrayList<>(), sim = new ArrayList<>(), res = new ArrayList<>();
		if ((mask & DebugSubscribePayload.HEAD) != 0) headWater(level, player, head);
		if ((mask & DebugSubscribePayload.BLOCK) != 0) lookedAt(level, player, block);
		if ((mask & DebugSubscribePayload.SIM) != 0) {
			if (mayUseSimulation(player)) simulation(level, sim);
			else sim.add(line("ocwo.debug.sim.operators"));
		}
		if ((mask & DebugSubscribePayload.RESERVOIRS) != 0) {
			if (mayUseSimulation(player)) reservoirs(level, player, res);
			else res.add(line("ocwo.debug.res.operators"));
		}
		return new DebugPayload(head, block, sim, res);
	}

	// ------------------------------------------------------------------ content

	private static String fluidName(FluidState fs) {
		return BuiltInRegistries.FLUID.getKey(fs.getType()).getPath().replace("flowing_", "");
	}

	private static boolean inFluidLayer(ServerLevel level, BlockPos pos) {
		BlockState s = level.getBlockState(pos);
		return FluidUtils.isFluidStateOverrided(s) && FluidLayer.getFluidState(pos, level.getChunkAt(pos)) != null;
	}

	/** " (falling)", " (fluid layer)" as translated arguments, or "". */
	private static String flags(ServerLevel level, BlockPos pos, FluidState fs) {
		String f = "";
		if (PressureSearch.isFalling(fs)) f += key("ocwo.debug.flag.falling");
		if (inFluidLayer(level, pos)) f += (f.isEmpty() ? "" : "+") + key("ocwo.debug.flag.layer");
		if (io.github.nagsfov.ocwo.fluids.WaterRest.isResting(level, pos)) f += (f.isEmpty() ? "" : "+") + key("ocwo.debug.flag.resting");
		return f;
	}

	private static String num(double v) {
		return String.format(Locale.ROOT, "%.2f", v);
	}

	private static void headWater(ServerLevel level, ServerPlayer player, List<String> out) {
		Vec3 eye = player.getEyePosition();
		BlockPos pos = BlockPos.containing(eye);
		if (io.github.nagsfov.ocwo.fluids.WaterRest.enabled(level)) {
			var ledger = io.github.nagsfov.ocwo.fluids.WaterReserves.get(level);
			out.add(line("ocwo.debug.head.reserve", ledger.reserve(level, pos), levels(ledger.clouds(pos))));
		}
		FluidState fs = level.getFluidState(pos);
		if (fs.isEmpty() || !(fs.getType() instanceof FlowingFluid)) {
			out.add(line("ocwo.debug.head.none"));
			return;
		}
		out.add(line("ocwo.debug.head.fluid", fluidName(fs), fs.getAmount(), flags(level, pos, fs)));
		PressureSearch.Inspection in = CustomFluidTicks.get(level).bodies().inspect(pos);
		double depth = Math.max(0, in.highHeight() - eye.y * FluidUtils.MAX_LEVEL);
		out.add(line("ocwo.debug.head.pressure", num(depth / FluidUtils.MAX_LEVEL), String.format(Locale.ROOT, "%.0f", depth),
				num(in.highHeight() / (double) FluidUtils.MAX_LEVEL)));
		if (!in.complete()) out.add(line("ocwo.debug.body.incomplete", in.columns()));
		else if (in.balanced()) out.add(line("ocwo.debug.body.balanced", in.columns()));
		else out.add(line("ocwo.debug.body.pending", num(in.lowHeight() / (double) FluidUtils.MAX_LEVEL), in.columns()));
	}

	private static void lookedAt(ServerLevel level, ServerPlayer player, List<String> out) {
		Vec3 eye = player.getEyePosition();
		Vec3 end = eye.add(player.getViewVector(1.0F).scale(REACH));
		BlockHitResult water = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, player));
		BlockHitResult hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
		if (water.getType() == HitResult.Type.BLOCK && !water.getBlockPos().equals(hit.getBlockPos())) {
			BlockPos wp = water.getBlockPos();
			FluidState wfs = level.getFluidState(wp);
			if (!wfs.isEmpty()) out.add(line("ocwo.debug.block.water", wp.toShortString(), fluidName(wfs), wfs.getAmount(), flags(level, wp, wfs)));
		}
		if (hit.getType() != HitResult.Type.BLOCK) {
			out.add(line("ocwo.debug.block.none"));
			return;
		}
		BlockPos pos = hit.getBlockPos();
		BlockState state = level.getBlockState(pos);
		MoistureSimulation sim = CustomFluidTicks.get(level).moisture();
		String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
		String orient = "";
		if (state.hasProperty(BlockStateProperties.AXIS)) orient = state.getValue(BlockStateProperties.AXIS).getName();
		else if (state.hasProperty(BlockStateProperties.FACING)) orient = state.getValue(BlockStateProperties.FACING).getName();
		out.add(line(orient.isEmpty() ? "ocwo.debug.block.id" : "ocwo.debug.block.id_axis", id, pos.toShortString(), orient));
		FluidState inner = level.getFluidState(pos);
		if (!inner.isEmpty()) out.add(line("ocwo.debug.block.inner", inner.getAmount(), flags(level, pos, inner)));
		MoistureProps props = MoistureData.get(state);
		int units = sim.units(pos);
		if (io.github.nagsfov.ocwo.sponge.OcwoSponges.isAnySponge(state)) {
			// a sponge is a bucket: its fill level in whole levels, not a moisture
			out.add(line("ocwo.debug.block.sponge_fill",
					io.github.nagsfov.ocwo.sponge.SpongeLogic.poolUnits(level, pos) / Moisture.UNITS_PER_LEVEL,
					io.github.nagsfov.ocwo.sponge.SpongeLogic.poolCapacity(level, pos) / Moisture.UNITS_PER_LEVEL));
			return;
		}
		if (props == null || !props.holdsMoisture()) {
			out.add(props == null ? line("ocwo.debug.block.no_moisture") : line("ocwo.debug.block.no_moisture_material", props.material()));
			if (units > 0) out.add(line("ocwo.debug.block.pending_release", units));
			return;
		}
		int cap = props.capacity();
		Moisture.Stage stage = Moisture.Stage.of(units, cap);
		out.add(line(props.retains() ? "ocwo.debug.block.material_retains" : "ocwo.debug.block.material", props.material()));
		out.add(line("ocwo.debug.block.moisture", units, cap, num(units / (double) Moisture.UNITS_PER_LEVEL),
				cap / Moisture.UNITS_PER_LEVEL, 100 * units / cap, key("ocwo.debug.stage." + stage.id)));
		out.add(line("ocwo.debug.block.permeability",
				props.permeability(state, Direction.DOWN), props.permeability(state, Direction.UP),
				props.permeability(state, Direction.NORTH), props.permeability(state, Direction.SOUTH),
				props.permeability(state, Direction.EAST), props.permeability(state, Direction.WEST)));
		if (props.fixedWater() > 0) out.add(line("ocwo.debug.block.fixed_water", props.fixedWater(),
				String.format(Locale.ROOT, "%.1f", props.fixedWater() / (double) Moisture.UNITS_PER_LEVEL)));
		if (props.transformTo() != null) out.add(line("ocwo.debug.block.transform",
				BuiltInRegistries.BLOCK.getKey(props.transformTo()).toString(), key("ocwo.debug.stage." + props.transformStage().id)));
		if (props.revertTo() != null) out.add(line("ocwo.debug.block.revert",
				BuiltInRegistries.BLOCK.getKey(props.revertTo()).toString(), key("ocwo.debug.stage." + props.revertStage().id)));
		if (sim.isSealed(pos)) out.add(line("ocwo.debug.block.sealed"));
		out.add(line(sim.isActive(pos) ? "ocwo.debug.block.active" : "ocwo.debug.block.idle"));
	}

	private static void simulation(ServerLevel level, List<String> out) {
		CustomFluidTicks ticks = CustomFluidTicks.get(level);
		var rules = level.getGameRules();
		out.add(line("ocwo.debug.sim.cost", num(ticks.debugTotalMillis()), num(ticks.debugFlowMillis()),
				num(ticks.debugPressureMillis()), num(ticks.debugMoistureMillis())));
		out.add(line("ocwo.debug.sim.queues", ticks.moisture().activeCount(), ticks.pressureQueueSize()));
		out.add(line("ocwo.debug.sim.mspt", String.format(Locale.ROOT, "%.1f", level.getServer().getAverageTickTimeNanos() / 1e6)));
		WaterBodies b = ticks.bodies();
		out.add(line("ocwo.debug.sim.quotas", b.distance(), b.bodyCount(), b.columnCount()));
		out.add(line("ocwo.debug.sim.limits", b.lastBodiesWorked, b.lastTransfers, ticks.lastDeferred(),
				rules.get(OcwoFluidGameRules.PRESSURE_FLOW_MAX)));
	}

	// ------------------------------------------------------------------ reservoirs

	/**
	 * The reservoirs group: the body of water looked at (or around the player) as a reservoir (06, "Réservoirs
	 * abstraits"), the zone (reserve, clouds, sources) and the saturated ground looked at with its outlet (03, "Sources
	 * de zone").
	 */
	/** The lines of the reservoirs group, whoever asks (public for the tests; the group itself is for operators). */
	public static List<String> reservoirLines(ServerLevel level, ServerPlayer player) {
		List<String> out = new ArrayList<>();
		reservoirs(level, player, out);
		return out;
	}

	private static void reservoirs(ServerLevel level, ServerPlayer player, List<String> out) {
		Vec3 eye = player.getEyePosition();
		Vec3 end = eye.add(player.getViewVector(1.0F).scale(RESERVOIR_REACH));
		BlockHitResult water = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, player));
		BlockHitResult ground = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
		BlockPos wp = null;
		if (water.getType() == HitResult.Type.BLOCK && !level.getFluidState(water.getBlockPos()).isEmpty()) wp = water.getBlockPos();
		else if (!level.getFluidState(BlockPos.containing(eye)).isEmpty()) wp = BlockPos.containing(eye);
		else if (!level.getFluidState(player.blockPosition()).isEmpty()) wp = player.blockPosition();
		if (wp == null) {
			out.add(line("ocwo.debug.res.body.none", (int) RESERVOIR_REACH));
		} else {
			FluidState fs = level.getFluidState(wp);
			var in = io.github.nagsfov.ocwo.fluids.WaterReservoirs.inspect(level, wp, fs.getType(), 0);
			switch (in.kind()) {
				case RESERVOIR -> out.add(line(in.surface() >= io.github.nagsfov.ocwo.fluids.WaterReservoirs.MAX_SURFACE
								? "ocwo.debug.res.body.reservoir_big" : "ocwo.debug.res.body.reservoir",
						in.surface(), in.canGoDown(), in.minY(), in.maxY()));
				case SMALL -> out.add(line("ocwo.debug.res.body.small", io.github.nagsfov.ocwo.fluids.WaterReservoirs.minBlocks(level)));
				case NO_SURFACE -> out.add(line("ocwo.debug.res.body.no_surface"));
				case NONE -> out.add(line("ocwo.debug.res.body.changed"));
			}
			// the large reservoir (sea or lake managed as a whole, 07 rules 2 to 5)
			var large = io.github.nagsfov.ocwo.cycle.SurfaceReservoirs.get(level).reservoirOf(wp);
			if (large == null) out.add(line("ocwo.debug.res.large.none"));
			else out.add(line("ocwo.debug.res.large", large.surface(), large.chunks(),
					key(large.closed() ? "ocwo.debug.res.large.closed" : "ocwo.debug.res.large.open"),
					String.format(Locale.ROOT, "%+.2f", large.stock() / (double) io.github.nagsfov.ocwo.cycle.SurfaceReservoirs.U),
					String.format(Locale.ROOT, "%+d", large.levelOffset()),
					large.surface() >= io.github.nagsfov.ocwo.cycle.SurfaceReservoirs.minSurface(level) ? key("ocwo.debug.res.large.big") : key("ocwo.debug.res.large.small")));
		}
		// the zone of the player
		BlockPos at = player.blockPosition();
		var ledger = io.github.nagsfov.ocwo.fluids.WaterReserves.get(level);
		long zone = io.github.nagsfov.ocwo.fluids.WaterReserves.zone(at);
		var sources = ledger.sourcesOf(zone);
		out.add(line("ocwo.debug.res.zone", io.github.nagsfov.ocwo.fluids.WaterReserves.zoneX(zone), io.github.nagsfov.ocwo.fluids.WaterReserves.zoneZ(zone),
				levels(ledger.reserveUnits(level, at)), levels(ledger.clouds(at)), sources.size()));
		BlockPos nearest = null;
		double best = Double.MAX_VALUE;
		for (int i = 0; i < sources.size(); i++) {
			BlockPos s = BlockPos.of(sources.getLong(i));
			double d = s.distSqr(at);
			if (d < best) {
				best = d;
				nearest = s;
			}
		}
		if (nearest == null) out.add(line("ocwo.debug.res.source.none"));
		else out.add(line("ocwo.debug.res.source", nearest.toShortString(), String.format(Locale.ROOT, "%.0f", Math.sqrt(best))));
		// the saturated ground looked at, its cluster and outlet
		if (ground.getType() == HitResult.Type.BLOCK) {
			MoistureProps gp = MoistureData.get(level.getBlockState(ground.getBlockPos()));
			if (gp != null && gp.holdsMoisture()) out.add(line("ocwo.debug.res.sealed",
					key(CustomFluidTicks.get(level).moisture().isSealed(ground.getBlockPos()) ? "ocwo.debug.res.sealed.yes" : "ocwo.debug.res.sealed.no")));
			var cluster = CustomFluidTicks.get(level).moisture().inspectCluster(ground.getBlockPos());
			if (cluster == null) out.add(line("ocwo.debug.res.cluster.none"));
			else out.add(line("ocwo.debug.res.cluster", cluster.blocks(), cluster.more() ? "+" : "",
					cluster.outlet() == null ? key("ocwo.debug.res.no_outlet") : cluster.outlet().toShortString()));
		}
		out.add(line(isViewing(player) ? "ocwo.debug.res.view.on" : "ocwo.debug.res.view.off"));
		if (isViewing(player)) out.add(line("ocwo.debug.res.view.cost", String.format(Locale.ROOT, "%.2f", viewNanos / 1e6), viewBytes / 1024));
	}
}
