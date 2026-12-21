# Kai — AI Companion Mod for Minecraft (Fabric 26.1.2)

**Kai** (`companion_nim` `v0.26.0`) is a single-player Minecraft Java Edition **26.1.2** Fabric mod that adds an autonomous, conversational teammate. Kai lives in your world as a persistent companion (with a custom player-mesh renderer, teal explorer skin, visible armor, and a 36-slot backpack) and can gather resources, craft items, defend against mobs, remember base landmarks, play independently, and design and construct custom 3D structures.

Works **offline** with local rules for core commands, or **online** with [NVIDIA NIM](https://build.nvidia.com/) for natural conversation, autonomous goal selection, and prompt-driven 3D building. No Python server, Fabric API, second account, or external backend is required.

---

## Requirements

- **Minecraft Java Edition** `26.1.2`
- **Fabric Loader** `>= 0.19.0` (built and tested against `0.20.1`)
- **Java** `25+` (for running and compiling)
- **Single-player only** (mod binds to the local world owner)
- *(Optional)* An **NVIDIA NIM API key** in the `NVIDIA_API_KEY` environment variable for natural-language AI chat, autonomous planning, and custom 3D blueprints

---

## Quick Start

### 1. Build the JAR (or use a prebuilt release JAR)

**Windows (PowerShell):**

```powershell
./build.ps1
# Or specify your own profile / game directory / JDK:
./build.ps1 -Profile "fabric-loader-0.20.1-26.1.2" -GameDir "$env:APPDATA\.minecraft" -Jdk "C:\Program Files\Java\jdk-25"
```

**macOS / Linux (Bash):**

Requires `python3` and JDK 25+ (macOS auto-detects via `/usr/libexec/java_home`).

```bash
chmod +x ./build.sh
./build.sh
# Or specify your own profile / game directory / JDK:
./build.sh --profile "fabric-loader-0.20.1-26.1.2" --game-dir "$HOME/Library/Application Support/minecraft" --jdk "$JAVA_HOME"
```

Both scripts compile `src/*.java`, run the offline test suite (`tests/Checks.java`), and output `build/companion-nim.jar`.

### 2. Install into Minecraft

1. Close Minecraft.
2. Copy `build/companion-nim.jar` into your active Fabric `mods` folder:
   - **Windows:** `%APPDATA%\.minecraft\mods`
   - **macOS:** `~/Library/Application Support/minecraft/mods`
   - **Linux:** `~/.minecraft/mods`
   > **Note for Iris launcher profiles:** If your profile sets `-Dfabric.modsFolder=...` (for example `%APPDATA%\.minecraft\iris-reserved\26.1.2` on Windows), place the JAR in that overridden folder instead of the default `mods` folder.
3. Launch your Fabric `26.1.2` profile and open a **disposable test world** first.
4. Stand on open ground with a couple of clear blocks beside you. Kai spawns automatically and tracks his UUID in `<world>/kai.uuid` (saved per world).

---

## Configuring NVIDIA NIM (Optional)

Offline commands work without an API key. To enable natural-language chat, autonomous NIM planning, and custom prompt-driven 3D builds:

1. Set the `NVIDIA_API_KEY` environment variable in your OS / launcher environment. **Do not** commit keys to files or paste them into game chat.
   - On **macOS**, GUI launchers don't always inherit `~/.zshrc`. Launch the Minecraft launcher from a terminal with `export NVIDIA_API_KEY=...`, set it in your launcher's environment settings, or run `launchctl setenv NVIDIA_API_KEY "..."` and restart the launcher.
2. Restart your Minecraft launcher so the game process inherits `NVIDIA_API_KEY`.
3. Verify inside Minecraft with `/kai status` — it reports whether a key is detected and which model is active.

### Models & Environment Variables

| Variable / Command | Default / Purpose |
| --- | --- |
| `NVIDIA_API_KEY` | Bearer token sent to `https://integrate.api.nvidia.com/v1/` (required for online features) |
| `KAI_MODEL` | Overrides the main chat/architect model (default: `nvidia/nemotron-3.5-lightning-30b-a3b`) |
| `/kai model lightning` | Switch session model to `nvidia/nemotron-3.5-lightning-30b-a3b` |
| `/kai model bolt` | Switch session model to `nvidia/nemotron-3.5-bolt-e4b` |
| `/kai model default` | Reset session model back to `KAI_MODEL` / default |

Autonomous planning uses a two-stage selection pipeline (`nvidia/nemotron-3.5-decision-8b` via `/v1/systemone`, with failover to `nvidia/nemotron-3.5-bolt-e4b` and then the main model's top valid option). Each planning cycle is rate-limited to at most once per minute (up to 2 requests normally, or 3 on selector failover).

### Privacy & What Is Sent

When `NVIDIA_API_KEY` is configured, online requests send only gameplay context needed for the feature: the player prompt addressed to Kai, active goal, movement mode, approximate distance, darkness, health, backpack summary, gathering status, nearest visible threat, and recent Kai turns (if conversation memory is enabled). World seeds, exact coordinates, and unaddressed player chat are excluded by default.

---

## How to Talk to Kai

Press `T` in a single-player world and address Kai by name (e.g., `Kai, ...`). Unaddressed chat is ignored unless direct chat is enabled:

- `Kai, start direct chat` — routes normal chat to Kai for 5 minutes of inactivity (slash commands bypass it).
- `end direct chat` — turns direct chat back off.

A legacy single `/kai` command also accepts shortcuts (e.g., `/kai status`, `/kai wait`, `/kai follow`, `/kai stop`, `/kai bag`, `/kai give`, `/kai store`, `/kai scan`, `/kai build <prompt>`, `/kai ask <prompt>`, `/kai talk <prompt>`, `/kai model lightning|bolt|default`).

Replies prefixed with `[Offline]` were handled locally without calling NVIDIA.

---

## Common Commands & Usage

### Movement, Control & Status
| Say in chat | What Kai does |
| --- | --- |
| `Kai, follow me` | Follow and accompany you |
| `Kai, wait here` / `Kai, stop` | Pause current work and stay out of free play for the session |
| `Kai, come to me` / `/kai tp` | Teleport Kai to you (also recovers a missing/unloaded Kai) |
| `Kai, status` | Show current version, mode, task, active model, and NIM/memory status |
| `Kai, what's in your bag` | Report backpack contents (or **right-click Kai** to open his 36-slot backpack & armor UI) |
| `Kai, give me everything` | Hand over carried supplies (keep free inventory space) |
| `Kai, store extras` | Deposit surplus items into a nearby chest/barrel |
| `Kai, where are you` | Report Kai's last known position |
| `Kai, recap` | Summarize recent events |

### Gathering, Mining & Crafting
Kai checks his backpack first, crafts intermediate prerequisites using real Minecraft recipes, uses nearby crafting tables/furnaces (or places his own), and can branch-mine underground for ores.

- `Kai, get me 6 logs` / `Kai, get me 8 iron ore` / `Kai, mine 5 coal`
- `Kai, craft a stone pickaxe` / `Kai, make me a chest` / `Kai, make 4 planks`
- `Kai, what tool mines obsidian?`
- `Kai, find diamond ore` / `Kai, scan the area` / `Kai, scout for trees`
- `Kai, finish the delivery` / `Kai, cancel delivery` — resume or clear an interrupted fetch order remembered across reloads (with conversation memory enabled).

### Autonomous Free Play & Goals
By default, Kai enters free play shortly after a single-player world loads (gathering, crafting gear upgrades, exploring, lighting dark areas, cooking food, and helping nearby). Say `Kai, follow me` or `Kai, stop` at any time to take control.

- `Kai, do your own thing` — return to autonomous free play
- `Kai, follow my goal gather 12 iron` — pursue a specific objective (saved in `kai-goal.json`)
- `Kai, resume your goal` — continue a saved player goal
- `Kai, what is your goal?` / `Kai, forget your goal`
- `Kai, prepare us for mining` / `Kai, help out`

### Prompt-Driven 3D Building
Ask Kai to build custom structures in chat (supports optional `WxD` or `WxHxD` dimensions, up to `65` blocks per axis):

- `Kai, build a starter house with 2 beds, a chest, furnace, crafting table, door, windows, and a small farm`
- `Kai, build a 13x9x11 hollow quartz house with a blue stained glass roof, a front doorway, four gold corner pillars and a central sea lantern`
- `Kai, build a 35x20x35 medieval fortress with four round watchtowers, stone brick walls, a gate and red roofs`
- `Kai, build the saved farm` — builds the bundled `45x18x45` Millbrook Farm **offline** (no API key required)

**How building works:**
1. **Design & Validation:** With NIM configured, Kai generates a feature brief and a 3D voxel blueprint (`Architect` → `VoxelPlan`). It supports real doors (`oak_door`, 2-tall), beds (`red_bed`/`white_bed`, 2-block), lanterns (standing/hanging, falling back to `sea_lantern` if floating), torches, trapdoors, fence gates, carpets, chests, furnaces, barrels, bookshelves, lecterns, cauldrons, composters, and farmland. Active fluids/lava/TNT/redstone/pistons/command blocks/falling blocks are blocked; water uses `blue_stained_glass`, lava uses `orange_stained_glass`/`shroomlight`, and crop aliases (`wheat`, `carrot`, `potato`, `beetroot`) map to inert `hay_block`/`moss_block`.
2. **Hollow Interiors:** Prompts for houses, cabins, castles, towers, barns, and bases enforce hollow interiors (`walls`/`hollow` shapes instead of solid filled boxes), automatic solid-box normalization when needed, and a walkability validation check before construction.
3. **Automatic Site Selection & Prep:** `MappedBuild` scores loaded, build-permitted candidates around you (`4 directions × 4 distances`) using median ground height (`MOTION_BLOCKING_NO_LEAVES`), preferring flatter and drier spots while avoiding lava and existing block entities. Before placing blocks, Kai clears terrain bumps, vegetation, overhanging trees, and water top-down (capping lava with cobblestone and protecting block entities, bedrock, and the block under the player), fills pits underneath bottom-up (up to 12 blocks deep), and seals bordering water on a 1-block ring.
4. **Placement & Verification:** In **Creative** mode, Kai places blocks directly. In **Survival** mode, he reuses dug-up site-prep filler blocks first, uses items from his backpack, attempts to craft/gather missing items, and asks you to drop blocks he cannot obtain. Every build ends with a full block verification pass (pausing if an edge chunk unloads).

Say `Kai, status` for progress or `Kai, stop` to cancel (already-placed blocks remain in the world).

### Landmarks, Errands & Team Checklist
- `Kai, this is home` / `Kai, mark this as north farm` / `Kai, this is the smithy`
- `Kai, where is home?` / `Kai, where is the furnace room?` / `Kai, guide me home` / `Kai, stop guiding me`
- `Kai, go to the mine` / `Kai, put the iron in the smithy` / `Kai, go harvest the farm`
- `Kai, we still need 12 more iron for armor and an enchanting table`
- `Kai, we got 5 iron` / `Kai, check off the enchanting table` / `Kai, what do we still need?`
- `Kai, remember our conversation` / `Kai, forget our conversation` (or `/kai memory on|off|status|clear`)

### Backpack, Combat & Survival
- **Right-click Kai** to open his 36-slot backpack and armor/offhand slots.
- **Ground pickups & sharing:** Toss items near Kai with `Q` and he picks them up automatically; he can also share emergency food with a low-hunger/low-health Survival player.
- **Combat:** Ignores idle mobs; defends against threats targeting you or him, recent attackers, ranged windups, and primed creepers, choosing mob-specific counters locally (melee, bow with bystander checks, snowballs vs. Blazes, 2-block cover vs. Endermen, and temporary 3-block pillar escapes).
- **Survival habits:** Auto-equips armor/shield/best tools, eats food to heal, places torches in dark areas, replants saplings, opens/closes doors and gates, self-quenches with a water bucket if on fire, and keeps a compact chunk-loading anchor around himself.

---

## Testing & Verification

### Offline unit & integration tests
Runs automatically as part of `./build.ps1` (uses Minecraft registries and mocked JSON — never opens your saves or contacts NVIDIA):

```powershell
./build.ps1
```

### Headless real-world simulation tests
Creates a temporary vanilla `GameTestServer` world under `build/` (does not touch your saves or call NIM):

```powershell
./test-world.ps1
```

### Release packaging
Bumps version metadata, rebuilds, and archives `companion-nim.jar` + `source.zip` under `build/releases/<version>/`:

```powershell
./release.ps1 -Version 0.26.1
```

---

## Project Layout

| Path | Purpose |
| --- | --- |
| `src/` | Mod source (`Kai`, `Speech`, `Order`, `Nim`, `Architect`, `VoxelPlan`, `MappedBuild`, `Builder`, `Autonomy`, `DecisionLoop`, `Expedition`, `Planner`, `Survey`, `Survival`, `MobTactics`, `Atlas`, `Backpack`, `Conversation`, mixins, and renderer) |
| `resources/` | `fabric.mod.json`, `companion.mixins.json`, `kai-farm.json`, and Kai skin texture (`kai.png`) |
| `tests/` | `Checks.java`, `MindChecks.java`, `WorldChecks.java`, `ArchitectLive.java`, and `KaiPreview.java` |
| `build.ps1` / `build.sh` / `test-world.ps1` / `release.ps1` | Compile, test, and package scripts (`build.sh` for macOS/Linux) |
| `CHANGELOG.md` | Version-by-version release notes and known limits |

---

## Known Limitations & Troubleshooting

- **Single-player prototype:** Back up important worlds or test in a disposable world. Removing the JAR disables the mod but leaves the companion entity in the save.
- **NIM quota / HTTP errors:** `401`/`403` means invalid key or missing model access; `429` means rate limit/quota reached; `404`/`410` means unavailable model ID (check `KAI_MODEL` or try `/kai model bolt`).
- **Missing `NVIDIA_API_KEY`:** Restart the launcher after setting the env var and check `/kai status`.
- **Mod doesn't load on Iris profiles:** Confirm the JAR is in the folder specified by `-Dfabric.modsFolder` in your JVM arguments, not only `.minecraft/mods`.
- **Pathfinding & terrain edits:** Kai uses vanilla villager navigation and may occasionally get stuck or pause on obstacles. Autonomous tasks and site preparation alter terrain and consume supplies.
- **Session-only builds:** Active build jobs are not persisted across reloads; saved landmarks (`Atlas`), backpack contents, conversation memory, goals, and one unfinished fetch delivery are stored per world.

See [CHANGELOG.md](CHANGELOG.md) for full version history.
