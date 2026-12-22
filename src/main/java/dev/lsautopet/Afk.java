package dev.lsautopet;

/**
 * Decides when the AFK pet goes on and when the pet you had comes back. No game classes, so it can be tested alone.
 * AFK = no mouse or key input for a while. At a boss the boss pet wins, so nothing happens here until that's over.
 */
final class Afk {
	/** Pet to put back when you return ("" = none). Saved, so it survives closing the game while AFK. */
	String owed = "";
	private long lastInput;
	/** The AFK pet was already asked for since you last touched anything. */
	private boolean tried;
	/** You're back, and the old pet isn't on yet. */
	private boolean restoring;

	/** You pressed a key or moved the mouse. */
	void onInput(long now) {
		lastInput = now;
		tried = false;
		if (!owed.isEmpty()) restoring = true;
	}

	boolean away(long now, long afkMs) {
		if (lastInput == 0) lastInput = now;
		return now - lastInput >= afkMs;
	}

	boolean restoring() {
		return restoring;
	}

	/** A fight just ended while you're away: the AFK pet goes on instead of this one, which comes back later. */
	void afterFight(String back) {
		if (!back.isEmpty()) owed = back;
		tried = true;
	}

	/** New connection: a swap that was running got lost, so it may be asked for again. */
	void onJoin() {
		tried = false;
	}

	/**
	 * Returns the pet to put on now, or null.
	 *
	 * @param afkPet    "" = off
	 * @param current   pet you wear, "" = unknown
	 * @param putBack   pet to put back later, "" = unknown
	 * @param busy      a swap is running
	 * @param nearBoss  a boss is up or about to spawn here
	 */
	String tick(long now, long afkMs, String afkPet, String current, String putBack, boolean busy, boolean nearBoss) {
		boolean away = away(now, afkMs);
		if (busy || nearBoss) return null;
		if (restoring) {
			restoring = false;
			String back = owed;
			owed = "";
			// Wearing something else = you (or a boss fight) already changed it.
			if (!back.isEmpty() && !afkPet.isEmpty() && current.equals(afkPet) && !back.equals(afkPet)) return back;
			return null;
		}
		if (!away || tried || afkPet.isEmpty() || current.equals(afkPet)) return null;
		tried = true;
		if (putBack.isEmpty()) return null; // we couldn't put your pet back: leave it alone
		owed = putBack;
		return afkPet;
	}
}
