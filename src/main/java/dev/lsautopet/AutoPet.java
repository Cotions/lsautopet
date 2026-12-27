package dev.lsautopet;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.lsautopet.mixin.BossBars;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Does one thing: when you're in a LightSkies boss arena and the boss is about to spawn (or its health bar shows up),
 * it opens /pets without showing it, clicks your boss pet, and closes the menu. When the boss is dead, or you go back to mining, it puts your normal pet back (see Fight).
 * Settings: /autopet
 */
public final class AutoPet implements ClientModInitializer {
	static final Logger LOG = LoggerFactory.getLogger("lsautopet");

	/** Saved settings. */
	static final class Config {
		boolean enabled = true;
		/** e.g. "halo pet" (lowercase, no tier). Empty = not chosen yet. */
		String bossPet = "";
		/** Pet to put back after the fight. Empty = whichever pet you had before. */
		String normalPet = "";
		/** Pets seen in your /pets menu, for the settings screen. */
		List<String> known = new ArrayList<>();
		/** Last pet the server said you equipped. */
		String current = "";
		/** Bosses not built in learned from "[Bosses] X has spawned in the Y!". */
		List<String> extraBosses = new ArrayList<>();
		/** Pet to wear while you're AFK. Empty = off. */
		String afkPet = "";
		int afkMinutes = 2;
		/** Pet to put back when you return from AFK. Saved in case the game closes meanwhile. */
		String afkOwed = "";
	}

	static Config cfg = new Config();

	private static final String[] BOSSES = {
		"witch queen", "black widow", "sunken admiral", "archangel michael", "archangel lucifer", "fire dragon",
		"glacial golem", // the giant in Frozen: its spawn is only announced to players in Frozen
		"krampus"
	};
	private static final Pattern EQUIPPED = Pattern.compile("you equipped (.+?)!\\s*$");
	private static final Pattern SPAWNED = Pattern.compile("^\\[bosses\\] • (.+?) has spawned in the ");
	private static final Pattern SLAIN = Pattern.compile("^(.+?) has been slain!");
	private static final Pattern COMBAT = Pattern.compile("^combat! (\\d+) second");
	private static final Pattern TIER = Pattern.compile("\\s*\\[tier\\s*\\d+\\]|\\s*\\(level\\s*\\d+\\)|\\s*lvl\\.?\\s*\\d+");

	/** Floating text over each boss altar: "Spawning in: 4m 59s", "Spawning in: 9s". */
	private static final Pattern COUNTDOWN = Pattern.compile("spawning in:?\\s*(?:(\\d+)h)?\\s*(?:(\\d+)m)?\\s*(?:(\\d+)s)?");
	/** Closer than this to the altar's countdown = in the arena. */
	private static final double ARENA_BLOCKS = 48;
	/** Boss pet goes on when this many seconds are left (or when you walk in, if it's less by then). */
	private static final int EARLY_SEC = 30;
	private static final int SCAN_TICKS = 5;
	private static int scanTick;
	private static boolean spawnSoon;

	// Fight state.
	private static final Fight fight = new Fight();
	private static String before = "";
	private static final Afk afk = new Afk();
	private static Screen inputScreen;
	private static double mouseX, mouseY;
	private static boolean wasFocused;
	/** Server combat tag duration (12s gives a small margin over the 10s tag). */
	private static final long COMBAT_MS = 12_000;
	/** The server refuses /pets in combat: don't send it before this time. */
	private static long combatUntil;
	/** The sidebar (where your credits are) shows a combat line right now. */
	private static boolean sidebarCombat;
	private static String sidebarCombatLine = "";
	/** Sidebar written to the log after a refusal it didn't explain (once per connection). */
	private static boolean sidebarLogged;
	private static int sidebarTick;
	private static String loggedBars = "";
	/** The normal pet was being put on when another boss showed up: look again when that's done. */
	private static boolean recheck;

	// One swap at a time.
	private enum Stage { WAIT_SCREEN_FREE, WAIT_MENU, WAIT_EQUIP }
	private static String target;
	private static Stage stage;
	private static long stageAt, retryAt;
	private static int tries;
	private static boolean reclicked;
	private static int clickedSlot = -1;

	// Looking through the pages of /pets.
	/** The menu's next page button, by name ("next page", "next", "page 2", an arrow). */
	private static final Pattern NEXT_NAME = Pattern.compile("(?:.*\\bnext page\\b.*|\\W*next\\W*|(?:go to )?page (\\d+)|[→»›>]+)");
	/** A page must look the same for this many ticks before we decide the pet isn't on it. */
	private static final int SETTLED_TICKS = 3;
	private static final int MAX_PAGES = 8;
	/** Pages already looked at in this menu. */
	private static final List<List<String>> pagesSeen = new ArrayList<>();
	private static List<String> pageNow = List.of();
	private static int settled;

	/** The /pets menu we asked for. It's a real open menu, but no screen is shown for it. */
	private static AbstractContainerMenu hidden;
	/** The server opens /pets again right after a pet change: refuse that one too, until this time. */
	private static long sweepUntil;
	private static final long SWEEP_MS = 2_000;

	private static boolean openSettings;

	@Override
	public void onInitializeClient() {
		load();
		ClientTickEvents.END_CLIENT_TICK.register(AutoPet::tick);
		ClientReceiveMessageEvents.GAME.register((msg, overlay) -> {
			if (overlay) onActionBar(norm(msg.getString()));
			else onChat(msg.getString());
		});
		ClientPlayConnectionEvents.JOIN.register((h, s, mc) -> reset());
		AttackEntityCallback.EVENT.register((player, level, hand, entity, hit) -> {
			if (level.isClientSide()) combatUntil = Math.max(combatUntil, System.currentTimeMillis() + COMBAT_MS);
			return InteractionResult.PASS;
		});
		ClientCommandRegistrationCallback.EVENT.register((d, ctx) -> d.register(ClientCommands.literal("autopet").executes(c -> {
			openSettings = true; // the chat screen closes after the command: open on the next tick
			return 1;
		})));
	}

	// ---------------------------------------------------------------- chat

	private static void onActionBar(String n) {
		Matcher m = COMBAT.matcher(n);
		if (m.find()) combatUntil = System.currentTimeMillis() + Math.min(Integer.parseInt(m.group(1)), 30) * 1000L + 500;
		else if (n.startsWith("combat!") && n.contains("safely log out")) combatUntil = 0;
	}

	private static void onChat(String raw) {
		String n = norm(raw);
		if (n.contains("you can't use commands in combat")) {
			long now = System.currentTimeMillis();
			if (!sidebarCombat && !sidebarLogged) {
				// We thought you were out of combat: keep the sidebar so the combat line's wording can be checked.
				sidebarLogged = true;
				LOG.info("[lsautopet] refused in combat, sidebar shows: {}", sidebarLines(Minecraft.getInstance()));
			}
			combatUntil = Math.max(combatUntil, now + COMBAT_MS);
			if (target != null && stage == Stage.WAIT_MENU && hidden == null) {
				if (target.equals(cfg.bossPet)) {
					// Already in combat fighting the boss: can't swap mid-fight, so stop retrying until the fight ends.
					LOG.info("[lsautopet] in combat during boss fight, skipping boss pet swap");
					stopSwap();
				} else {
					// Wait for combat to end before swapping back to the normal/AFK pet; doesn't count as a try.
					tries--;
					stage = Stage.WAIT_SCREEN_FREE;
					stageAt = now;
				}
			}
			return;
		}
		Matcher m = EQUIPPED.matcher(n);
		if (m.find()) {
			cfg.current = petKey(m.group(1));
			remember(List.of(cfg.current));
			save();
			// You picked a pet yourself while an AFK swap was still waiting to start: keep yours.
			if (target != null && stage == Stage.WAIT_SCREEN_FREE && !target.equals(cfg.bossPet)
					&& !cfg.current.equals(cfg.bossPet) && !cfg.current.equals(cfg.afkPet) && !cfg.current.equals(target)) stopSwap();
			return;
		}
		if (n.contains("you unequipped your pet")) {
			cfg.current = "";
			save();
			onUnequipWhileSwapping(Minecraft.getInstance());
			return;
		}
		// The boss died: Halo's extra roll comes with this line.
		for (String line : n.split("\n")) {
			Matcher sp = SPAWNED.matcher(line.trim());
			if (sp.find() && !isBoss(sp.group(1).trim())) {
				cfg.extraBosses.add(sp.group(1).trim());
				save();
				LOG.info("[lsautopet] learned new boss: {}", sp.group(1).trim());
			}
			Matcher s = SLAIN.matcher(line.trim());
			if (s.find() && isBoss(s.group(1))) fight.onSlain(boss(s.group(1)), System.currentTimeMillis());
		}
		// While we're swapping, keep any other pet-related server reply in the log (helps if the menu changes).
		if (target != null && n.contains("pet")) LOG.info("[lsautopet] server: {}", raw.replace('\n', ' '));
	}

	// ---------------------------------------------------------------- tick

	private static void tick(Minecraft mc) {
		if (openSettings) {
			openSettings = false;
			mc.gui.setScreen(new PetScreen(null));
		}
		if (mc.player == null || mc.level == null) return;
		long now = System.currentTimeMillis();
		if (mc.player.hurtTime > 0) combatUntil = Math.max(combatUntil, now + COMBAT_MS);
		if (++sidebarTick % 5 == 0) readSidebarCombat(mc);

		if (input(mc)) afk.onInput(now);
		long afkMs = cfg.afkMinutes * 60_000L;

		if (!cfg.enabled || cfg.bossPet.isEmpty()) fight.stop();
		else switch (fight.tick(now, bossBars(mc), mining(mc), spawnSoon(mc))) {
			case BOSS_PET -> {
				// The AFK pet isn't the one to put back after the fight.
				boolean afkSwapped = !afk.owed.isEmpty() && !afk.owed.equals(cfg.bossPet);
				if (afkSwapped) before = afk.owed;
				if (cfg.current.equals(cfg.bossPet)) {
					// Another boss showed up before the normal pet went back on: keep the boss pet.
					if (target != null && !target.equals(cfg.bossPet)) {
						if (stage == Stage.WAIT_EQUIP) recheck = true; // already clicked: let it finish, then swap again
						else stopSwap();
					}
				} else {
					if (target == null || !target.equals(cfg.bossPet)) {
						// If we're already in combat when the boss bar appears, don't start a swap that will be refused.
						if (sidebarCombat || now < combatUntil || mc.player.hurtTime > 0) {
							LOG.info("[lsautopet] already in combat, skipping boss pet swap");
						} else {
							if (!afkSwapped) before = cfg.current;
							start(cfg.bossPet, spawnSoon ? "boss about to spawn" : "boss nearby");
						}
					}
				}
			}
			case NORMAL_PET -> {
				String back = !cfg.normalPet.isEmpty() ? cfg.normalPet : before;
				if (!cfg.afkPet.isEmpty() && !back.isEmpty() && onLightSkies(mc) && afk.away(now, afkMs)) {
					afk.afterFight(back);
					back = cfg.afkPet;
				}
				if (!back.isEmpty() && !back.equals(cfg.current)) start(back, "fight over");
				else if (target != null && target.equals(cfg.bossPet)) stopSwap(); // never got it on: don't put it on now
			}
			case NONE -> {}
		}

		if (recheck && target == null) {
			recheck = false;
			if (fight.near() && !cfg.current.equals(cfg.bossPet)) start(cfg.bossPet, "another boss nearby");
		}

		tickAfk(mc, now, afkMs);

		if (target != null) runSwap(mc, now);
		else learnFromOpenMenu(mc);
	}

	private static void tickAfk(Minecraft mc, long now, long afkMs) {
		if (!onLightSkies(mc)) return;
		// Back before the AFK pet was clicked: forget that swap. If it was clicked, let it finish, then swap back.
		if (afk.restoring() && target != null && target.equals(cfg.afkPet) && stage != Stage.WAIT_EQUIP && !fight.near()) stopSwap();
		// The boss pet can still be on from a fight you left: put the mining pet back, not that one.
		String putBack = cfg.current;
		if (fight.active && cfg.current.equals(cfg.bossPet)) {
			if (!cfg.normalPet.isEmpty()) putBack = cfg.normalPet;
			else if (!before.isEmpty()) putBack = before;
		}
		if (putBack.isEmpty()) putBack = cfg.normalPet;
		String pet = afk.tick(now, afkMs, cfg.afkPet, cfg.current, putBack, target != null, fight.near());
		if (pet != null) start(pet, pet.equals(cfg.afkPet) ? "you're AFK" : "back from AFK");
		if (!afk.owed.equals(cfg.afkOwed)) {
			cfg.afkOwed = afk.owed;
			save();
		}
	}

	/** You pressed a game key, or moved the mouse in this window. Camera turns by the server or other mods don't count. */
	private static boolean input(Minecraft mc) {
		boolean focused = mc.isWindowActive();
		Screen screen = mc.gui.screen();
		double x = mc.mouseHandler.getScaledXPos(mc.getWindow()), y = mc.mouseHandler.getScaledYPos(mc.getWindow());
		// Opening or closing a screen moves the pointer by itself.
		boolean moved = focused && wasFocused && screen == inputScreen && (x != mouseX || y != mouseY);
		wasFocused = focused;
		inputScreen = screen;
		mouseX = x;
		mouseY = y;
		var o = mc.options;
		return moved || o.keyUp.isDown() || o.keyDown.isDown() || o.keyLeft.isDown() || o.keyRight.isDown()
				|| o.keyJump.isDown() || o.keyShift.isDown() || o.keyAttack.isDown() || o.keyUse.isDown();
	}

	private static boolean onLightSkies(Minecraft mc) {
		var server = mc.getCurrentServer();
		return server != null && server.ip != null && server.ip.toLowerCase(Locale.ROOT).contains("lightskies");
	}

	private static List<Fight.Bar> bossBars(Minecraft mc) {
		List<Fight.Bar> bars = new ArrayList<>();
		StringBuilder names = new StringBuilder();
		((BossBars) mc.gui.hud.getBossOverlay()).lsautopet$events().forEach((id, ev) -> {
			String boss = boss(norm(ev.getName().getString()));
			if (boss == null) return;
			bars.add(new Fight.Bar(id, boss, ev.getProgress()));
			names.append(' ').append(boss).append('#').append(id.toString(), 0, 4);
		});
		if (!names.toString().equals(loggedBars)) {
			loggedBars = names.toString();
			LOG.info("[lsautopet] boss bars:{}", loggedBars.isEmpty() ? " none" : loggedBars);
		}
		return bars;
	}

	/** You're in a boss arena and its countdown is almost over. Only reads text the game already loaded around you. */
	private static boolean spawnSoon(Minecraft mc) {
		if (++scanTick % SCAN_TICKS != 0) return spawnSoon;
		boolean soon = false;
		for (Entity e : mc.level.entitiesForRendering()) {
			if (!(e instanceof Display.TextDisplay text) || e.distanceToSqr(mc.player) > ARENA_BLOCKS * ARENA_BLOCKS) continue;
			int left = countdown(norm(text.getText().getString()));
			if (left < 0 || left > EARLY_SEC) continue;
			soon = true;
			if (!spawnSoon) LOG.info("[lsautopet] in the arena, boss in {}s, altar {} blocks away", left, Math.round(e.distanceTo(mc.player)));
			break;
		}
		return spawnSoon = soon;
	}

	/** Seconds left in "spawning in: 1m 5s", or -1 if this text isn't a countdown. */
	static int countdown(String n) {
		Matcher m = COUNTDOWN.matcher(n);
		if (!m.find() || m.group(1) == null && m.group(2) == null && m.group(3) == null) return -1;
		return num(m.group(1)) * 3600 + num(m.group(2)) * 60 + num(m.group(3));
	}

	private static int num(String s) {
		return s == null ? 0 : Integer.parseInt(s);
	}

	/**
	 * In combat per the sidebar: "In Combat", or a combat line with a value that isn't "none" or 0 ("Combat: 12s").
	 * A bare "COMBAT" doesn't count: it's the title above Kills / Mob Kills / Deaths and is always there.
	 * When the line goes away, combat is over: swap straight away instead of waiting for the next try.
	 */
	private static void readSidebarCombat(Minecraft mc) {
		String found = "";
		for (String line : sidebarLines(mc)) {
			if (inCombat(line)) {
				found = line;
				break;
			}
		}
		boolean was = sidebarCombat;
		sidebarCombat = !found.isEmpty();
		if (sidebarCombat && !found.replaceAll("\\d", "#").equals(sidebarCombatLine.replaceAll("\\d", "#")))
			LOG.info("[lsautopet] sidebar says in combat: {}", found);
		if (sidebarCombat) sidebarCombatLine = found;
		if (was && !sidebarCombat) {
			LOG.info("[lsautopet] sidebar: combat over");
			combatUntil = 0;
		}
	}

	static boolean inCombat(String n) {
		if (!n.contains("combat") || n.contains("not in combat") || n.contains("out of combat")) return false;
		String rest = n.substring(n.indexOf("combat") + 6).trim();
		if (rest.isEmpty()) return n.matches(".*\\bin combat"); // "⚔ In Combat", not the "COMBAT" title
		String value = rest.replaceFirst("^[\\s:=|»>-]*", "").trim();
		if (value.isEmpty()) return false; // "Combat:" or "Combat: -"
		if (value.matches("none|no|off|false|safe|-+|x|✘|✖|❌")) return false;
		return !value.matches("0+(\\.0+)?\\s*[a-z]*"); // "0s", "0 seconds"
	}

	private static List<String> sidebarLines(Minecraft mc) {
		List<String> out = new ArrayList<>();
		if (mc.level == null) return out;
		Scoreboard sb = mc.level.getScoreboard();
		Objective obj = sb.getDisplayObjective(DisplaySlot.SIDEBAR);
		if (obj == null) return out;
		for (PlayerScoreEntry s : sb.listPlayerScores(obj)) {
			if (s.isHidden()) continue;
			String line = norm(PlayerTeam.formatNameForTeam(sb.getPlayersTeam(s.owner()), s.ownerName()).getString());
			if (!line.isEmpty()) out.add(line);
		}
		return out;
	}

	/** Breaking blocks: attack held on a block, no menu open. */
	private static boolean mining(Minecraft mc) {
		return mc.gui.screen() == null && mc.player.isAlive() && mc.options.keyAttack.isDown()
				&& mc.hitResult != null && mc.hitResult.getType() == HitResult.Type.BLOCK;
	}

	private static boolean isBoss(String n) {
		return boss(n) != null;
	}

	/** The boss named in this text (lowercase), or null. */
	private static String boss(String n) {
		for (String b : BOSSES) if (n.contains(b)) return b;
		for (String b : cfg.extraBosses) if (!b.isEmpty() && n.contains(b)) return b;
		return null;
	}

	// ---------------------------------------------------------------- swapping

	/** Starts a swap to this pet (replaces any swap still running). */
	static void start(String pet, String why) {
		closeMenu(Minecraft.getInstance());
		target = pet;
		stage = Stage.WAIT_SCREEN_FREE;
		stageAt = System.currentTimeMillis();
		retryAt = 0;
		tries = 0;
		reclicked = false;
		clickedSlot = -1;
		LOG.info("[lsautopet] swapping to {} ({})", pet, why);
	}

	private static void stopSwap() {
		closeMenu(Minecraft.getInstance());
		target = null;
		stage = null;
	}

	private static void runSwap(Minecraft mc, long now) {
		if (target.equals(cfg.current)) {
			done();
			return;
		}
		switch (stage) {
			case WAIT_SCREEN_FREE -> {
				// Opening /pets would close an inventory or menu you have open, so wait for that (chat is fine). Give up after 30 s.
				// Also wait while you're dead, in combat (the server refuses /pets), or away from the boss this pet is for.
				boolean away = fight.active && !fight.near() && target.equals(cfg.bossPet);
				if (!mc.player.isAlive() || sidebarCombat || now < combatUntil || mc.player.hurtTime > 0 || away) {
					stageAt = now;
					return;
				}
				// You can be AFK with a menu open: that swap just waits until you're back.
				if (now - stageAt > 30_000 && !target.equals(cfg.afkPet)) {
					fail("you had a menu open");
					return;
				}
				if (mc.gui.screen() instanceof AbstractContainerScreen<?> || now < retryAt) return;
				tries++;
				newSearch();
				mc.player.connection.sendCommand("pets");
				stage = Stage.WAIT_MENU;
				stageAt = now;
			}
			case WAIT_MENU -> {
				if (hidden != null && clickPet(mc, hidden)) return;
				if (now - stageAt > 3_000) {
					if (!pagesSeen.isEmpty()) {
						fail("it isn't in /pets, and the next page didn't load");
						return;
					}
					closeMenu(mc);
					retry(now, "the /pets menu didn't open");
				}
			}
			case WAIT_EQUIP -> {
				if (now - stageAt > 3_000) {
					closeMenu(mc);
					retry(now, "no \"You equipped\" message");
				}
			}
		}
	}

	/**
	 * The server is opening a menu (game thread). True = don't show it.
	 * Only /pets, and only while we're swapping or just after. The menu stays usable, so clicks work as usual.
	 */
	public static boolean onOpenScreen(MenuType<?> type, int id, Component title) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) return false;
		boolean pets = norm(title.getString()).contains("pet");
		if (pets && target != null && (stage == Stage.WAIT_MENU || stage == Stage.WAIT_EQUIP)) {
			hidden = type.create(id, mc.player.getInventory());
			mc.player.containerMenu = hidden;
			return true;
		}
		if (pets && System.currentTimeMillis() < sweepUntil) {
			LOG.info("[lsautopet] the server opened /pets again, closed it");
			mc.player.connection.send(new ServerboundContainerClosePacket(id));
			return true;
		}
		hidden = null; // some other menu replaced ours
		return false;
	}

	private static void newSearch() {
		pagesSeen.clear();
		pageNow = List.of();
		settled = 0;
	}

	/** Clicks the pet, or the next page button if it isn't on this page. Returns false while waiting for the menu's items. */
	private static boolean clickPet(Minecraft mc, AbstractContainerMenu menu) {
		Slot found = null;
		List<String> seen = new ArrayList<>();
		for (Slot slot : menu.slots) {
			if (slot.container instanceof Inventory) continue; // your own inventory under the menu
			ItemStack st = slot.getItem();
			if (st.isEmpty()) continue;
			String key = petKey(st.getHoverName().getString());
			if (!key.contains("pet")) continue;
			seen.add(key);
			if (found == null && key.equals(target)) found = slot;
		}
		if (seen.isEmpty()) return false;
		if (found == null) {
			// Items can come in bits, and the old page stays up until the new one arrives: wait until it stops changing.
			settled = seen.equals(pageNow) ? settled + 1 : 0;
			pageNow = seen;
			if (settled < SETTLED_TICKS || !pagesSeen.isEmpty() && seen.equals(pagesSeen.getLast())) return false;
		}
		remember(seen);
		LOG.info("[lsautopet] /pets menu page {} pets: {}", pagesSeen.size() + 1, seen);
		if (found == null) {
			nextPage(mc, menu, seen);
			return true;
		}
		if (equippedLore(found.getItem())) {
			cfg.current = target;
			done();
			return true;
		}
		clickedSlot = found.index;
		mc.gameMode.handleContainerInput(menu.containerId, found.index, 0, ContainerInput.PICKUP, mc.player);
		stage = Stage.WAIT_EQUIP;
		stageAt = System.currentTimeMillis();
		return true;
	}

	/** The pet isn't on this page: click the next page button, or give up if there's no other page. */
	private static void nextPage(Minecraft mc, AbstractContainerMenu menu, List<String> page) {
		boolean again = pagesSeen.contains(page); // back at a page we know: that was all of them
		pagesSeen.add(page);
		Slot next = null;
		List<String> buttons = new ArrayList<>();
		for (Slot slot : menu.slots) {
			if (slot.container instanceof Inventory || slot.getItem().isEmpty()) continue;
			String name = norm(slot.getItem().getHoverName().getString());
			if (name.isEmpty()) continue;
			if (next == null && isNextPage(name, loreText(slot.getItem()), pagesSeen.size() + 1)) next = slot;
			if (!petKey(name).endsWith(" pet")) buttons.add(slot.index + "=" + name);
		}
		if (again || next == null || pagesSeen.size() >= MAX_PAGES) {
			LOG.info("[lsautopet] no more pages after {}, buttons here: {}", pagesSeen.size(), buttons);
			fail("it isn't in /pets (looked at " + pagesSeen.size() + (pagesSeen.size() == 1 ? " page)" : " pages)"));
			return;
		}
		LOG.info("[lsautopet] not on page {}, clicking '{}'", pagesSeen.size(), norm(next.getItem().getHoverName().getString()));
		settled = 0;
		stageAt = System.currentTimeMillis();
		mc.gameMode.handleContainerInput(menu.containerId, next.index, 0, ContainerInput.PICKUP, mc.player);
	}

	/** True only for a button that goes to this page, so nothing else in the menu is ever clicked. */
	static boolean isNextPage(String name, String lore, int wanted) {
		Matcher m = NEXT_NAME.matcher(name);
		if (m.matches()) return m.group(1) == null || Integer.parseInt(m.group(1)) == wanted;
		return lore.contains("next page");
	}

	private static String loreText(ItemStack st) {
		ItemLore lore = st.get(DataComponents.LORE);
		if (lore == null) return "";
		StringBuilder b = new StringBuilder();
		for (Component line : lore.lines()) b.append(norm(line.getString())).append('\n');
		return b.toString();
	}

	/** Called from tick when target == current: the pet is on. */
	private static void done() {
		LOG.info("[lsautopet] {} is on", target);
		stopSwap();
	}

	private static void retry(long now, String why) {
		LOG.info("[lsautopet] try {} failed: {}", tries, why);
		if (tries >= 3) {
			fail(why);
			return;
		}
		stage = Stage.WAIT_SCREEN_FREE;
		stageAt = now;
		retryAt = now + 4_000;
	}

	private static void fail(String why) {
		say("Couldn't swap to " + nice(target) + ": " + why + ".");
		stopSwap();
	}

	/** Closes our hidden /pets menu. Never touches a screen you can see. */
	private static void closeMenu(Minecraft mc) {
		if (hidden == null) {
			// We asked for /pets and it hasn't come yet: refuse it when it does.
			if (target != null && stage == Stage.WAIT_MENU) sweepUntil = System.currentTimeMillis() + SWEEP_MS;
			return;
		}
		AbstractContainerMenu menu = hidden;
		hidden = null;
		sweepUntil = System.currentTimeMillis() + SWEEP_MS;
		if (mc.player == null || mc.player.containerMenu != menu) return; // already closed or replaced
		mc.player.connection.send(new ServerboundContainerClosePacket(menu.containerId));
		mc.player.containerMenu = mc.player.inventoryMenu;
	}

	/** Clicking the pet you already wear can take it off: if that happens, click it again once. */
	static void onUnequipWhileSwapping(Minecraft mc) {
		if (target == null || stage != Stage.WAIT_EQUIP || reclicked || clickedSlot < 0) return;
		if (hidden != null) {
			reclicked = true;
			mc.gameMode.handleContainerInput(hidden.containerId, clickedSlot, 0, ContainerInput.PICKUP, mc.player);
			stageAt = System.currentTimeMillis();
		}
	}

	private static boolean equippedLore(ItemStack st) {
		ItemLore lore = st.get(DataComponents.LORE);
		if (lore == null) return false;
		for (Component line : lore.lines()) {
			String l = norm(line.getString());
			if (l.contains("unequip") || l.equals("equipped") || l.contains("currently equipped")) return true;
		}
		return false;
	}

	private static Screen scanned;
	private static int learnTick;

	/** You opened /pets yourself: note which pets you have, on each page you look at, for the settings screen. Clicks nothing. */
	private static void learnFromOpenMenu(Minecraft mc) {
		Screen screen = mc.gui.screen();
		if (screen == scanned && (!(screen instanceof AbstractContainerScreen<?>) || ++learnTick % 10 != 0)) return;
		if (screen instanceof AbstractContainerScreen<?> cs && isPetsMenuTitle(norm(cs.getTitle().getString()))) {
			List<String> seen = new ArrayList<>();
			for (Slot slot : cs.getMenu().slots) {
				if (slot.container instanceof Inventory || slot.getItem().isEmpty()) continue;
				String lore = loreText(slot.getItem());
				if (!lore.contains("equip") && !lore.contains("unequip")) continue;
				String key = petKey(slot.getItem().getHoverName().getString());
				if (key.contains("pet")) seen.add(key);
			}
			if (seen.isEmpty()) return; // items not sent yet: look again next tick
			remember(seen);
		}
		scanned = screen;
	}

	private static boolean isPetsMenuTitle(String title) {
		if (!title.contains("pet")) return false;
		return !title.contains("list") && !title.contains("shop") && !title.contains("egg")
				&& !title.contains("crate") && !title.contains("trail") && !title.contains("index")
				&& !title.contains("info");
	}

	private static void remember(List<String> pets) {
		boolean changed = false;
		for (String p : pets) {
			if (!cfg.known.contains(p)) {
				cfg.known.add(p);
				changed = true;
			}
		}
		if (changed) save();
	}

	// ---------------------------------------------------------------- text

	private static final String SMALL = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘǫʀѕꜱᴛᴜᴠᴡʏᴢ";
	private static final String PLAIN = "abcdefghijklmnopqrsstuvwyz";

	/** Lowercase, small caps to normal letters, colour codes removed. */
	static String norm(String s) {
		if (s == null) return "";
		s = s.replaceAll("§.", "");
		StringBuilder b = new StringBuilder(s.length());
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			int idx = SMALL.indexOf(c);
			b.append(idx >= 0 ? PLAIN.charAt(idx) : c);
		}
		return b.toString().toLowerCase(Locale.ROOT).replaceAll("[ \\t]+", " ").trim();
	}

	/** "Halo Pet [Tier 2]" -> "halo pet". */
	static String petKey(String name) {
		return TIER.matcher(norm(name)).replaceAll("").trim();
	}

	/** "halo pet" -> "Halo Pet". */
	static String nice(String key) {
		if (key == null || key.isEmpty()) return "-";
		StringBuilder b = new StringBuilder();
		for (String w : key.split(" ")) {
			if (w.isEmpty()) continue;
			if (!b.isEmpty()) b.append(' ');
			b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
		}
		return b.toString();
	}

	static void say(String text) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) return;
		mc.gui.hud.getChat().addClientSystemMessage(Component.literal("[AutoPet] ").withStyle(ChatFormatting.LIGHT_PURPLE)
				.append(Component.literal(text).withStyle(ChatFormatting.GRAY)));
	}

	private static void reset() {
		fight.onJoin();
		afk.onJoin();
		hidden = null; // new connection: nothing to close
		sweepUntil = combatUntil = 0;
		recheck = spawnSoon = sidebarCombat = sidebarLogged = false;
		sidebarCombatLine = "";
		stopSwap();
	}

	// ---------------------------------------------------------------- config file

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private static Path file() {
		return FabricLoader.getInstance().getConfigDir().resolve("lsautopet.json");
	}

	static void load() {
		try (Reader r = Files.newBufferedReader(file())) {
			Config c = GSON.fromJson(r, Config.class);
			if (c != null) cfg = c;
		} catch (Exception ignored) {
			// first start
		}
		if (cfg.known == null) cfg.known = new ArrayList<>();
		if (cfg.bossPet == null) cfg.bossPet = "";
		if (cfg.normalPet == null) cfg.normalPet = "";
		if (cfg.current == null) cfg.current = "";
		if (cfg.extraBosses == null) cfg.extraBosses = new ArrayList<>();
		if (cfg.afkPet == null) cfg.afkPet = "";
		if (cfg.afkOwed == null) cfg.afkOwed = "";
		if (cfg.afkMinutes <= 0) cfg.afkMinutes = 2;
		afk.owed = cfg.afkOwed;
	}

	static void save() {
		try (Writer w = Files.newBufferedWriter(file())) {
			GSON.toJson(cfg, w);
		} catch (Exception e) {
			LOG.warn("[lsautopet] couldn't save settings", e);
		}
	}
}
