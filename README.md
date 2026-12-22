# LS Auto Pet

Client-side Fabric mod for the LightSkies server. Puts your boss pet on when a boss is about to spawn, and your normal pet back after.

- In a boss arena, swaps about 30 seconds before the spawn (the server refuses `/pets` once you're in combat)
- If you arrive later, swaps when the boss bar shows up and you're out of combat
- After the kill, or once you're mining again, puts your normal pet back
- Optional: wears another pet while you're AFK (no mouse or keys for 1, 2, 5 or 10 minutes), and puts yours back when you return. Off until you pick an AFK pet in `/autopet`

**This mod acts for you:** it sends `/pets` and clicks the pet in that menu without showing it. It is not made or approved by LightSkies. Ask staff whether that's allowed before you use it.

## Install

1. Install Fabric Loader and Fabric API for Minecraft 26.3 (26.2 also builds).
2. Put the jar in your `mods` folder and restart.
3. Open `/pets` once so the mod learns your pets, then pick your boss pet in `/autopet`.

## Build

Needs JDK 25. The jar ends up in `build/libs/`.

- 26.3: `./gradlew build`
- 26.2: `./gradlew build -Pminecraft_version=26.2 -Pfabric_api_version=0.161.2+26.2`
