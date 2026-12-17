package io.github.nagsfov.ocwo;

import io.github.nagsfov.ocwo.client.debug.OcwoDebugEntries;
import io.github.nagsfov.ocwo.client.debug.DebugView;
import io.github.nagsfov.ocwo.client.moisture.ClientWetness;
import io.github.nagsfov.ocwo.debug.DebugPayload;
import io.github.nagsfov.ocwo.debug.DebugSubscribePayload;
import io.github.nagsfov.ocwo.debug.DebugViewPayload;
import io.github.nagsfov.ocwo.moisture.WetBlocksPayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

public class OcwoFabricClient implements ClientModInitializer {

	/** Groups the server was last told about (see DebugSubscribePayload). */
	private static int sentMask;
	/** Key of the OCWO map (M by default). */
	private static net.minecraft.client.KeyMapping mapKey;

	@Override
	public void onInitializeClient() {
		Ocwo.initClient();
		if (!OcwoBootConfig.INSTANCE.isFluidPhysicsEnabled()) return;
		// OCWO lines of the F3 debug screen
		OcwoDebugEntries.register();
		ClientPlayNetworking.registerGlobalReceiver(DebugPayload.TYPE, (payload, context) -> OcwoDebugEntries.receive(payload));
		// debug layers in the world (/ocwo debug <layer>)
		ClientPlayNetworking.registerGlobalReceiver(DebugViewPayload.TYPE, (payload, context) -> DebugView.receive(payload));
		// the OCWO map, seen from above (its key; the server answers operators only)
		ClientPlayNetworking.registerGlobalReceiver(io.github.nagsfov.ocwo.debug.DebugMapPayload.TYPE,
				(payload, context) -> io.github.nagsfov.ocwo.client.debug.OcwoMapScreen.receive(payload));
		mapKey = net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper.registerKeyMapping(new net.minecraft.client.KeyMapping("key.ocwo.map",
				com.mojang.blaze3d.platform.InputConstants.Type.KEYBOARD, com.mojang.blaze3d.platform.InputConstants.KEY_M,
				net.minecraft.client.KeyMapping.Category.register(net.minecraft.resources.Identifier.fromNamespaceAndPath(Ocwo.MOD_ID, "ocwo"))));
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (mapKey.consumeClick()) {
				if (client.gui.screen() != null || client.player == null) continue;
				if (!ClientPlayNetworking.canSend(io.github.nagsfov.ocwo.debug.DebugMapPayload.Request.TYPE)) {
					client.player.sendOverlayMessage(net.minecraft.network.chat.Component.translatable("ocwo.map.no_server"));
					continue;
				}
				client.gui.setScreen(new io.github.nagsfov.ocwo.client.debug.OcwoMapScreen(ClientPlayNetworking::send));
			}
		});
		// darkening of wet blocks: the steps sent by the server, forgotten with their chunk
		ClientPlayNetworking.registerGlobalReceiver(WetBlocksPayload.TYPE, (payload, context) -> ClientWetness.receive(payload));
		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents.CHUNK_UNLOAD.register(
				(level, chunk) -> ClientWetness.dropChunk(chunk.getPos().x(), chunk.getPos().z()));
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
			sentMask = 0;
			OcwoDebugEntries.reset();
			DebugView.reset();
			io.github.nagsfov.ocwo.client.debug.OcwoMapScreen.reset();
			ClientWetness.clear();
		});
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
			sentMask = 0;
			OcwoDebugEntries.reset();
			DebugView.reset();
			io.github.nagsfov.ocwo.client.debug.OcwoMapScreen.reset();
			ClientWetness.clear();
		});
		ClientTickEvents.END_CLIENT_TICK.register(DebugView::tick);
		// ask the server for the lines only while F3 shows an OCWO entry
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			int mask = OcwoDebugEntries.currentMask(client);
			if (mask == sentMask || !ClientPlayNetworking.canSend(DebugSubscribePayload.TYPE)) return;
			sentMask = mask;
			if (mask == 0) OcwoDebugEntries.reset();
			ClientPlayNetworking.send(new DebugSubscribePayload(mask));
		});
	}
}
