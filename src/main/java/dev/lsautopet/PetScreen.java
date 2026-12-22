package dev.lsautopet;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** /autopet: on/off, which pet for bosses, which pet after, which pet while AFK. */
public final class PetScreen extends Screen {
	private final Screen parent;

	public PetScreen(Screen parent) {
		super(Component.literal("LS Auto Pet"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		AutoPet.Config c = AutoPet.cfg;
		int w = 260, x = this.width / 2 - w / 2, y = Math.max(10, this.height / 2 - 115);

		addRenderableWidget(new StringWidget(x, y, w, 12, Component.literal("LS Auto Pet"), this.font));
		y += 16;
		addRenderableWidget(new StringWidget(x, y, w, 12,
				Component.literal("Wearing now: " + AutoPet.nice(c.current.isEmpty() ? "unknown" : c.current)), this.font));
		y += 18;

		addRenderableWidget(Button.builder(onOff(), b -> {
			c.enabled = !c.enabled;
			AutoPet.save();
			b.setMessage(onOff());
		}).bounds(x, y, w, 20).build());
		y += 24;

		addRenderableWidget(Button.builder(Component.literal("Boss pet: " + AutoPet.nice(c.bossPet.isEmpty() ? "pick one" : c.bossPet)), b -> {
			c.bossPet = next(c.bossPet, false);
			AutoPet.save();
			b.setMessage(Component.literal("Boss pet: " + AutoPet.nice(c.bossPet.isEmpty() ? "pick one" : c.bossPet)));
		}).bounds(x, y, w, 20).build());
		y += 24;

		addRenderableWidget(Button.builder(afterLabel(), b -> {
			c.normalPet = next(c.normalPet, true);
			AutoPet.save();
			b.setMessage(afterLabel());
		}).bounds(x, y, w, 20).build());
		y += 24;

		addRenderableWidget(Button.builder(afkLabel(), b -> {
			c.afkPet = next(c.afkPet, true);
			AutoPet.save();
			b.setMessage(afkLabel());
		}).bounds(x, y, w - 74, 20).build());
		addRenderableWidget(Button.builder(minutesLabel(), b -> {
			c.afkMinutes = c.afkMinutes < 2 ? 2 : c.afkMinutes < 5 ? 5 : c.afkMinutes < 10 ? 10 : 1;
			AutoPet.save();
			b.setMessage(minutesLabel());
		}).bounds(x + w - 70, y, 70, 20).build());
		y += 24;

		addRenderableWidget(Button.builder(Component.literal("Test: put boss pet on now"), b -> {
			if (c.bossPet.isEmpty()) {
				AutoPet.say("Pick a boss pet first.");
			} else {
				onClose();
				AutoPet.start(c.bossPet, "test button");
			}
		}).bounds(x, y, w, 20).build());
		y += 28;

		String hint = c.known.isEmpty()
				? "Open /pets once so the mod learns your pets."
				: "Click a button to cycle. Missing a pet? Open its page in /pets.";
		addRenderableWidget(new StringWidget(x, y, w, 12, Component.literal(hint), this.font));
		y += 18;

		addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose()).bounds(this.width / 2 - 50, y, 100, 20).build());
	}

	private static Component onOff() {
		return Component.literal("Auto swap at bosses: " + (AutoPet.cfg.enabled ? "ON" : "OFF"));
	}

	private static Component afterLabel() {
		String p = AutoPet.cfg.normalPet;
		return Component.literal("Mining pet (after the fight): " + (p.isEmpty() ? "the one I had before" : AutoPet.nice(p)));
	}

	private static Component afkLabel() {
		String p = AutoPet.cfg.afkPet;
		return Component.literal("AFK pet: " + (p.isEmpty() ? "OFF" : AutoPet.nice(p)));
	}

	private static Component minutesLabel() {
		return Component.literal("after " + AutoPet.cfg.afkMinutes + " min");
	}

	/** Cycles through known pets ("" = none / previous). */
	private static String next(String cur, boolean allowEmpty) {
		List<String> list = new ArrayList<>();
		if (allowEmpty) list.add("");
		for (String p : AutoPet.cfg.known) {
			// Buttons of the /pets menu that got remembered as pets.
			if (!p.equals("rename pet") && !p.equals("pet trails") && !p.startsWith("pets collected")) list.add(p);
		}
		if (list.isEmpty()) return cur;
		int i = list.indexOf(cur);
		return list.get((i + 1) % list.size());
	}

	@Override
	public void onClose() {
		this.minecraft.gui.setScreen(parent);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
