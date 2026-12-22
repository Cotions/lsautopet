package dev.lsautopet;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Decides when the boss pet goes on and when the normal pet comes back. No game classes, so it can be tested alone.
 * The boss pet goes on while you wait in the arena just before the spawn (once you're hit, the server refuses /pets),
 * or when a boss bar shows up if you got there later.
 * The normal pet comes back only when the boss is known dead and no other boss is up, or when you're clearly mining.
 * Dying, or the bar going away because you left, changes nothing.
 */
final class Fight {
	enum Action { NONE, BOSS_PET, NORMAL_PET }

	/** One boss bar on screen. boss = its built-in or learned name. */
	record Bar(UUID id, String boss, float progress) {}

	/** Bar gone for this long = you're not at the boss any more. */
	static final long GONE_MS = 4_000;
	/** After a kill: the Halo loot roll is counted, and another boss has time to show its bar. */
	static final long AFTER_KILL_MS = 5_000;
	/** A dead boss's bar can stay on screen: ignore it for this long. */
	static final long LINGER_MS = 20_000;
	/** Until this long after the kill, the dead boss's bar may still be dropping to 0. */
	static final long SETTLE_MS = 1_500;
	/** Mining for this long, with no boss bar up = back to the normal pet. */
	static final long MINING_MS = 3_000;
	/** A pause in mining longer than this starts the count again. */
	private static final long MINING_PAUSE_MS = 2_000;

	/** This long after a kill, a countdown still on screen is ignored (bosses take minutes to respawn). */
	static final long AFTER_KILL_WAIT_MS = 20_000;

	private static final class Dead {
		final long at;
		float progress;

		Dead(long at, float progress) {
			this.at = at;
			this.progress = progress;
		}
	}

	/** True from the first boss bar until the normal pet comes back. */
	boolean active;
	private boolean near;
	/** The boss pet was asked for before the spawn, and no bar has shown up yet. */
	private boolean early;
	private long lastKill;
	private long lastBar, killedAt, lastMining, lastTick, mined;
	private final Set<String> seen = new HashSet<>();
	private final Map<UUID, Dead> dead = new HashMap<>();
	private List<Bar> bars = List.of();

	/** A live boss's bar is up, or one is about to spawn here (or was, seconds ago). */
	boolean near() {
		return near;
	}

	/** "X has been slain!" in chat. Bosses you weren't fighting don't count. */
	void onSlain(String boss, long now) {
		if (!active || !seen.contains(boss)) return;
		killedAt = lastKill = now;
		// Several of the same boss can be up at once: the one that died is the one with the least health.
		Bar low = null;
		for (Bar b : bars) {
			if (b.boss().equals(boss) && !dead.containsKey(b.id()) && (low == null || b.progress() < low.progress())) low = b;
		}
		if (low != null) dead.put(low.id(), new Dead(now, low.progress()));
	}

	/** spawnSoon = you're in a boss arena and its countdown is almost over. */
	Action tick(long now, List<Bar> nowBars, boolean mining, boolean spawnSoon) {
		bars = nowBars;
		boolean live = false;
		for (Bar b : bars) {
			if (!isDead(b, now)) {
				live = true;
				seen.add(b.boss());
			}
		}
		dead.keySet().removeIf(id -> bars.stream().noneMatch(b -> b.id().equals(id)));
		boolean waiting = spawnSoon && !live && (lastKill == 0 || now - lastKill > AFTER_KILL_WAIT_MS);
		if (live || waiting) lastBar = now;

		if (mining) {
			if (now - lastMining > MINING_PAUSE_MS) mined = 0;
			else mined += Math.min(now - lastTick, 200);
			lastMining = now;
		}
		lastTick = now;

		boolean wasNear = near;
		near = live || waiting || lastBar > 0 && now - lastBar < GONE_MS;
		if (near && !wasNear) {
			active = true;
			early = waiting;
			killedAt = 0;
			return Action.BOSS_PET;
		}
		if (live && early) {
			early = false;
			return Action.BOSS_PET; // it spawned: ask again, in case the early swap failed
		}
		if (near) mined = 0;
		if (live && now - killedAt >= SETTLE_MS) killedAt = 0; // another boss is still alive: its death is what counts now
		if (!active || live) return Action.NONE;
		boolean bossDead = killedAt > 0 && now - killedAt >= AFTER_KILL_MS;
		boolean isMining = !near && now - lastMining < 500 && mined >= MINING_MS;
		if (!bossDead && !isMining) return Action.NONE;
		stop();
		return Action.NORMAL_PET;
	}

	/** A bar we marked dead that still moves belongs to a boss that's alive. */
	private boolean isDead(Bar b, long now) {
		Dead d = dead.get(b.id());
		if (d == null) return false;
		if (now - d.at < SETTLE_MS) {
			d.progress = b.progress();
			return true;
		}
		if (now - d.at < LINGER_MS && (b.progress() <= 0.001f || Math.abs(b.progress() - d.progress) < 0.001f)) return true;
		dead.remove(b.id());
		return false;
	}

	/** Fight over, or Auto Pet turned off. */
	void stop() {
		active = near = early = false;
		lastBar = killedAt = mined = 0;
		seen.clear();
	}

	/** New connection: the bars are gone, but the boss may still be alive. */
	void onJoin() {
		near = early = false;
		lastBar = mined = 0;
		dead.clear();
		bars = List.of();
	}
}
