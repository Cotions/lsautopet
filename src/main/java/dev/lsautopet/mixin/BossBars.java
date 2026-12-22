package dev.lsautopet.mixin;

import java.util.Map;
import java.util.UUID;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.components.LerpingBossEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Read-only access to the boss bars at the top of the screen. */
@Mixin(BossHealthOverlay.class)
public interface BossBars {
	@Accessor("events")
	Map<UUID, LerpingBossEvent> lsautopet$events();
}
