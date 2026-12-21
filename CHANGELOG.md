# Kai release journal

All releases target Java Edition 26.1.2 with Fabric. The latest installed version includes earlier features. Run /kai status near Kai to check it. Open-ended messages addressed to Kai can use NVIDIA. A reply marked [Offline] means local rules handled it.

## 0.26.0 - Respond to interruptions and nearby needs

- Short interruptions from low health, swimming underwater or riding hold the current autonomous task for up to 20 seconds. Recovery allows it to continue. Longer interruptions pause the plan, retaining the player goal. Stop still cancels immediately.
- Kai can share emergency food with a nearby Survival teammate during a delivery or independent task. He checks sight, available space, existing food and supplies reserved for work.
- Added test-world.ps1. It runs companion logic in a temporary vanilla GameTestServer with a synthetic player and villager. Covers delivery, real crafting recipes, navigation, harvesting, food sharing and interruptions. It does not load the Fabric client or use NIM.

## 0.25.0 - Remember unfinished deliveries

- With conversation memory enabled, Kai remembers one outstanding fetch order per world, including the quantity still owed. On reload he offers to resume and gives you a minute before normal free play. Say "Kai, finish the delivery" or "Kai, cancel delivery". A saved request never starts work by itself.
- Rechecks current supplies on resume. Partial inventory transfers, handing over items and taking the target from the backpack reduce the outstanding quantity. Fetching logs counts existing logs and pickups during the trip, including mixed species.
- Stop cancels the order. Clearing or disabling conversation memory forgets it. A new accepted order replaces it. Explicit fresh harvesting, exploration, builds and independent projects stay separate. Orders from older versions cannot be reconstructed reliably.

## 0.24.0 - Verify progress and adapt to changes

- Kai checks current supplies and equipment before executing a model proposal. If the choice has gone stale he can use another valid proposal from that cycle. The one-minute limit stays in place.
- Gathering progress measures the target resource. Crafting goals use the final inventory count. Partial results report the shortage. Simple item goals include progress in the model context. Status reports a completed step instead of repeating its old question.
- Free play can finish gathering on site. Direct player deliveries still return to the player. Productive trips get extra time for real progress, with a cap. The torch stock goal now targets 16 total.
- Route excavation avoids common fixtures, crops and building materials, and checks the block under the player. These checks cannot identify every player-built structure. Explicit block targets are separate from route clearing.
- Direct delivery jobs are session-only. After quitting during a delivery, repeat the original total so Kai can count what he already carries.

## 0.23.1 - Expedition movement and progress

- Kai paths to a reachable chopping spot before starting the block timer. He retries from another side when progress stalls and skips inaccessible trees. Gathering updates count collected logs.
- Tree and ore searches measure progress toward destinations so circling expires. On a stalled direct return, Kai tries retracing his trail.
- Calling Kai over delays automatic free play for a minute. Follow and stop still take priority.

## 0.23.0 - Check the backpack before fetching items

- Player delivery orders use existing items first. Kai can return with the requested quantity, craft from supplies or gather the shortfall. Nearby crafting tables and furnaces count for jobs he can complete on site.
- Generic plank requests can use mixed wood. "Get me 5 coal" counts stored coal, while "mine 5 coal" still requests new mining. Builder jobs keep their own material counts.

## 0.22.1 - Prevent Kai from becoming a zombie villager

- Zombie kills now leave Kai on the normal death and respawn path. Ordinary villagers are unaffected.
- In an older world where Kai already turned and is missing, say "Kai, teleport to me" to recover the companion. This does not cure or remove the old zombie villager.

## 0.22.0 - Backup decision maker

- If Decision 8B fails or gives an invalid choice, Bolt E4B receives the same snapshot and validated options via chat completions. Kai tries Decision again on the next eligible choice after five minutes. No background probes run.
- A failover cycle may use three requests. The one-minute cycle limit still applies. A single valid proposal needs no selector. If both selectors fail, Kai uses the first valid proposal. Check "Kai, status" for the source.

## 0.21.0 - Continuous autonomous play

- Free play starts automatically after loading a single-player world. Kai chooses his own projects, helps nearby and checks completed actions. The default free-play menu excludes building and compass changes. "Kai, follow me" stays in follow mode. "Kai, stop" or "Kai, wait" keeps him out of free play for the session until you give a new mode command.
- "Kai, follow my goal gather 12 iron" gives an objective. "Kai, resume your goal" resumes a saved player direction. "Kai, do your own thing" switches back to free play. "Kai, status" shows the current question and selection source. Player goals and free play have separate history in kai-goal.json and kai-life.json.
- With NVIDIA_API_KEY configured, the main model receives game state, nearby resource counts, inventory, player condition, skill options and recent outcomes. It proposes ranked questions and actions. Decision 8B selects an offered action through /v1/systemone. The game checks availability again before execution. Each planning cycle starts at most once a minute, uses up to two requests and waits for the previous skill to finish. Direct chat and requested building use separate calls.
- If Decision is unavailable Kai uses the main model's first valid suggestion and waits five minutes before trying Decision again. Free play also supports local actions without a main model. Combat, survival and nearby assistance remain local. Active tasks may alter terrain and use items.

## 0.20.0 - Mob-specific combat

- Choose counters locally for all 41 registered Enemy types in 26.1.2, grouped by behavior, plus engaged iron golems. Threat and assist requirements still apply. Neutral golems are ignored until one threatens the team or the player hits it.
- Kai can jump and place three spare scaffold blocks under himself on suitable ground. Give him dirt or cobblestone and overhead clearance. Placed blocks remain, including after interruptions. He can use melee from above or a bow at distance.
- Use snowballs against Blazes at short and medium range. Switch to arrows at longer range or when out of snowballs. Both attacks use predicted aim, actual ammo and a bystander check.
- Use two-block cover against Endermen when available. Avoid bow shots at Endermen, Breezes, closed Shulkers and armored Withers. Keep distance from Wardens and heart-bound Creakings. Time melee and retreat against Creepers and hard hitters. Account for target-specific melee enchantments.
- Offline coverage checks exercise choices, supply reservations, headroom and fallback behavior. Actual combat and jumping in a live world still need testing.

## 0.19.0 - Selective combat

- Kai ignores idle hostiles. He defends against nearby mobs targeting either teammate, ranged windups, recent attackers and primed creepers. He can assist for three seconds after the player hits a hostile. Vanilla target selection still runs, but the extra loop that assigned idle mobs to Kai is gone.
- Score immediate danger, health, distance and existing targets. Check sight before attacking. Aim for half a second, check the predicted shooting lane for bystanders and try a sidestep when blocked.
- Avoid pursuing distant mobs, especially on jobs. Retreat when low on health, outmatched at close range or in blast danger. Check footing and reachability before moving. Kai can also defend himself on direct mining jobs and independent tasks.
- Combat runs locally without model calls. Player characters remain outside the target list. Food hunting is unchanged.

## 0.18.0 - Player model and tool use

- Kai uses the player mesh, an original teal explorer skin, visible armor and separate hands. The renderer is selected for Kai's UUID only. His original villager entity, hitbox, memory, health and backpack remain in place.
- Advance the arm swing on both sides. Use player poses for walking, crouching, swinging, bow aiming, shield reactions and eating. Briefly show placed blocks and crafting results without adding inventory items.
- Choose tools using mining speed and harvest requirements. Account for Efficiency and use Minecraft's tool durability rules on mining. Final block breaks still wait for Kai's permission and drop checks.
- Offline tests bake and pose the player mesh, check the texture and verify renderer method signatures. tests/KaiPreview.java renders front and back views from the packaged texture.

## 0.17.2 - Continue interrupted 3D maps

- Ask for compact repeated shapes in large builds. When the model stops mid-map, retain complete, valid leading groups and request only the missing groups if the shared retry is available. Fall back to a smaller full plan when no usable prefix exists.
- Allow up to 8,192 output tokens on the final map attempt. Keep the three-call ceiling, including the brief. Recheck the merged map before site selection. Incomplete or conflicting results never start construction.

## 0.17.1 - Blueprint recovery and saved farm

- Fix missing separators between adjacent arrays and trailing commas locally. Detect truncated responses and share one retry between the brief and map. Report which stage failed. Never place a partial response.
- Say "Kai, build the saved farm" to use the bundled 45x18x45 Millbrook Farm without a network request. Includes a two-storey oak farmhouse, porch, barn, windmill, pens, paths, hay fields and decorative blue glass channels. No live animals or working irrigation.
- Wait for living entities to move out of a placement cell. The status overlay gives the blocked coordinates.

## 0.17.0 - Prompt-driven 3D building

- Ask in chat, for example "Kai, build a 13x9x11 hollow quartz house with a blue stained glass roof, a front doorway, four gold corner pillars and a central sea lantern." Two dimensions mean width and depth. Three mean width, height and depth.
- With NIM configured, Kai sends the full request for a feature brief and then a spatial map. One invalid map can trigger one repair request. He checks the finished grid before beginning. A failed custom design stops the job. Simple local presets remain available without NIM.
- Limit each axis to 65 blocks. The map allows 14 named parts, 150 drawing operations and 24,000 occupied cells. It supports repeated details, hollow shapes, curves and cutouts. Openings use empty space. Fluids and moving machines are unsupported.
- Start near flat, dry, loaded land and face the desired site. Kai also checks the three other directions. He places the map remotely in layers, preserving existing blocks. Uneven ground can leave gaps below the floor. Creative mode supplies blocks directly. Survival uses the backpack and tries to gather or craft missing materials. Drop missing items for Kai if he needs help.
- Ask for status or say "Kai, stop". Cancellation, timeout or obstruction leaves placed blocks in the world. Plans are session-only. Completion requires a final block check.

## 0.16.0 - Natural conversation and skill selection

Staged on 14 December 2026 at build/releases/0.16.0 with source.zip and companion-nim.jar. Verified SHA-256 F1B23EFC15DBD6B122CE58FEF2B3CC7CF9DA8782F7C0259ACC7D79B0788B9BA2. Minecraft was active, so the installed JAR was left unchanged.

- Free-form chat can use NIM to choose one existing skill using the current job, backpack, landmarks, checklist, recent turns and latest confirmed order. The game validates the proposed action and reports actual results. Replies and clarification questions no longer start tasks by guessing from Kai's own words. Familiar local requests still work when NIM is unavailable.
- Try "Kai, could you rustle up half a dozen logs?" then "Kai, two more like those." Try "Kai, would you stash three iron ingots over at the forge?" and "Kai, is mining iron worth it?" Ask "Kai, put it there" without context to test clarification. Say "Kai, stop" to cancel.
- Optional single-player mode starts with "Kai, start direct chat". Ordinary chat then goes to Kai and may be sent to NVIDIA. Slash commands bypass it. Say "end direct chat" or leave the world. It also expires after five minutes of inactivity. Default chat still requires addressing Kai.
- Full offline build and tests passed, including simulated model responses, guarded execution, quantity mismatches, context, direct chat expiry, and previous gameplay checks. Updated a stale builder test to match the existing 20 vertical and 14 horizontal limits. No live model calls or in-world testing. NIM accuracy depends on the configured model. Check /kai status after installation.

## 0.15.1 - Player drops and ground pickup

Staged on 14 December 2026 in build/releases/0.15.1 with source.zip and companion-nim.jar (SHA-256 A8542ECBD847D88B3CD3C092D8C684055BFD1366FD66D0055BB3C934A7D39E2B). Minecraft was active, so the installed JAR was left untouched. This patch uses the archived 0.15.0 baseline. The shared workspace also contains later changes.

- Q-dropped gifts and all other item types are eligible, even in the last backpack slot. Kai checks visible items within 2.3 blocks every active tick, including while waiting or working, except during sleep or backpack access. When free to follow he can walk up to 9 blocks for drops. Minecraft pickup delays and reserved recipients still apply. Partial stacks leave overflow on the ground.
- Helper and independent pickups use the same checks. The planner gets credit if the body collected its selected supply first.
- Both the isolated release and shared workspace passed offline checks. Verified eligibility for 1,505 registered item types, named components, delay, exclusive recipient, range and partial transfers. Live Fabric pickup remains untested.
- After installation check /kai status, toss ordinary dirt and a named item near Kai with Q, then check /kai bag. Repeat while waiting and with only four spaces left in a matching stack.

## 0.15.0 - Base errands and team memory

Installed in the closed Iris 26.1.2 profile on 14 December 2026. Verified JAR SHA-256 898AC5F40FE575E60A56E4A9DAF9C0F944D3B69072ABC3017BCEF9F7188F4003 and the original 0.14.0 backup at companion-nim.jar.v014.bak. Includes Body, Wingman and the shared Curiosity updates. Source and JAR archived in build/releases/0.15.0.

- Say "Kai, this is home" and walk past your furnaces, crops and chests. Every five seconds Kai checks within four blocks horizontally and two vertically while you are within 64 blocks of home. The first furnace, cluster of at least three crops and chest or barrel establish smithy, farm and storage. Three nearby underground mining events can update the mine. "Kai, this is the smithy" or "Kai, mark this as north farm" saves an explicit location with priority over observations.
- Try "Kai, where is the furnace room?", "Kai, go to the mine shaft", "Kai, put the iron in the smithy" and "Kai, go harvest the farm". Visits end in a wait. Storage checks for an accepting chest or barrel within four blocks horizontally and two vertically. Iron means ingots. Harvesting checks six blocks horizontally and two vertically for mature crops and replants when possible. Errands require a reachable route in the same dimension and time out after two minutes. "Kai, stop" cancels. A restart never replays an errand.
- Say "Kai, we still need 12 more iron for your armor and an enchanting table", "Kai, we got 5 iron", "Kai, check off the enchanting table" and "Kai, what do we still need?" Repeat after a world reload. Remaining quantities are reported by the player. Repeating a need sets its balance. The checklist supports 24 different entries per world in kai-memory.json and is shared with NIM as reference. Clearing or disabling conversation memory clears the checklist and automatic places. Explicit Atlas marks remain.
- Two consecutive offline runs passed after correcting a Windows save issue. Checks include multi-item parsing, persistence beyond the chat window, quantity updates, memory clearing, landmark precedence, exact item selection and chest transfer. Live pathfinding, mine detection, crop harvesting and Fabric rendering remain untested.

## 0.14.1 - Body and Silent Wingman integration

Staged on 14 December 2026 in build/releases/0.14.1 with source.zip and companion-nim.jar (SHA-256 3D48D9DFF8F1F33D5157E2907D42772D499AA9D6C7A9DACE098C5555CEDCF876). Iris remained on 0.14.0 at review time. This snapshot excludes the concurrent Curiosity work.

- Mirrored gathering can animate only during the nine frames after a validated mining step. Tasks that take control stop further progress. Kai rechecks aim, both players' footing and nearby hazards before breaking a block. Approaches time out and the last swing can finish after the activity window closes.
- Food sharing takes priority over mirrored mining. Body and Wingman use one spare-bed check. Placing a bed triggers a fresh search on the next slow frame. Temporary cleanup checks both original bed entities, orientation, item and occupancy. An unloaded or replaced bed may be left behind.
- Both the release and the broader workspace snapshot passed offline checks. The latter required a missing Supplier import in Curiosity.java. Package checks confirmed Body, Wingman, Homestead and all mixin classes. No live game, NIM or world test.
- In a test world on 0.14.1 check /kai status, then chop near separate trees, aim at Kai's target, say "Kai, stop", resume with "Kai, follow me", and sleep with a spare bed in his bag. Check that morning cleanup leaves your bed alone. Home chest delivery uses Kai's own surplus. Player overflow hauling and fixed cave spacing remain unverified.

## 0.14.0 — Body timing and reactions

Installed on 14 December 2026 in Iris 26.1.2. Verified installed SHA-256 538FB3282905505833CEFB7228948E594774DE72F8EC0DF925FCC1A4E2F4CFCA and the previous JAR at companion-nim.jar.v013.bak. Source and JAR archived under build/releases/0.14.0.

- Kai updates body control every server tick, normally 20 times per second. Survey, planning, NIM scheduling and final block checks stay on the ten-tick loop. Existing defense runs on eligible frames with nearby threat searches every five ticks.
- Brief glances react to footsteps, container openings, explosions, distant mobs, your approach and eye contact. Path following gains jump and climb assistance. Kai crouches near drops and lava.
- Eating takes 32 ticks with particles and sound. The food must still be present and unreserved at completion. Kai can carry a backpack torch underground if his offhand is free. The villager renderer shows one item at a time, prioritizing the main hand. Carrying a torch does not create light.
- When idle at night, Kai can walk to a spare bed near yours and sleep while you sleep. This build includes the shared workspace Homestead controller. Silent Wingman is a separate task.
- The release build and offline checks passed, including gaze, sound ranges, mining timing and food reservations. Fabric injection, actual TPS and in-world behavior still need a live game check.

## 0.13.0 — Independent NIM planning

Installed on 14 December 2026 from build/releases/0.13.0. JAR SHA-256 104E5F190C366EBBBF64F4896A84F7A863A14B48A1A0060ED0F8CFEA0D4A91F6. The installed 0.11.0 file was backed up as companion-nim.jar.v011-before-013.bak. The release incorporates the 0.12.0 workspace source.

- In single-player chat say “Kai, do your own thing” for a fresh independent run. “Kai, work independently on exploring the hillside” supplies a broad direction. The model proposes the goal and one skill at a time from offers generated from current observations. Java validates and executes the choice. Ordinary requests and the old local helper still use their existing systems.
- Kai can walk to nearby terrain samples, scout logs, pick up eligible dropped wood supplies, turn carried planks into sticks, a table or a chest, regroup, or end a run. He can spend backpack planks. Independent planning does not grant free-form block breaking, mining or building. Walk destinations are bounded to loaded terrain within 48 horizontal blocks of the run origin. Routes can fail. Arrival, pickup and crafting are checked against game state. A failed skill is excluded on the next decision.
- “Kai, what is your goal?” reports progress. “Kai, stop” pauses. “Kai, resume your goal” starts another bounded run with the saved objective. New direct requests generally interrupt the run. Data in kai-goal.json includes the direction, goal, unfinished skill and last six results. It is separate from conversation memory. “Kai, forget your goal” clears this file. World reloads are paused until resumed.
- A run uses at most eight NIM requests, spaced at least 400 game ticks apart. Calls may use quota. Requests include game observations such as inventory, survey and landmark summaries, planning history and the chosen direction. No key is saved in goal history. A service error pauses the run. A stop invalidates pending results but cannot undo a request already sent.
- Offline tests passed for mock NIM decisions, failed path feedback, alternate selection, rejected responses, interrupted reloads, cancellation, quota bounds and regression checks. Live planner behavior remains unverified. On open ground start a run, inspect the goal, stop mid-action, reopen and resume. Confirm a blocked move causes a new choice rather than a success report.

## 0.10.1 — Local event recap

Staged in build/releases/0.10.1, SHA-256 F980F9A62C0C985B62227D1B6E159EA33052C85F0B19FB0B670196B0FF0E6529. The working source already identified itself as 0.10.0 while Fabric metadata still read 0.7.2. This release aligns both versions. The prior workspace was preserved in build/pre-0.10.1. The installed JAR differs from the verified archive and has been left unchanged.

- Say “Kai, catch me up” or “Kai, what did we do last time?” to read up to three recent event notes from this world in chronological order. This costs no NIM calls, does not repeat tasks and works while Kai is away. It uses the latest notes across sessions, not a complete timeline or a replay of chat.
- Offline tests passed for routing, reload, event order, the three-note limit, cleared and disabled memory, and the existing regression suite. In-game chat delivery remains unverified.
- In a test world with memory on, say “Kai, mark this as camp”, reopen the world and ask for a recap. Check the landmark appears once and asking again leaves the list unchanged.

## 0.7.2 — Sugar cane targeting

Staged in build/releases/0.7.2. SHA-256 29FB55668BDF29285A304086CFD90E635DE0BC24C12E8718F33B47337BAFAA6B. The installed JAR still differs from the verified archives. The pre-change workspace build and source are backed up in build/pre-0.7.2.

- The game log showed Kai finding sugar cane and later timing out. The previous harvesting check used collision shapes, which are empty for cane. Kai now checks the selected block outline after a collision miss. An intervening solid hit takes precedence, and unrelated outlines are ignored.
- The full offline suite passed, including Minecraft sugar cane and stone shape tests, misses and obstruction handling. Pathfinding, drops and full paper crafting still need live testing. Other causes of timeouts remain possible.
- After installation, try “Kai, make me paper” in a test world with accessible mature sugar cane and room for delivery. Check whether Kai collects cane and finishes the recipe. “Kai, stop” cancels the trip.

## 0.7.1 — Accurate delivery after interrupted crafting

Staged in build/releases/0.7.1 (SHA-256 76DAAB5B40C70BD57C61CF66BEA921C87AC5CA06D24F33D031EBD36463AF5C4A). The installed JAR (8FE490BD8C309501716B95DD100F6465A8DF8C1DF3B26A7196C4925F18192BD0) differs from the archived 0.7.0 release and the previous workspace build. It was left untouched. The pre-change workspace source and binary are in build/pre-0.7.1.

- On return, Kai checks actual quantities of finished items. Leftover ingredients no longer count as finished output. Empty returns no longer ask you to clear inventory space. Kai records partial deliveries accurately and removes completed entries from pending cargo.
- Offline compilation and tests passed, including missing paper with sugar cane left over, partial output and quantity caps. Live pathfinding and delivery are unverified. This change does not fix timeouts or unreachable ingredients.
- After installation, test in a disposable world with “Kai, make me paper” where sugar cane is scarce. Check “Kai, what are you carrying?” after a timeout. Compare against a successful run with supplies and a full player inventory. Only actual undelivered cargo should prompt you to make room.

## 0.7.0 — Talk to Kai in regular chat

Built and archived in build/releases/0.7.0. SHA-256 577BFEB68918DFCFB2335DE785E8B9D59D5EE23AC09D036A7871645CF8FC258F. The prior installed 0.6.2 hash is 0B9D1FA884AEF36FB7F4F2C39F3E3BA5942D6B544A6AA826EFC08CC0BD8BFFC7.

- Press T in your own single-player world and start with Kai or Hey Kai. Try “Kai, come here”, “Kai, get me four logs”, “Kai, make me a chest”, “Kai, guide me home” or “Kai, stop”. Wood and crafting requests can authorize tree cutting. No microphone is used.
- Only the /kai root and a free-text message remain in the command tree. Old shortcuts work when typed. The short help message replaces the menu. Unsupported questions addressed to Kai may use NIM and consume quota. Other chat bypasses Kai. Chat sent to Kai in single-player is handled locally before public chat transmission. Open-ended requests still send context to NVIDIA. /kai talk remains offline.
- Kai now handles additional wordings for wood orders and checks common NIM promises to gather wood against the actual player request. Recognized requests start an expedition, otherwise Kai asks for clarification.
- Test on land with “Kai, wait here” and “Kai, come back”, then “Kai, get me two logs”. Verify an unrelated chat message passes through normally. Test “Kai, remember our conversation” and “Kai, forget our conversation”. Offline routing, command tree, crafting, navigation logic and inventory tests passed. Live chat interception and in-game delivery are pending.

## 0.6.2 — Gathering and crafting without aiming

Installed and verified in the Iris 26.1.2 profile. The previous 0.5.0 JAR is backed up as companion-nim.jar.v050.bak. The installed SHA-256 is 0B9D1FA884AEF36FB7F4F2C39F3E3BA5942D6B544A6AA826EFC08CC0BD8BFFC7. This cumulative release includes 0.6.0 and 0.6.1.

- /kai wood gathers four logs. /kai gather 2 asks for exactly two. /kai make and /kai planks request four planks. /kai chest, /kai sticks, /kai table and /kai goal chest now use the bag, seek missing logs, craft and hand over the result. They can cut trees. /kai target is the only crosshair-based command.
- Try /kai ask go get me some wood or /kai talk make me a chest while looking at the sky. Common orders work locally. NIM can interpret other requests, subject to a local intent check. /kai stop cancels. /kai auto remains a short non-cutting routine.
- Use an open area away from builds. Recognition can include decorative trees. The search is limited to reachable loaded terrain, up to 64 blocks and four minutes. Keep space for delivery. /kai status shows progress.
- Offline tests passed for matching, rejecting unrelated and negative orders, missing ingredients, crafting, returned items, and all earlier suites. Live navigation and handoff still require in-game testing.

## 0.6.1 — Optional conversation memory

Staged in build/releases/0.6.1 with the 0.6.0 expedition features. Minecraft was still running v0.5.0. The archived JAR SHA-256 is C3703BCFE2213D5F749A33F6BC4846FF63064270023C5C687E7B8B5DB77A193C.

- /kai memory on lets subsequent NIM requests include up to four recent successful /kai ask exchanges. It starts off each world session. No conversation file is created by Kai. Regular Minecraft chat logs can still record replies. History increases request size and can affect quota. Offline commands and failed requests are excluded.
- /kai memory shows status, /kai memory clear forgets the exchanges and keeps the setting, and /kai memory off clears and disables it. Pending replies are ignored after a setting change.
- Test with /kai memory on, then /kai ask My favourite block is birch. Wait for the reply and at least ten seconds before /kai ask Which block did I just mention? Check /kai memory, then /kai memory off.
- Offline tests passed for session isolation, history bounds, request formatting, clearing, disabling and existing game logic. Live follow-up quality remains unverified. No live requests were made during the build.

## 0.6.0 — Tree expeditions and forest memory

Built and archived in build/releases/0.6.0 while the user was testing v0.5.0. The archived JAR SHA-256 is 3C2C8FE2B0E8802D35A209B4B6143B29F3005D50E454D92A4946D53F208A88FB. The previous v0.5.0 hash is D19CEA6E308F656116C19AF5790BC714D4EA4FBE56C7E0A8C30B03843E5EDD42.

- Start within 12 blocks of Kai. /kai explore looks for a likely natural tree, remembers it and returns without cutting. /kai forest lists up to three recent sightings in this dimension. Kai stores up to 24 spots in kai-forests.txt for the world.
- /kai gather 4 searches for four logs, breaks accessible trunk blocks and attempts delivery. Choose 1 to 16, default 4. /kai talk get me some wood and /kai ask bring me 4 logs also start local gathering without a model call. Requests in these forms authorize cutting even when a tree is outside your view.
- Kai checks line of sight within ten blocks, revisits remembered areas, then tries new waypoints within 64 blocks of the start. He rescans as he moves and uses recent positions for the return. Trips end the search after four minutes or earlier if unsuitable conditions arise. Stay in the same dimension and near the starting area. No chunks are intentionally force-loaded. Terrain, swimming, inactive chunks or lack of paths can interrupt the trip. Unfinished trips do not persist across world reloads.
- The search checks soil, vertical trunks, nearby construction blocks and nonpersistent leaves. This is a heuristic. Decorative trees can qualify. Try a wild forest away from builds. The mod can leave part of a trunk standing. Mob griefing and block drops must be on. /kai auto and /kai goal still do not break blocks by themselves.
- Test in an open area at least 12 blocks from trees. Use /kai explore, wait for the return, then /kai forest and /kai gather 2. Watch /kai status and verify only the new logs arrive in your inventory. If full, make room and use /kai give. /kai follow recalls him and /kai stop cancels and waits. /kai guide kai points to his last known position.
- Offline tests passed for request parsing, waypoint bounds, memory reloading, test trunks, rejection of artificial leaves and partial inventory handoffs. Live pathfinding, harvesting and return delivery still need in-game testing.
- Latest 0.5.0 game log confirmed a successful NIM reply, crafting sticks, saving a landmark and enabling compass guidance.

## 0.5.0 — Landmarks and compass

Installed and hash-verified on 13 December 2026. The 0.3.0 rollback copy is companion-nim.jar.v030.bak in the Iris directory.

- /kai mark mine saves a position per world. /kai marks lists saved names. Reusing a name updates that point.
- /kai guide mine, /kai guide home and /kai guide kai display direction, horizontal distance and height difference above the hotbar for up to two minutes. /kai compassoff clears it. This is a straight-line compass, not a safe path.
- /kai locate can now read a saved last position across sessions. The position is sampled every 30 seconds while Kai is loaded. It can lag behind. The guide targets a snapshot. Refresh it if Kai moves.
- Test by marking the entrance of a mine, walking away, restarting and using /kai guide mine. The compass should stop on arrival. Changing dimension should cancel guidance.
- Verified with temporary world files and automated coordinate, persistence and dimension checks. In-game overlay pending.

## 0.4.0 — Multi-step crafting goals

- /kai goal chest, /kai goal table and /kai goal sticks start a 60-second task. Kai checks his bag, requests missing ingredients, collects nearby loose wood and converts only as many logs as needed. He keeps extra planks.
- Give Kai room in his bag. Run /kai goal chest and drop two logs on dry ground near him. Step aside. Check /kai bag and use /kai give. Alternatively point at individual logs and run /kai wood. Use /kai stop to cancel.
- These simplified recipes work in the bag without a workstation. Goals use local rules. No NIM calls or unprompted block breaking.
- Tested 120 ingredient combinations, surplus materials and full-bag rollback. In-game timing and pathfinding pending.

## 0.3.1 — NIM recovery and offline conversation

- The 0.3.0 log recorded HTTP 404 for Gemma. The new default is NVIDIA Nemotron 3.5 Lightning when KAI_MODEL is unset. /kai model bolt and /kai model lightning select alternatives for the session. /kai model default resets to environment/default. Selecting a model does not make a network request.
- /kai talk follow me, /kai talk wait here, /kai talk hello and /kai talk find wood use a small offline phrase list. /kai ask falls back to those rules on failure. Failed calls never automatically retry another paid or quota-limited request.
- Test /kai ask Hello Kai. If the request fails, check the error before the offline response. For a 404 try /kai model bolt and ask again. HTTP 401/403 and 429 indicate access or quota problems. Never put an API key in chat.
- Verified request format, model switching options, response decoding and offline intent rules with synthetic cases. No live inference performed. Account access is unverified.

## 0.3.0 — Scouting and basic automation

- Added /kai auto for 60 seconds of following, scouting and collecting loose wood supplies. /kai stop cancels work. Added /kai sethome, /kai home, /kai scout, /kai sticks, /kai table and /kai chest.
- Logs confirm auto mode, an oak-log sighting and crafting four planks. Gemma returned HTTP 404.

## 0.2.1 — First model migration

- Switched the retired Llama configuration to Gemma, added /kai help via bare /kai and improved targeting feedback. Superseded by 0.3.1.

## 0.2.0 — Wood gathering

- /kai wood, /kai make, /kai bag, /kai planks, /kai give and /kai locate. Added swimming support and HTTP diagnostics.
- Logs confirm Kai collected two oak logs, crafted four planks and handed over five items.

## 0.1.0 — Companion prototype

- Automatic named villager spawning, following, waiting, nearby enemy warnings, /kai status and /kai ask. Spawn and follow confirmed in game.

## Build archive

Find versioned JARs in build/releases. Releases starting at 0.3.1 include source.zip. Only one Kai JAR should be active in the Iris folder. Run ./release.ps1 with an unused semantic version to build, run the offline tests and archive a new release. A compiled build still requires an in-game check.








