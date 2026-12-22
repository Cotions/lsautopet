package dev.lsautopet.mixin;

import dev.lsautopet.AutoPet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps the /pets menu off your screen while Auto Pet swaps. Runs only on the game thread. */
@Mixin(ClientPacketListener.class)
public abstract class OpenMenu {
	@Inject(method = "handleOpenScreen", at = @At("HEAD"), cancellable = true)
	private void lsautopet$openScreen(ClientboundOpenScreenPacket packet, CallbackInfo ci) {
		if (!Minecraft.getInstance().isSameThread()) return;
		if (AutoPet.onOpenScreen(packet.getType(), packet.getContainerId(), packet.getTitle())) ci.cancel();
	}
}
