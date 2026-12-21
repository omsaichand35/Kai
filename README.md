# Kai • Fabric 26.1.2

**v0.26.0** starts free play in single-player worlds. With a configured NVIDIA key this sends gameplay context for planning at most once per minute. Each cycle uses up to two model calls normally, or three if Decision 8B fails and Bolt E4B takes over. Kai may explore, mine and consume resources. Say "Kai, stop" to pause, "Kai, follow me" to accompany you or "Kai, do your own thing" to return to free play. See [release notes](CHANGELOG.md) for goal commands and outage behavior.


See [the release journal](CHANGELOG.md) for new commands, the test plan and known limitations by version.

Single-player prototype for Minecraft Java Edition 26.1.2 with Fabric Loader 0.20.1 and Java 25+. Uses the game's libraries directly. No Python process, Fabric API, second account or paid server is needed. A valid game license is still required.

## Try it in a new test world

1. Close Minecraft. Copy [companion-nim.jar](build/companion-nim.jar) into the active Fabric mods folder. On this PC the Iris 26.1.2 profile sets -Dfabric.modsFolder to %APPDATA%\.minecraft\iris-reserved\26.1.2, overriding the default mods folder. Avoid using an existing save. The mod will add a persistent named villager and a kai.uuid file to each single-player world you open.
2. Start the profile. Walk onto flat open ground with two clear blocks beside you. Look for Kai and a greeting.
3. Run /kai status and walk away. Try /kai wait, walk back, then /kai follow. Walk near a hostile mob in a test world to check sight warnings. These steps make no API calls.
4. Save and reopen near Kai. Check for a single companion. Kai starts in follow mode each session. The world file tracks his identity even when his chunk unloads. Return to his last location if separated. No automatic teleport or dimension travel.
5. Optional online test after checking NVIDIA quota and billing: /kai ask Should we wait here or keep moving? Choose and tell me why.

## Independent planning in 0.13.0

Say “Kai, do your own thing” to let NIM choose goals and actions. “Kai, stop” pauses and “Kai, resume your goal” continues from saved results. Runs can consume up to eight NIM requests each and can use supplies from the backpack. See [the release journal](CHANGELOG.md) for supported skills, limits and privacy details.

## Talking to Kai

Press T in a local world. Try “Kai, get me four logs”, “Kai, wait here” or “Kai, make me a chest”. Only chat addressed to Kai uses this shortcut. Open-ended questions can go to NVIDIA and consume quota. The single /kai entry still accepts old shortcuts if typed.

## Gathering and crafting

Use /kai ask get me 4 logs or /kai wood from an open area. You can keep playing nearby. /kai make brings back four planks. /kai chest, /kai table and /kai sticks use carried supplies and gather missing logs. These orders authorize cutting likely trees, including possible decorative trees. Choose an area away from builds with mob griefing and block drops enabled. Check /kai status or cancel with /kai stop. /kai target is optional for selecting one specific log.

Use /kai explore for a scouting trip without cutting, /kai forest for sightings, /kai locate for the last known position and /kai bag to see unused supplies. Use /kai give with free inventory space near Kai. The bag may be lost on death. See CHANGELOG.md for travel limits and current test instructions.

## NVIDIA NIM

Open-ended questions addressed to Kai and /kai ask can send a request. Each use can consume quota. There is no automatic retry, periodic billing check or guarantee of a free tier. Offline commands work without an API key. The launcher process needs to inherit NVIDIA_API_KEY from its environment for online use. Restart the launcher after changing environment variables. Keep secrets out of game chat and project files. Only run trusted mods and launchers with access to the key.

The default model is nvidia/nemotron-3.5-lightning-30b-a3b. KAI_MODEL overrides the ID for another available NVIDIA hosted chat model. The HTTPS request sends the prompt, active crafting goal, movement mode, approximate distance, darkness, health values, bag contents, gathering status and nearest visible enemy observation. It excludes the world seed, coordinates and ordinary chat. Responses are limited to a short message and FOLLOW, WAIT, KEEP, PLANKS, WOOD, STICKS, TABLE, CHEST or SCOUT. PLANKS converts one carried log. WOOD suggests targeting a log and requires a separate player command. /kai model bolt or /kai model lightning changes the session model. /kai talk uses local rules. A manual movement command takes priority over a pending decision.

## Current limits

Kai uses a villager body and vanilla navigation. He may get stuck. Death detected while loaded beside the player triggers a replacement. Death far away, transformation, or a missing entity may leave an outdated UUID. Removing the jar disables the behavior but leaves the villager in the save. Use a disposable test world. See CHANGELOG.md for current skills, model usage and controls.

## Rebuild

Run ./build.ps1 in PowerShell 7. The defaults use the local Iris Fabric profile and JDK. Override -Profile, -GameDir and -Jdk for a different installation of the same game version. Tests use Minecraft item registries and mock JSON and never contact NVIDIA. The output contains only mod classes and metadata.









### Headless gameplay checks

Run `./test-world.ps1` in PowerShell with the same JDK and Minecraft profile as the build. Each run creates a separate test level under build. It uses a synthetic Survival player, vanilla movement and direct calls to the server logic. It does not open your worlds, launch the client or call NIM.
