package companion;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;

/**
 * Dynamic AI architectural base builder for Kai.
 * Uses NIM ({@link Nim#designBase}) when online — or biomimetic prompt+biome synthesis offline —
 * to design unique custom bases (varying wood/stone/color palettes, 6 roof silhouettes,
 * 1-3 floors, corner turrets, specialized wings, yards, utilities, and custom detail ops),
 * compiles and validates structural integrity cleanly, gathers/crafts in Survival or builds in Creative.
 */
final class Builder {
    enum Style {
        TIMBER_LODGE("Grand Timber Lodge", 5, 6, 10, 24, 96, 4),
        FORTIFIED_KEEP("Stone Bastion Keep", 6, 6, 8, 20, 128, 4),
        WATCHTOWER("Timber & Stone Watchtower", 4, 4, 14, 24, 72, 4);

        final String displayName;
        final int halfWidth;
        final int halfDepth;
        final int height;
        final int targetLogs;
        final int targetStone;
        final int targetCoal;

        Style(String displayName, int halfWidth, int halfDepth, int height,
              int targetLogs, int targetStone, int targetCoal) {
            this.displayName = displayName;
            this.halfWidth = halfWidth;
            this.halfDepth = halfDepth;
            this.height = height;
            this.targetLogs = targetLogs;
            this.targetStone = targetStone;
            this.targetCoal = targetCoal;
        }
    }

    enum Phase {
        FOUNDATION,
        WALLS,
        ROOF,
        UTILITIES,
        DECOR
    }

    enum MultiKind {
        SINGLE,
        DOOR,
        BED,
        DOUBLE_CHEST
    }

    record BuildStep(
        BlockPos pos,
        BlockState state,
        Phase phase,
        MultiKind multi,
        Direction worldFacing,
        Block primaryBlock,
        Block fallbackBlock,
        String roleTag
    ) {}

    record MaterialPlan(int logsNeeded, int stoneNeeded, int coalNeeded) {
        boolean readyForSurvivalBuild() {
            return logsNeeded == 0 && stoneNeeded == 0;
        }
    }

    record DesignOp(String op, int dx1, int dy1, int dz1, int dx2, int dy2, int dz2, String blockId, String meta) {
        DesignOp(String op, int dx1, int dy1, int dz1, int dx2, int dy2, int dz2, String blockId) {
            this(op, dx1, dy1, dz1, dx2, dy2, dz2, blockId, "");
        }
    }

    record Design(
        String title,
        String wood,
        String stone,
        String accent,
        String color,
        String roof,
        int width,
        int depth,
        int floors,
        boolean porch,
        boolean chimney,
        String wing,
        String towerCorner,
        String yard,
        Set<String> utilities,
        List<DesignOp> ops,
        String mode
    ) {
        Design(String title, String wood, String stone, String accent, String color, String roof,
               int width, int depth, int floors, boolean porch, boolean chimney,
               String wing, String towerCorner, String yard, Set<String> utilities, List<DesignOp> ops) {
            this(title, wood, stone, accent, color, roof, width, depth, floors, porch, chimney, wing, towerCorner, yard, utilities, ops, "base");
        }

        boolean isFreeform() { return "freeform".equals(mode); }
        int halfWidth() { return (width - 1) / 2; }
        int halfDepth() { return (depth - 1) / 2; }
        int clearHalfWidth() { return halfWidth() + (isFreeform() ? 2 : 2 + (!"none".equals(wing) ? 5 : 0)); }
        int clearHalfDepth() { return halfDepth() + (isFreeform() ? 2 : (porch ? 4 : 2) + (!"none".equals(yard) ? 3 : 0)); }
        int heightEstimate() { return isFreeform() ? 14 : floors * 4 + 10; }
        int targetLogs() {
            if (isFreeform()) {
                int w = 0;
                for (var o : ops) if (o.blockId().contains("oak") || o.blockId().contains("wood") || o.blockId().contains("log")
                    || o.blockId().contains("planks") || o.blockId().contains("fence") || o.blockId().contains("cherry")
                    || o.blockId().contains("spruce") || o.blockId().contains("bamboo")) w += 4;
                return Math.min(28, w);
            }
            return Math.min(48, 12 + floors * 6 + (!"none".equals(wing) ? 6 : 0) + (width + depth) / 2);
        }
        int targetStone() {
            if (isFreeform()) return Math.min(120, Math.max(24, ops.size() * 6 + width * 2));
            return Math.min(160, 40 + floors * 20 + width * 3 + depth * 3 + (!"none".equals(towerCorner) ? 24 : 0));
        }
        int targetCoal() {
            if (isFreeform()) return ops.stream().anyMatch(o -> o.op().equals("lantern") || o.op().contains("torch") || o.blockId().contains("lantern")) ? 2 : 0;
            return Math.min(8, 3 + floors);
        }
    }

    private static final Set<String> WOOD_FAMILIES = Set.of(
        "oak", "spruce", "birch", "dark_oak", "acacia", "jungle",
        "cherry", "mangrove", "bamboo", "pale_oak", "crimson", "warped"
    );

    private static final Set<String> STONE_FAMILIES = Set.of(
        "stone_bricks", "cobblestone", "deepslate_bricks", "cobbled_deepslate",
        "blackstone", "polished_blackstone_bricks", "sandstone", "red_sandstone",
        "bricks", "mud_bricks", "andesite", "quartz"
    );

    private static final Set<String> DYE_COLORS = Set.of(
        "clear", "white", "red", "blue", "cyan", "pink", "purple", "orange",
        "yellow", "lime", "green", "light_blue", "magenta", "gray", "brown", "black"
    );

    private static final Set<String> ROOF_STYLES = Set.of(
        "gabled", "pagoda", "battlement", "dome", "flat_modern", "spire"
    );

    private static final Set<String> WING_TYPES = Set.of(
        "none", "greenhouse", "forge", "library", "armory", "stables"
    );

    private static final Set<String> TOWER_CORNERS = Set.of(
        "none", "front_left", "front_right", "back_left", "back_right"
    );

    private static final Set<String> YARD_TYPES = Set.of(
        "none", "lantern_path", "garden_fountain", "perimeter_fence"
    );

    private static final Set<String> BUILD_MODES = Set.of("base", "freeform");

    private static final Set<String> ALLOWED_OPS = Set.of(
        "fill", "box", "hollow_box", "walls", "clear", "carve", "air",
        "cylinder", "circle", "ring", "dome", "sphere", "cone", "spire", "arch",
        "pillar", "stair", "slab", "water", "lantern", "wall_torch", "torch",
        "flower", "door", "bed", "double_chest", "furnace", "crafting_table", "ladder", "set"
    );

    private Builder() {}

    static Style parseStyle(String prompt) {
        if (prompt == null || prompt.isBlank()) return Style.TIMBER_LODGE;
        String w = prompt.toLowerCase(Locale.ROOT);
        if (w.contains("castle") || w.contains("keep") || w.contains("fortress")
                || w.contains("fort") || w.contains("bastion") || w.contains("bunker")
                || w.contains("stone base") || w.contains("stronghold")) {
            return Style.FORTIFIED_KEEP;
        }
        if (w.contains("tower") || w.contains("watchtower") || w.contains("lookout")
                || w.contains("outpost") || w.contains("spire")) {
            return Style.WATCHTOWER;
        }
        return Style.TIMBER_LODGE;
    }

    static Design designForPreset(Style style) {
        return switch (style) {
            case FORTIFIED_KEEP -> new Design(
                "Stone Bastion Keep", "oak", "stone_bricks", "spruce", "clear", "battlement",
                11, 11, 1, false, false, "armory", "front_right", "lantern_path",
                Set.of("double_chest", "furnaces", "smoker", "blast_furnace", "crafting_table", "beds", "bookshelves", "anvil"),
                List.of()
            );
            case WATCHTOWER -> new Design(
                "Timber & Stone Watchtower", "oak", "stone_bricks", "spruce", "clear", "spire",
                7, 7, 3, false, false, "none", "none", "lantern_path",
                Set.of("double_chest", "furnaces", "blast_furnace", "crafting_table", "beds", "bookshelves"),
                List.of()
            );
            case TIMBER_LODGE -> new Design(
                "Grand Timber Lodge", "oak", "stone_bricks", "spruce", "clear", "gabled",
                9, 9, 1, true, true, "none", "none", "lantern_path",
                Set.of("double_chest", "furnaces", "smoker", "blast_furnace", "crafting_table", "beds", "bookshelves"),
                List.of()
            );
        };
    }

    static Design fallbackDesign(String prompt, String biomeId, SimpleContainer bag) {
        String p = prompt == null ? "" : prompt.toLowerCase(Locale.ROOT);
        String b = biomeId == null ? "" : biomeId.toLowerCase(Locale.ROOT);

        // 1) Pick primary wood from prompt -> biome -> carried logs -> oak
        String wood = detectWoodHint(p);
        if (wood == null) wood = detectWoodHint(b);
        if (wood == null && bag != null) wood = detectCarriedWood(bag);
        if (wood == null) wood = "oak";

        // 2) Pick masonry from prompt -> biome -> stone_bricks
        String stone = detectStoneHint(p);
        if (stone == null) {
            if (b.contains("desert") || b.contains("beach")) stone = "sandstone";
            else if (b.contains("badlands")) stone = "red_sandstone";
            else if (b.contains("swamp") || b.contains("mangrove")) stone = "mud_bricks";
            else if (b.contains("taiga") || b.contains("snow") || b.contains("frozen") || b.contains("peaks")) stone = "cobblestone";
            else if (b.contains("cherry") || b.contains("deep") || b.contains("dark_forest")) stone = "deepslate_bricks";
            else if (b.contains("nether") || b.contains("basalt")) stone = "blackstone";
            else stone = "stone_bricks";
        }

        String accent = detectAccentWood(p, wood);
        String color = detectColorHint(p);
        if (color == null) {
            if ("cherry".equals(wood)) color = "pink";
            else if ("warped".equals(wood)) color = "cyan";
            else if ("crimson".equals(wood)) color = "red";
            else if ("sandstone".equals(stone) || "red_sandstone".equals(stone)) color = "orange";
            else color = "red";
        }

        boolean hasBaseNoun = p.contains("base") || p.contains("house") || p.contains("home") || p.contains("cabin")
            || p.contains("lodge") || p.contains("cottage") || p.contains("castle") || p.contains("fort")
            || p.contains("keep") || p.contains("stronghold") || p.contains("bastion") || p.contains("bunker")
            || p.contains("villa") || p.contains("mansion") || p.contains("tower") || p.contains("pagoda")
            || p.contains("greenhouse") || p.contains("library") || p.contains("forge") || p.contains("armory")
            || p.contains("stable");
        boolean wantsFreeform = !hasBaseNoun && (p.contains("fountain") || p.contains("waterfall") || p.contains("well")
            || p.contains("bridge") || p.contains("gazebo") || p.contains("pavilion") || p.contains("shrine")
            || p.contains("statue") || p.contains("monument") || p.contains("obelisk") || p.contains("arch")
            || p.contains("garden") || p.contains("courtyard") || p.contains("portal"));

        if (wantsFreeform) {
            return buildOfflineFreeformDesign(p, wood, stone, accent, color);
        }

        // 3) Pick silhouette & dimensions from prompt / biome
        String roof = "gabled";
        int width = 9, depth = 9, floors = 1;
        boolean porch = true, chimney = true;
        String wing = "none", towerCorner = "none", yard = "lantern_path";

        if (p.contains("pagoda") || p.contains("japanese") || p.contains("oriental") || p.contains("temple") || b.contains("cherry")) {
            roof = "pagoda"; floors = 2; width = 11; depth = 9; chimney = false; yard = "garden_fountain";
        } else if (p.contains("castle") || p.contains("keep") || p.contains("fort") || p.contains("stronghold") || p.contains("bunker")) {
            roof = "battlement"; width = 11; depth = 11; floors = 2; porch = false; chimney = false; towerCorner = "front_right"; yard = "perimeter_fence";
        } else if (p.contains("tower") || p.contains("watchtower") || p.contains("wizard") || p.contains("spire") || p.contains("lookout")) {
            roof = "spire"; width = 7; depth = 7; floors = 3; porch = false; chimney = false;
        } else if (p.contains("dome") || p.contains("observatory") || p.contains("desert")) {
            roof = "dome"; width = 11; depth = 11; chimney = false; yard = "garden_fountain";
        } else if (p.contains("modern") || p.contains("villa") || p.contains("mansion") || "quartz".equals(stone)) {
            roof = "flat_modern"; width = 11; depth = 9; floors = 2; chimney = false; yard = "garden_fountain";
        }

        if (p.contains("huge") || p.contains("giant") || p.contains("grand") || p.contains("mansion") || p.contains("palace")) {
            width = Math.max(width, 13); depth = Math.max(depth, 11); floors = Math.max(floors, 2);
        } else if (p.contains("big") || p.contains("large") || p.contains("spacious")) {
            width = Math.max(width, 11); depth = Math.max(depth, 11);
        } else if (p.contains("small") || p.contains("tiny") || p.contains("compact") || p.contains("starter")) {
            width = 7; depth = 7; floors = 1;
        }
        if (p.contains("2 floor") || p.contains("two floor") || p.contains("two story") || p.contains("2 story")) floors = 2;
        if (p.contains("3 floor") || p.contains("three floor") || p.contains("three story") || p.contains("3 story")) floors = 3;

        if (p.contains("greenhouse") || p.contains("garden") || p.contains("farm") || p.contains("botanical")) wing = "greenhouse";
        else if (p.contains("forge") || p.contains("smithy") || p.contains("blacksmith")) wing = "forge";
        else if (p.contains("library") || p.contains("enchant") || p.contains("wizard") || p.contains("study")) wing = "library";
        else if (p.contains("armory") || p.contains("vault") || p.contains("storage")) wing = "armory";
        else if (p.contains("stable") || p.contains("barn") || p.contains("horse")) wing = "stables";
        else if (width >= 11 && "none".equals(wing)) wing = "battlement".equals(roof) ? "armory" : "forge";

        if (p.contains("fountain") || p.contains("pool") || p.contains("courtyard")) yard = "garden_fountain";
        else if (p.contains("fence") || p.contains("walled")) yard = "perimeter_fence";

        var utils = new LinkedHashSet<>(List.of("double_chest", "furnaces", "smoker", "blast_furnace", "crafting_table", "beds", "bookshelves"));
        if (p.contains("enchant") || p.contains("wizard") || "library".equals(wing) || floors >= 2) utils.add("enchanting");
        if (p.contains("anvil") || p.contains("forge") || "forge".equals(wing) || "armory".equals(wing)) utils.add("anvil");
        if (p.contains("brew") || p.contains("potion") || p.contains("wizard")) utils.add("brewing");

        String capWood = capitalize(wood.replace('_', ' '));
        String title = switch (roof) {
            case "pagoda" -> capWood + " Blossom Pagoda";
            case "battlement" -> capWood + " & " + capitalize(stone.replace('_', ' ')) + " Keep";
            case "spire" -> capWood + " Lookout Spire";
            case "dome" -> capitalize(stone.replace('_', ' ')) + " Dome Villa";
            case "flat_modern" -> "Modern " + capWood + " Villa";
            default -> "Grand " + capWood + " Lodge";
        };

        return new Design(title, wood, stone, accent, color, roof, width, depth, floors, porch, chimney, wing, towerCorner, yard, Set.copyOf(utils), List.of());
    }

    static Design decodeDesign(String raw) {
        if (raw == null || raw.isBlank()) throw new IllegalArgumentException("Empty design JSON");
        var obj = JsonParser.parseString(raw).getAsJsonObject();

        String title = cleanTitle(strOr(obj, "title", "Custom Companion Base"));
        String wood = normalizeEnum(strOr(obj, "wood", "oak"), WOOD_FAMILIES, "oak");
        String stone = normalizeStone(strOr(obj, "stone", "stone_bricks"));
        String accent = normalizeEnum(strOr(obj, "accent", wood.equals("spruce") ? "oak" : "spruce"), WOOD_FAMILIES, "spruce");
        String color = normalizeEnum(strOr(obj, "color", "red"), DYE_COLORS, "red");
        String roof = normalizeEnum(strOr(obj, "roof", "gabled"), ROOF_STYLES, "gabled");

        int width = clampOdd(intOr(obj, "width", 9), 7, 15);
        int depth = clampOdd(intOr(obj, "depth", 9), 7, 15);
        int floors = Math.max(1, Math.min(3, intOr(obj, "floors", 1)));
        boolean porch = boolOr(obj, "porch", "gabled".equals(roof) || "pagoda".equals(roof));
        boolean chimney = boolOr(obj, "chimney", "gabled".equals(roof));
        String wing = normalizeEnum(strOr(obj, "wing", "none"), WING_TYPES, "none");
        String towerCorner = normalizeEnum(strOr(obj, "towerCorner", "none"), TOWER_CORNERS, "none");
        String yard = normalizeEnum(strOr(obj, "yard", "lantern_path"), YARD_TYPES, "lantern_path");

        var utils = new LinkedHashSet<>(List.of("double_chest", "furnaces", "crafting_table", "beds"));
        if (obj.has("utilities") && obj.get("utilities").isJsonArray()) {
            for (var el : obj.getAsJsonArray("utilities")) {
                if (!el.isJsonPrimitive()) continue;
                String u = el.getAsString().toLowerCase(Locale.ROOT).trim().replace(' ', '_');
                if (Set.of("double_chest", "furnaces", "smoker", "blast_furnace", "crafting_table",
                        "beds", "enchanting", "anvil", "brewing", "bookshelves", "stonecutter").contains(u)) {
                    utils.add(u);
                }
            }
        }

        var ops = new ArrayList<DesignOp>();
        if (obj.has("ops") && obj.get("ops").isJsonArray()) {
            for (var el : obj.getAsJsonArray("ops")) {
                if (ops.size() >= 64 || !el.isJsonObject()) break;
                var opObj = el.getAsJsonObject();
                String kind = normalizeEnum(strOr(opObj, "op", ""), ALLOWED_OPS, "");
                if (kind.isEmpty()) continue;
                boolean airKind = Set.of("clear", "carve", "air").contains(kind);
                String blockId = strOr(opObj, "block", kind.equals("water") ? "water" : (airKind ? "air" : "oak_planks"))
                    .toLowerCase(Locale.ROOT).trim();
                if (!airKind && !isSafeCustomBlockId(blockId)) continue;
                int dx1 = clamp(intOr(opObj, "dx1", 0), -14, 14);
                int dy1 = clamp(intOr(opObj, "dy1", 0), -2, 20);
                int dz1 = clamp(intOr(opObj, "dz1", 0), -14, 14);
                int dx2 = clamp(intOr(opObj, "dx2", dx1), -14, 14);
                int dy2 = clamp(intOr(opObj, "dy2", dy1), -2, 20);
                int dz2 = clamp(intOr(opObj, "dz2", dz1), -14, 14);
                String meta = strOr(opObj, "meta", "").toLowerCase(Locale.ROOT).trim();
                if (meta.length() > 32) meta = meta.substring(0, 32);
                ops.add(new DesignOp(kind, dx1, dy1, dz1, dx2, dy2, dz2, blockId, meta));
            }
        }

        String rawMode = strOr(obj, "mode", "");
        String mode = normalizeEnum(rawMode, BUILD_MODES, "");
        if (mode.isEmpty()) {
            boolean explicitBase = obj.has("roof") || obj.has("floors") || obj.has("wing");
            mode = (!explicitBase && ops.size() >= 4) ? "freeform" : "base";
        }

        return new Design(title, wood, stone, accent, color, roof, width, depth, floors,
            porch, chimney, wing, towerCorner, yard, Set.copyOf(utils), List.copyOf(ops), mode);
    }

    private static Design buildOfflineFreeformDesign(String p, String wood, String stone, String accent, String color) {
        StoneSet st = StoneSet.resolve(stone);
        WoodSet wd = WoodSet.resolve(wood);
        String stBlock = idOf(st.block()), stTrim = idOf(st.trim()), stSlab = idOf(st.slab()), stWall = idOf(st.wall()), stStair = idOf(st.stairs());
        String wdPlanks = idOf(wd.planks()), wdLog = idOf(wd.stripped()), wdFence = idOf(wd.fence()), wdSlab = idOf(wd.slab()), wdStair = idOf(wd.stairs());
        var ops = new ArrayList<DesignOp>();

        if (p.contains("bridge")) {
            ops.add(new DesignOp("fill", -2, -1, -7, 2, -1, 7, stBlock));
            ops.add(new DesignOp("arch", -2, 0, -6, 2, 4, 6, stBlock));
            ops.add(new DesignOp("fill", -1, 1, -6, 1, 1, 6, wdPlanks));
            ops.add(new DesignOp("fill", -1, 2, -2, 1, 2, 2, wdPlanks));
            ops.add(new DesignOp("fill", -2, 2, -6, -2, 2, 6, wdFence));
            ops.add(new DesignOp("fill", 2, 2, -6, 2, 2, 6, wdFence));
            for (int z : new int[]{-6, 0, 6}) {
                ops.add(new DesignOp("pillar", -2, 1, z, -2, 3, z, wdLog));
                ops.add(new DesignOp("pillar", 2, 1, z, 2, 3, z, wdLog));
                ops.add(new DesignOp("lantern", -2, 4, z, -2, 4, z, "lantern"));
                ops.add(new DesignOp("lantern", 2, 4, z, 2, 4, z, "lantern"));
            }
            return new Design(capitalize(wood.replace('_', ' ')) + " & Stone Arch Bridge",
                wood, stone, accent, color, "flat_modern", 7, 13, 1, false, false, "none", "none", "none",
                Set.of(), List.copyOf(ops), "freeform");
        }

        if (p.contains("gazebo") || p.contains("pavilion") || p.contains("shrine")) {
            ops.add(new DesignOp("cylinder", 0, -1, 0, 4, -1, 0, stBlock));
            ops.add(new DesignOp("cylinder", 0, -1, 0, 3, -1, 0, wdPlanks));
            for (int[] c : new int[][]{{-3, -3}, {3, -3}, {-3, 3}, {3, 3}}) {
                ops.add(new DesignOp("pillar", c[0], 0, c[1], c[0], 3, c[1], wdLog));
                ops.add(new DesignOp("lantern", c[0], 1, c[1], c[0], 1, c[1], "lantern"));
            }
            ops.add(new DesignOp("ring", 0, 0, 0, 4, 0, 0, stWall, "ring"));
            ops.add(new DesignOp("clear", -1, 0, 4, 1, 1, 4, "air"));
            ops.add(new DesignOp("cone", 0, 4, 0, 5, 8, 0, wdSlab));
            ops.add(new DesignOp("pillar", 0, 0, 0, 0, 1, 0, stTrim));
            ops.add(new DesignOp("lantern", 0, 2, 0, 0, 2, 0, "lantern"));
            ops.add(new DesignOp("flower", -2, 0, -2, -2, 0, -2, "potted_oxeye_daisy"));
            ops.add(new DesignOp("flower", 2, 0, -2, 2, 0, -2, "potted_poppy"));
            return new Design(capitalize(wood.replace('_', ' ')) + " Garden Gazebo",
                wood, stone, accent, color, "spire", 9, 9, 1, false, false, "none", "none", "none",
                Set.of(), List.copyOf(ops), "freeform");
        }

        if (p.contains("statue") || p.contains("monument") || p.contains("obelisk") || p.contains("portal")) {
            ops.add(new DesignOp("fill", -3, -1, -3, 3, -1, 3, stBlock));
            ops.add(new DesignOp("fill", -2, 0, -2, 2, 0, 2, stTrim));
            ops.add(new DesignOp("pillar", 0, 1, 0, 0, 7, 0, stBlock));
            ops.add(new DesignOp("pillar", -1, 1, -1, -1, 3, -1, stWall));
            ops.add(new DesignOp("pillar", 1, 1, -1, 1, 3, -1, stWall));
            ops.add(new DesignOp("pillar", -1, 1, 1, -1, 3, 1, stWall));
            ops.add(new DesignOp("pillar", 1, 1, 1, 1, 3, 1, stWall));
            ops.add(new DesignOp("set", 0, 8, 0, 0, 8, 0, "amethyst_block"));
            ops.add(new DesignOp("lantern", -1, 4, -1, -1, 4, -1, "lantern"));
            ops.add(new DesignOp("lantern", 1, 4, 1, 1, 4, 1, "lantern"));
            return new Design(capitalize(stone.replace('_', ' ')) + " Monument",
                wood, stone, accent, color, "spire", 7, 7, 1, false, false, "none", "none", "none",
                Set.of(), List.copyOf(ops), "freeform");
        }

        // Default rich multi-tiered courtyard Fountain / Well / Water feature
        ops.add(new DesignOp("cylinder", 0, -1, 0, 5, -1, 0, stBlock));
        ops.add(new DesignOp("cylinder", 0, -1, 0, 4, -1, 0, stTrim));
        ops.add(new DesignOp("ring", 0, 0, 0, 4, 0, 0, stSlab, "bottom"));
        ops.add(new DesignOp("cylinder", 0, 0, 0, 3, 0, 0, "water"));
        ops.add(new DesignOp("pillar", 0, 0, 0, 0, 3, 0, stTrim));
        ops.add(new DesignOp("ring", 0, 2, 0, 1, 2, 0, stSlab, "top"));
        ops.add(new DesignOp("set", 0, 3, 0, 0, 3, 0, "sea_lantern"));
        ops.add(new DesignOp("water", 0, 4, 0, 0, 4, 0, "water"));
        for (int[] c : new int[][]{{-4, -4}, {4, -4}, {-4, 4}, {4, 4}}) {
            ops.add(new DesignOp("pillar", c[0], 0, c[1], c[0], 1, c[1], stWall));
            ops.add(new DesignOp("lantern", c[0], 2, c[1], c[0], 2, c[1], "lantern"));
        }
        ops.add(new DesignOp("stair", -1, 0, 5, 1, 0, 5, wdStair, "north"));
        ops.add(new DesignOp("stair", -1, 0, -5, 1, 0, -5, wdStair, "south"));
        ops.add(new DesignOp("flower", -2, 0, 5, -2, 0, 5, "potted_oxeye_daisy"));
        ops.add(new DesignOp("flower", 2, 0, 5, 2, 0, 5, "potted_poppy"));
        return new Design("Grand " + capitalize(stone.replace('_', ' ')) + " Courtyard Fountain",
            wood, stone, accent, color, "flat_modern", 11, 11, 1, false, false, "none", "none", "none",
            Set.of(), List.copyOf(ops), "freeform");
    }

    private static String idOf(Block b) {
        return BuiltInRegistries.BLOCK.getKey(b).getPath();
    }

    private static String detectWoodHint(String text) {
        if (text.contains("cherry")) return "cherry";
        if (text.contains("dark oak") || text.contains("dark_oak")) return "dark_oak";
        if (text.contains("pale oak") || text.contains("pale_oak") || text.contains("pale_garden")) return "pale_oak";
        if (text.contains("spruce") || text.contains("pine") || text.contains("nordic") || text.contains("taiga")) return "spruce";
        if (text.contains("birch")) return "birch";
        if (text.contains("acacia") || text.contains("savanna")) return "acacia";
        if (text.contains("jungle")) return "jungle";
        if (text.contains("mangrove") || text.contains("swamp")) return "mangrove";
        if (text.contains("bamboo")) return "bamboo";
        if (text.contains("crimson")) return "crimson";
        if (text.contains("warped")) return "warped";
        if (text.contains("oak")) return "oak";
        return null;
    }

    private static String detectCarriedWood(SimpleContainer bag) {
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (s.isEmpty() || !(s.getItem() instanceof BlockItem bi)) continue;
            if (!Wood.RECIPES.containsKey(bi.getBlock()) && !Wood.RECIPES.containsValue(s.getItem())) continue;
            String p = BuiltInRegistries.ITEM.getKey(s.getItem()).getPath()
                .replaceFirst("_(?:log|wood|stem|hyphae|planks|block)$", "");
            if (WOOD_FAMILIES.contains(p)) return p;
        }
        return null;
    }

    private static String detectStoneHint(String text) {
        if (text.contains("polished blackstone")) return "polished_blackstone_bricks";
        if (text.contains("blackstone") || text.contains("nether") || text.contains("obsidian")) return "blackstone";
        if (text.contains("deepslate brick")) return "deepslate_bricks";
        if (text.contains("deepslate")) return "cobbled_deepslate";
        if (text.contains("red sandstone")) return "red_sandstone";
        if (text.contains("sandstone")) return "sandstone";
        if (text.contains("mud brick") || text.contains("mud")) return "mud_bricks";
        if (text.contains("quartz") || text.contains("modern") || text.contains("marble") || text.contains("white")) return "quartz";
        if (text.contains("andesite")) return "andesite";
        if (text.contains("cobble")) return "cobblestone";
        if (text.contains("red brick") || text.contains("brick house")) return "bricks";
        if (text.contains("stone")) return "stone_bricks";
        return null;
    }

    private static String detectAccentWood(String p, String mainWood) {
        if ("spruce".equals(mainWood)) return "dark_oak";
        if ("cherry".equals(mainWood) || "birch".equals(mainWood)) return "dark_oak";
        if ("oak".equals(mainWood)) return "spruce";
        return "spruce";
    }

    private static String detectColorHint(String text) {
        for (String c : List.of("light_blue", "magenta", "purple", "pink", "cyan", "lime",
                "blue", "red", "orange", "yellow", "green", "black", "white", "gray", "brown")) {
            if (text.contains(c.replace('_', ' '))) return c;
        }
        return null;
    }

    private static String cleanTitle(String raw) {
        String s = raw.replaceAll("[^\\p{Print}]", "").replace("\u00a7", "").strip();
        if (s.startsWith("/")) s = s.substring(1).strip();
        if (s.isEmpty()) return "Custom Base";
        return s.length() <= 55 ? s : s.substring(0, 52) + "...";
    }

    private static String normalizeEnum(String v, Set<String> allowed, String fallback) {
        if (v == null) return fallback;
        String norm = v.toLowerCase(Locale.ROOT).trim().replace('-', '_').replace(' ', '_');
        if (norm.equals("darkoak")) norm = "dark_oak";
        else if (norm.equals("paleoak") || norm.equals("pale")) norm = "pale_oak";
        else if (norm.equals("cherry_blossom")) norm = "cherry";
        else if (norm.equals("flat")) norm = "flat_modern";
        else if (norm.equals("fountain") || norm.equals("garden")) norm = "garden_fountain";
        else if (norm.equals("fence")) norm = "perimeter_fence";
        else if (norm.equals("path") || norm.equals("lanterns")) norm = "lantern_path";
        return allowed.contains(norm) ? norm : fallback;
    }

    private static String normalizeStone(String v) {
        String norm = normalizeEnum(v, STONE_FAMILIES, "");
        if (!norm.isEmpty()) return norm;
        if (v != null && v.toLowerCase(Locale.ROOT).contains("deepslate")) return "deepslate_bricks";
        if (v != null && v.toLowerCase(Locale.ROOT).contains("sandstone")) return "sandstone";
        if (v != null && v.toLowerCase(Locale.ROOT).contains("blackstone")) return "blackstone";
        if (v != null && v.toLowerCase(Locale.ROOT).contains("quartz")) return "quartz";
        return "stone_bricks";
    }

    private static int clampOdd(int val, int min, int max) {
        int c = Math.max(min, Math.min(max, val));
        return (c % 2 == 0) ? Math.min(max, c + 1) : c;
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static String strOr(JsonObject obj, String key, String def) {
        return (obj.has(key) && obj.get(key).isJsonPrimitive()) ? obj.get(key).getAsString() : def;
    }

    private static int intOr(JsonObject obj, String key, int def) {
        try { return obj.has(key) && obj.get(key).isJsonPrimitive() ? obj.get(key).getAsInt() : def; }
        catch (RuntimeException e) { return def; }
    }

    private static boolean boolOr(JsonObject obj, String key, boolean def) {
        try { return obj.has(key) && obj.get(key).isJsonPrimitive() ? obj.get(key).getAsBoolean() : def; }
        catch (RuntimeException e) { return def; }
    }

    private static String capitalize(String s) {
        if (s == null || s.isEmpty()) return "";
        var sb = new StringBuilder();
        for (String w : s.split("\\s+")) {
            if (w.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }

    static boolean isSafeCustomBlockId(String id) {
        if (id == null || id.isBlank() || id.length() > 64) return false;
        Block b = lookupBlock(id, null);
        if (b == null || b == Blocks.AIR) return false;
        return b != Blocks.BEDROCK && b != Blocks.BARRIER && b != Blocks.TNT
            && b != Blocks.LAVA && b != Blocks.FIRE && b != Blocks.SOUL_FIRE
            && b != Blocks.COMMAND_BLOCK && b != Blocks.CHAIN_COMMAND_BLOCK && b != Blocks.REPEATING_COMMAND_BLOCK
            && b != Blocks.SPAWNER && b != Blocks.TRIAL_SPAWNER && b != Blocks.END_PORTAL && b != Blocks.NETHER_PORTAL;
    }

    static boolean placeDoor(ServerLevel level, BlockPos pos, BlockState lower) {
        if (!level.isEmptyBlock(pos.above()) && !level.getBlockState(pos.above()).canBeReplaced()) return false;
        BlockState upper = lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
        if (!level.setBlock(pos, lower, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE)) return false;
        if (!level.setBlock(pos.above(), upper, Block.UPDATE_CLIENTS)) {
            level.removeBlock(pos, false);
            return false;
        }
        level.updateNeighborsAt(pos, lower.getBlock());
        level.updateNeighborsAt(pos.above(), lower.getBlock());
        return true;
    }

    static boolean placeBed(ServerLevel level, BlockPos foot, Direction facing, BlockState footState) {
        BlockPos head = foot.relative(facing);
        BlockState headState = footState.setValue(BedBlock.PART, BedPart.HEAD);
        if (!level.setBlock(foot, footState, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE)) return false;
        if (!level.setBlock(head, headState, Block.UPDATE_CLIENTS)) {
            level.removeBlock(foot, false);
            return false;
        }
        level.updateNeighborsAt(foot, footState.getBlock());
        level.updateNeighborsAt(head, footState.getBlock());
        return true;
    }

    private static Block lookupBlock(String pathOrId, Block fallback) {
        if (pathOrId == null || pathOrId.isBlank()) return fallback;
        String clean = pathOrId.trim().toLowerCase(Locale.ROOT);
        Identifier id = Identifier.tryParse(clean.contains(":") ? clean : "minecraft:" + clean);
        if (id == null) return fallback;
        return BuiltInRegistries.BLOCK.getOptional(id).orElse(fallback);
    }

    private record WoodSet(Block log, Block stripped, Block planks, Block stairs, Block slab, Block fence, Block fenceGate, Block door, Block trapdoor) {
        static WoodSet resolve(String family) {
            String f = WOOD_FAMILIES.contains(family) ? family : "oak";
            boolean bamboo = "bamboo".equals(f);
            boolean nether = "crimson".equals(f) || "warped".equals(f);
            Block log = lookupBlock(bamboo ? "bamboo_block" : (nether ? f + "_stem" : f + "_log"), Blocks.OAK_LOG);
            Block stripped = lookupBlock(bamboo ? "stripped_bamboo_block" : (nether ? "stripped_" + f + "_stem" : "stripped_" + f + "_log"), Blocks.STRIPPED_OAK_LOG);
            Block planks = lookupBlock(f + "_planks", Blocks.OAK_PLANKS);
            Block stairs = lookupBlock(f + "_stairs", Blocks.OAK_STAIRS);
            Block slab = lookupBlock(f + "_slab", Blocks.OAK_SLAB);
            Block fence = lookupBlock(f + "_fence", Blocks.OAK_FENCE);
            Block fenceGate = lookupBlock(f + "_fence_gate", Blocks.OAK_FENCE_GATE);
            Block door = lookupBlock(f + "_door", Blocks.OAK_DOOR);
            Block trapdoor = lookupBlock(f + "_trapdoor", Blocks.OAK_TRAPDOOR);
            return new WoodSet(log, stripped, planks, stairs, slab, fence, fenceGate, door, trapdoor);
        }
    }

    private record StoneSet(Block block, Block stairs, Block slab, Block wall, Block trim) {
        static StoneSet resolve(String stone) {
            return switch (normalizeStone(stone)) {
                case "cobblestone" -> new StoneSet(Blocks.COBBLESTONE, Blocks.COBBLESTONE_STAIRS, Blocks.COBBLESTONE_SLAB, Blocks.COBBLESTONE_WALL, Blocks.MOSSY_COBBLESTONE);
                case "deepslate_bricks" -> new StoneSet(Blocks.DEEPSLATE_BRICKS, Blocks.DEEPSLATE_BRICK_STAIRS, Blocks.DEEPSLATE_BRICK_SLAB, Blocks.DEEPSLATE_BRICK_WALL, Blocks.CHISELED_DEEPSLATE);
                case "cobbled_deepslate" -> new StoneSet(Blocks.COBBLED_DEEPSLATE, Blocks.COBBLED_DEEPSLATE_STAIRS, Blocks.COBBLED_DEEPSLATE_SLAB, Blocks.COBBLED_DEEPSLATE_WALL, Blocks.POLISHED_DEEPSLATE);
                case "blackstone" -> new StoneSet(Blocks.BLACKSTONE, Blocks.BLACKSTONE_STAIRS, Blocks.BLACKSTONE_SLAB, Blocks.BLACKSTONE_WALL, Blocks.GILDED_BLACKSTONE);
                case "polished_blackstone_bricks" -> new StoneSet(Blocks.POLISHED_BLACKSTONE_BRICKS, Blocks.POLISHED_BLACKSTONE_BRICK_STAIRS, Blocks.POLISHED_BLACKSTONE_BRICK_SLAB, Blocks.POLISHED_BLACKSTONE_BRICK_WALL, Blocks.CHISELED_POLISHED_BLACKSTONE);
                case "sandstone" -> new StoneSet(Blocks.SANDSTONE, Blocks.SANDSTONE_STAIRS, Blocks.SANDSTONE_SLAB, Blocks.SANDSTONE_WALL, Blocks.CHISELED_SANDSTONE);
                case "red_sandstone" -> new StoneSet(Blocks.RED_SANDSTONE, Blocks.RED_SANDSTONE_STAIRS, Blocks.RED_SANDSTONE_SLAB, Blocks.RED_SANDSTONE_WALL, Blocks.CHISELED_RED_SANDSTONE);
                case "bricks" -> new StoneSet(Blocks.BRICKS, Blocks.BRICK_STAIRS, Blocks.BRICK_SLAB, Blocks.BRICK_WALL, Blocks.BRICKS);
                case "mud_bricks" -> new StoneSet(Blocks.MUD_BRICKS, Blocks.MUD_BRICK_STAIRS, Blocks.MUD_BRICK_SLAB, Blocks.MUD_BRICK_WALL, Blocks.PACKED_MUD);
                case "andesite" -> new StoneSet(Blocks.ANDESITE, Blocks.ANDESITE_STAIRS, Blocks.ANDESITE_SLAB, Blocks.ANDESITE_WALL, Blocks.POLISHED_ANDESITE);
                case "quartz" -> new StoneSet(Blocks.QUARTZ_BLOCK, Blocks.QUARTZ_STAIRS, Blocks.QUARTZ_SLAB, Blocks.QUARTZ_PILLAR, Blocks.CHISELED_QUARTZ_BLOCK);
                default -> new StoneSet(Blocks.STONE_BRICKS, Blocks.STONE_BRICK_STAIRS, Blocks.STONE_BRICK_SLAB, Blocks.STONE_BRICK_WALL, Blocks.CHISELED_STONE_BRICKS);
            };
        }
    }

    private record Palette(WoodSet wood, WoodSet accent, StoneSet stone, Block pane, Block glass, Block carpet, Block bed1, Block bed2, Block pot1, Block pot2) {
        static Palette resolve(Design d) {
            WoodSet mainW = WoodSet.resolve(d.wood());
            WoodSet accW = WoodSet.resolve(d.accent());
            StoneSet st = StoneSet.resolve(d.stone());
            String c = DYE_COLORS.contains(d.color()) ? d.color() : "red";
            boolean clear = "clear".equals(c);
            Block pane = clear ? Blocks.GLASS_PANE : lookupBlock(c + "_stained_glass_pane", Blocks.GLASS_PANE);
            Block glass = clear ? Blocks.GLASS : lookupBlock(c + "_stained_glass", Blocks.GLASS);
            Block carpet = lookupBlock((clear ? "white" : c) + "_carpet", Blocks.RED_CARPET);
            Block bed1 = lookupBlock((clear ? "white" : c) + "_bed", Blocks.RED_BED);
            Block bed2 = "white".equals(c) || clear ? Blocks.LIGHT_GRAY_BED : Blocks.WHITE_BED;
            Block pot1 = "cherry".equals(d.wood()) ? Blocks.POTTED_CHERRY_SAPLING
                : ("mangrove".equals(d.wood()) ? Blocks.POTTED_BLUE_ORCHID : Blocks.POTTED_OXEYE_DAISY);
            Block pot2 = ("sandstone".equals(d.stone()) || "red_sandstone".equals(d.stone())) ? Blocks.POTTED_CACTUS : Blocks.POTTED_POPPY;
            return new Palette(mainW, accW, st, pane, glass, carpet, bed1, bed2, pot1, pot2);
        }
    }

    static Direction chooseFacingToward(BlockPos siteCenter, BlockPos viewerPos) {
        if (siteCenter == null || viewerPos == null) return Direction.SOUTH;
        int dx = viewerPos.getX() - siteCenter.getX();
        int dz = viewerPos.getZ() - siteCenter.getZ();
        if (Math.abs(dx) > Math.abs(dz)) return dx >= 0 ? Direction.EAST : Direction.WEST;
        return dz >= 0 ? Direction.SOUTH : Direction.NORTH;
    }

    static BlockPos toWorldPos(BlockPos origin, Direction front, int dx, int dy, int dz) {
        Direction right = front.getClockWise();
        return origin.relative(front, dz).relative(right, dx).above(dy);
    }

    static Direction toWorldDir(Direction front, Direction localDir) {
        if (localDir == Direction.UP || localDir == Direction.DOWN) return localDir;
        return switch (localDir) {
            case NORTH -> front;
            case SOUTH -> front.getOpposite();
            case EAST -> front.getClockWise();
            case WEST -> front.getCounterClockWise();
            default -> front;
        };
    }

    static MaterialPlan estimateCoreNeeds(Style style, SimpleContainer bag) {
        return estimateNeeds(style.targetLogs, style.targetStone, style.targetCoal, bag);
    }

    static MaterialPlan estimateCoreNeeds(Design design, SimpleContainer bag) {
        return estimateNeeds(design.targetLogs(), design.targetStone(), design.targetCoal(), bag);
    }

    private static MaterialPlan estimateNeeds(int targetLogs, int targetStone, int targetCoal, SimpleContainer bag) {
        if (bag == null) return new MaterialPlan(targetLogs, targetStone, targetCoal);
        int logEquiv = countAllLogs(bag) + countAllPlanks(bag) / 4;
        int stone = bag.countItem(Items.COBBLESTONE) + bag.countItem(Items.STONE)
            + bag.countItem(Items.STONE_BRICKS) + bag.countItem(Items.COBBLED_DEEPSLATE)
            + bag.countItem(Items.DEEPSLATE_BRICKS) + bag.countItem(Items.SANDSTONE);
        int coal = bag.countItem(Items.COAL) + bag.countItem(Items.CHARCOAL) + bag.countItem(Items.TORCH) / 4;
        return new MaterialPlan(
            Math.max(0, targetLogs - logEquiv),
            Math.max(0, targetStone - stone),
            Math.max(0, targetCoal - coal)
        );
    }

    static List<BuildStep> generateBlueprint(Style style, BlockPos origin, Direction front) {
        return generateBlueprint(designForPreset(style), origin, front);
    }

    static List<BuildStep> generateBlueprint(Design design, BlockPos origin, Direction front) {
        Palette pal = Palette.resolve(design);
        var acc = new BlueprintAcc(origin, front, pal);
        int hw = design.halfWidth();
        int hd = design.halfDepth();

        if (design.isFreeform() && !design.ops().isEmpty()) {
            applyCustomOps(acc, design, pal, hw, hd, true);
            return acc.compileValidated();
        }

        int roofBaseY = design.floors() * 4 - 1; // y = 3 for 1 floor, 7 for 2 floors, 11 for 3 floors

        // 1) Foundation & Floor Deck + Entry Steps
        acc.fill(-hw, -1, -hd, hw, -1, hd, Phase.FOUNDATION, pal.stone.block(), Blocks.COBBLESTONE);
        acc.fill(-(hw - 1), -1, -(hd - 1), hw - 1, -1, hd - 1, Phase.FOUNDATION, pal.accent.planks(), Blocks.OAK_PLANKS);
        for (int x = -(hw - 1); x <= hw - 1; x++) {
            acc.put(x, -1, -(hd - 1), Phase.FOUNDATION, pal.wood.planks(), Blocks.OAK_PLANKS);
            acc.put(x, -1, hd - 1, Phase.FOUNDATION, pal.wood.planks(), Blocks.OAK_PLANKS);
        }
        for (int z = -(hd - 1); z <= hd - 1; z++) {
            acc.put(-(hw - 1), -1, z, Phase.FOUNDATION, pal.wood.planks(), Blocks.OAK_PLANKS);
            acc.put(hw - 1, -1, z, Phase.FOUNDATION, pal.wood.planks(), Blocks.OAK_PLANKS);
        }
        // Covered Front Porch if enabled
        if (design.porch()) {
            int pw = Math.min(hw - 1, 3);
            acc.fill(-pw, -1, hd + 1, pw, -1, hd + 2, Phase.FOUNDATION, pal.wood.planks(), Blocks.OAK_PLANKS);
            acc.put(-pw, -1, hd + 2, Phase.FOUNDATION, pal.stone.block(), Blocks.COBBLESTONE);
            acc.put(pw, -1, hd + 2, Phase.FOUNDATION, pal.stone.block(), Blocks.COBBLESTONE);
            acc.logColumn(-pw, 0, 3, hd + 2, Phase.WALLS, pal.wood.log());
            acc.logColumn(pw, 0, 3, hd + 2, Phase.WALLS, pal.wood.log());
            acc.logBeamX(-pw + 1, pw - 1, 3, hd + 2, Phase.WALLS, pal.wood.stripped());
            for (int x = -1; x <= 1; x++) {
                acc.stair(x, -1, hd + 2, Phase.FOUNDATION, pal.stone.stairs(), Direction.SOUTH, Half.BOTTOM, Blocks.COBBLESTONE_STAIRS);
            }
            if (pw >= 2) {
                acc.put(-pw, 0, hd + 1, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
                acc.put(pw, 0, hd + 1, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
                acc.put(-(pw - 1), 0, hd + 2, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
                acc.put(pw - 1, 0, hd + 2, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
                acc.put(-(pw - 1), 0, hd + 1, Phase.DECOR, pal.pot1(), Blocks.TORCH);
                acc.put(pw - 1, 0, hd + 1, Phase.DECOR, pal.pot2(), Blocks.TORCH);
                acc.lantern(-pw, 1, hd + 1, false);
                acc.lantern(pw, 1, hd + 1, false);
            }
        } else {
            acc.stair(0, -1, hd + 1, Phase.FOUNDATION, pal.stone.stairs(), Direction.SOUTH, Half.BOTTOM, Blocks.COBBLESTONE_STAIRS);
        }

        // 2) Multi-Story Walls, Timber/Stone Pillars, Cross-Beams & Framed Glass Windows
        boolean heavyStoneWalls = "battlement".equals(design.roof()) || "spire".equals(design.roof()) || "dome".equals(design.roof());
        for (int floor = 0; floor < design.floors(); floor++) {
            int fy = floor * 4;
            if (floor > 0) {
                acc.fill(-(hw - 1), fy - 1, -(hd - 1), hw - 1, fy - 1, hd - 1, Phase.WALLS, pal.wood.planks(), Blocks.OAK_PLANKS);
            }
            // Corner pillars & intermediate wall columns
            acc.logColumn(-hw, fy, fy + 3, -hd, Phase.WALLS, heavyStoneWalls ? pal.stone.trim() : pal.wood.log());
            acc.logColumn(hw, fy, fy + 3, -hd, Phase.WALLS, heavyStoneWalls ? pal.stone.trim() : pal.wood.log());
            acc.logColumn(-hw, fy, fy + 3, hd, Phase.WALLS, heavyStoneWalls ? pal.stone.trim() : pal.wood.log());
            acc.logColumn(hw, fy, fy + 3, hd, Phase.WALLS, heavyStoneWalls ? pal.stone.trim() : pal.wood.log());
            if (hw >= 4) {
                acc.logColumn(0, fy + (floor == 0 ? 3 : 0), fy + 3, -hd, Phase.WALLS, pal.wood.log());
            }
            if (hd >= 4) {
                acc.logColumn(-hw, fy, fy + 3, 0, Phase.WALLS, pal.wood.log());
                acc.logColumn(hw, fy, fy + 3, 0, Phase.WALLS, pal.wood.log());
            }
            acc.logBeamX(-(hw - 1), hw - 1, fy + 3, hd, Phase.WALLS, heavyStoneWalls ? pal.stone.trim() : pal.wood.stripped());
            acc.logBeamX(-(hw - 1), hw - 1, fy + 3, -hd, Phase.WALLS, heavyStoneWalls ? pal.stone.trim() : pal.wood.stripped());
            acc.logBeamZ(-hw, fy + 3, -(hd - 1), hd - 1, Phase.WALLS, heavyStoneWalls ? pal.stone.trim() : pal.wood.stripped());
            acc.logBeamZ(hw, fy + 3, -(hd - 1), hd - 1, Phase.WALLS, heavyStoneWalls ? pal.stone.trim() : pal.wood.stripped());

            // Center rafter beam for ceiling lantern hanging cleanly on every floor!
            acc.logBeamX(-(hw - 1), hw - 1, fy + 3, 0, Phase.WALLS, pal.wood.stripped());
            if ("pagoda".equals(design.roof()) || "gabled".equals(design.roof()) || floor < design.floors() - 1) {
                acc.lantern(0, fy + 2, 0, true);
            }

            // Fill perimeter walls & symmetric glass windows
            Block mainWallMat = heavyStoneWalls ? pal.stone.block() : pal.wood.planks();
            for (int x = -(hw - 1); x <= hw - 1; x++) {
                boolean isFrontDoor = (floor == 0 && x == 0);
                boolean frontWin = Math.abs(x) >= 2 && (Math.abs(x) % 2 == 0 || hw <= 3 && Math.abs(x) == 2);
                boolean backWin = Math.abs(x) >= 1 && Math.abs(x) <= Math.max(1, hw - 2) && Math.abs(x) % 2 == 1;
                if (!isFrontDoor) {
                    acc.put(x, fy, hd, Phase.WALLS, floor == 0 ? pal.stone.block() : mainWallMat, Blocks.COBBLESTONE);
                    for (int dy = 1; dy <= 2; dy++) {
                        if (frontWin && dy == 1 || (frontWin && floor > 0)) {
                            acc.put(x, fy + dy, hd, Phase.DECOR, pal.pane, Blocks.OAK_FENCE);
                        } else {
                            acc.put(x, fy + dy, hd, Phase.WALLS, mainWallMat, Blocks.OAK_PLANKS);
                        }
                    }
                    if (frontWin && !heavyStoneWalls && Math.abs(x) == 2 && floor == 0 && hw >= 4) {
                        acc.trapdoor(x < 0 ? x - 1 : x + 1, fy + 1, hd, Phase.DECOR, pal.wood.trapdoor(), Direction.NORTH, true, Half.BOTTOM);
                    }
                }
                acc.put(x, fy, -hd, Phase.WALLS, floor == 0 ? pal.stone.block() : mainWallMat, Blocks.COBBLESTONE);
                for (int dy = 1; dy <= 2; dy++) {
                    if (backWin && (!design.chimney() || x > -hw + 2)) {
                        acc.put(x, fy + dy, -hd, Phase.DECOR, pal.pane, Blocks.OAK_FENCE);
                    } else {
                        acc.put(x, fy + dy, -hd, Phase.WALLS, mainWallMat, Blocks.OAK_PLANKS);
                    }
                }
            }
            for (int z = -(hd - 1); z <= hd - 1; z++) {
                if (z == 0 && hd >= 4) continue;
                boolean wingDoor = (!"none".equals(design.wing()) && floor == 0 && Math.abs(z) <= 1);
                boolean sideWin = Math.abs(z) >= 1 && Math.abs(z) <= hd - 2;
                if (!wingDoor) {
                    acc.put(-hw, fy, z, Phase.WALLS, floor == 0 ? pal.stone.block() : mainWallMat, Blocks.COBBLESTONE);
                    for (int dy = 1; dy <= 2; dy++) {
                        if (sideWin) acc.put(-hw, fy + dy, z, Phase.DECOR, pal.pane, Blocks.OAK_FENCE);
                        else acc.put(-hw, fy + dy, z, Phase.WALLS, mainWallMat, Blocks.OAK_PLANKS);
                    }
                }
                acc.put(hw, fy, z, Phase.WALLS, floor == 0 ? pal.stone.block() : mainWallMat, Blocks.COBBLESTONE);
                for (int dy = 1; dy <= 2; dy++) {
                    if (sideWin) acc.put(hw, fy + dy, z, Phase.DECOR, pal.pane, Blocks.OAK_FENCE);
                    else acc.put(hw, fy + dy, z, Phase.WALLS, mainWallMat, Blocks.OAK_PLANKS);
                }
            }
        }

        // Wing entry doorway frame cleanly opened at left wall (-hw, 0..1, 0)
        if (!"none".equals(design.wing())) {
            acc.byPos.remove(acc.wp(-hw, 0, 0));
            acc.byPos.remove(acc.wp(-hw, 1, 0));
        }

        // 3) Roof Systems (6 distinct architectural styles!)
        int peakY = buildDynamicRoof(acc, design, pal, hw, hd, roofBaseY);

        // 4) Internal Access Ladder for Multi-Floor or Roof Parapets
        boolean roofWalkable = "battlement".equals(design.roof()) || "flat_modern".equals(design.roof());
        if (design.floors() > 1 || roofWalkable) {
            int maxLadderY = roofWalkable ? roofBaseY + 1 : (design.floors() - 1) * 4;
            for (int y = 0; y <= maxLadderY; y++) {
                acc.byPos.remove(acc.wp(hw - 1, y, -(hd - 1)));
            }
            // Ensure solid back wall directly behind ladder at (hw - 1, y, -hd)
            for (int y = 0; y <= maxLadderY; y++) {
                acc.put(hw - 1, y, -hd, Phase.WALLS, pal.stone.block(), Blocks.COBBLESTONE);
            }
            acc.ladder(hw - 1, 0, maxLadderY, -(hd - 1), Direction.NORTH);
        }

        // 5) Optional Chimney (sits cleanly on back-left edge)
        if (design.chimney()) {
            int chX = Math.max(-(hw - 1), -hw + 1);
            int topChY = peakY + 1;
            for (int y = 0; y <= topChY; y++) {
                acc.put(chX, y, -hd, Phase.ROOF, (y % 2 == 0) ? pal.stone.block() : pal.stone.trim(), Blocks.COBBLESTONE);
            }
            acc.put(chX, topChY + 1, -hd, Phase.DECOR, Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true), Blocks.COBBLESTONE_WALL, "chimney");
        }

        // 6) Optional Corner Watchtower Turret
        if (!"none".equals(design.towerCorner())) {
            buildCornerTurret(acc, design, pal, hw, hd, roofBaseY);
        }

        // 7) Optional Specialized Wing (attached on left exterior side)
        if (!"none".equals(design.wing())) {
            buildSpecializedWing(acc, design, pal, hw);
        }

        // 8) Optional Yard Layout (paths, fountain, fenced perimeter)
        buildDynamicYard(acc, design, pal, hw, hd);

        // 9) Complete Required Utilities + Lighting + Furnishing
        populateUtilitiesAndDecor(acc, design, pal, hw, hd, roofBaseY);

        // 10) Apply & Validate NIM Custom Detail Ops safely
        applyCustomOps(acc, design, pal, hw, hd, false);

        // 11) Post-compile guarantee: Chest overhead air + Torch/Lantern valid supports
        return acc.compileValidated();
    }

    private static int buildDynamicRoof(BlueprintAcc acc, Design d, Palette pal, int hw, int hd, int baseY) {
        int porchZ = d.porch() ? hd + 2 : hd + 1;
        return switch (d.roof()) {
            case "pagoda" -> {
                // Tiered sweeping Asian eaves with upturned corner tips
                int y1 = baseY;
                int rx1 = hw + 2, rz1 = hd + 2;
                for (int x = -rx1; x <= rx1; x++) {
                    for (int z = -rz1; z <= (d.porch() ? hd + 3 : rz1); z++) {
                        boolean edgeX = Math.abs(x) == rx1;
                        boolean edgeZ = (z == -rz1 || z == (d.porch() ? hd + 3 : rz1));
                        boolean outer = Math.abs(x) >= hw + 1 || z <= -hd - 1 || z >= hd + 1;
                        if (outer || Math.abs(x) == hw || Math.abs(z) == hd) {
                            if (edgeX && edgeZ) {
                                acc.slab(x, y1 + 1, z, Phase.ROOF, pal.accent.slab(), SlabType.BOTTOM, Blocks.OAK_SLAB);
                            } else {
                                acc.slab(x, y1, z, Phase.ROOF, (edgeX || edgeZ) ? pal.accent.slab() : pal.wood.slab(), SlabType.TOP, Blocks.OAK_SLAB);
                            }
                        }
                    }
                }
                // Stepped upper tier + finial ridge
                int maxSteps = Math.min(hw, 4);
                int curY = y1 + 1;
                for (int step = 0; step < maxSteps; step++) {
                    int spanX = hw - step;
                    int spanZ = hd - Math.min(step, hd - 2);
                    for (int x = -spanX; x <= spanX; x++) {
                        for (int z = -spanZ; z <= spanZ; z++) {
                            if (Math.abs(x) == spanX || Math.abs(z) == spanZ) {
                                acc.put(x, curY, z, Phase.ROOF, (step % 2 == 0) ? pal.accent.planks() : pal.wood.planks(), Blocks.OAK_PLANKS);
                            }
                        }
                    }
                    curY++;
                }
                int finX = Math.max(1, hw - maxSteps);
                int finZ = Math.max(1, hd - maxSteps);
                acc.fill(-finX, curY, -finZ, finX, curY, finZ, Phase.ROOF, pal.accent.slab(), Blocks.OAK_SLAB);
                acc.put(0, curY + 1, 0, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
                acc.lantern(0, curY + 2, 0, false);
                yield curY + 2;
            }
            case "battlement" -> {
                acc.fill(-(hw - 1), baseY + 1, -(hd - 1), hw - 1, baseY + 1, hd - 1, Phase.ROOF, pal.stone.block(), Blocks.COBBLESTONE);
                for (int x = -hw; x <= hw; x++) {
                    acc.put(x, baseY + 1, -hd, Phase.ROOF, pal.stone.block(), Blocks.COBBLESTONE);
                    acc.put(x, baseY + 1, hd, Phase.ROOF, pal.stone.block(), Blocks.COBBLESTONE);
                    if (Math.abs(x) % 2 == 0) {
                        acc.put(x, baseY + 2, -hd, Phase.ROOF, pal.stone.trim(), Blocks.COBBLESTONE);
                        acc.put(x, baseY + 2, hd, Phase.ROOF, pal.stone.trim(), Blocks.COBBLESTONE);
                    } else {
                        acc.stair(x, baseY + 2, -hd, Phase.ROOF, pal.stone.stairs(), Direction.NORTH, Half.BOTTOM, Blocks.COBBLESTONE_STAIRS);
                        acc.stair(x, baseY + 2, hd, Phase.ROOF, pal.stone.stairs(), Direction.SOUTH, Half.BOTTOM, Blocks.COBBLESTONE_STAIRS);
                    }
                }
                for (int z = -(hd - 1); z <= hd - 1; z++) {
                    acc.put(-hw, baseY + 1, z, Phase.ROOF, pal.stone.block(), Blocks.COBBLESTONE);
                    acc.put(hw, baseY + 1, z, Phase.ROOF, pal.stone.block(), Blocks.COBBLESTONE);
                    if (Math.abs(z) % 2 == 0) {
                        acc.put(-hw, baseY + 2, z, Phase.ROOF, pal.stone.trim(), Blocks.COBBLESTONE);
                        acc.put(hw, baseY + 2, z, Phase.ROOF, pal.stone.trim(), Blocks.COBBLESTONE);
                    } else {
                        acc.stair(-hw, baseY + 2, z, Phase.ROOF, pal.stone.stairs(), Direction.WEST, Half.BOTTOM, Blocks.COBBLESTONE_STAIRS);
                        acc.stair(hw, baseY + 2, z, Phase.ROOF, pal.stone.stairs(), Direction.EAST, Half.BOTTOM, Blocks.COBBLESTONE_STAIRS);
                    }
                }
                acc.lantern(-hw, baseY + 3, -hd, false);
                acc.lantern(hw, baseY + 3, -hd, false);
                acc.lantern(-hw, baseY + 3, hd, false);
                acc.lantern(hw, baseY + 3, hd, false);
                yield baseY + 3;
            }
            case "dome" -> {
                int layers = Math.min(hw, 5);
                for (int step = 0; step <= layers; step++) {
                    int rx = hw - step;
                    int rz = Math.max(1, hd - step);
                    int y = baseY + 1 + step / 1;
                    for (int x = -rx; x <= rx; x++) {
                        for (int z = -rz; z <= rz; z++) {
                            if (step < layers && Math.abs(x) < rx && Math.abs(z) < rz) continue;
                            boolean skylight = (step == layers && Math.abs(x) <= 1 && Math.abs(z) <= 1);
                            if (skylight) {
                                acc.put(x, y, z, Phase.ROOF, pal.glass, Blocks.GLASS);
                            } else {
                                acc.put(x, y, z, Phase.ROOF, (step % 2 == 0) ? pal.stone.block() : pal.stone.slab(), Blocks.COBBLESTONE);
                            }
                        }
                    }
                }
                acc.lantern(0, baseY + 1 + layers + 1, 0, false);
                yield baseY + 1 + layers + 1;
            }
            case "flat_modern" -> {
                acc.fill(-(hw + 1), baseY + 1, -(hd + 1), hw + 1, baseY + 1, porchZ, Phase.ROOF, pal.accent.slab(), Blocks.OAK_SLAB);
                acc.fill(-(hw - 1), baseY + 1, -(hd - 1), hw - 1, baseY + 1, hd - 1, Phase.ROOF, pal.stone.block(), Blocks.COBBLESTONE);
                acc.fill(-1, baseY + 1, -1, 1, baseY + 1, 1, Phase.ROOF, pal.glass, Blocks.GLASS);
                for (int x = -hw; x <= hw; x++) {
                    acc.put(x, baseY + 2, -hd, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
                    acc.put(x, baseY + 2, hd, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
                }
                for (int z = -(hd - 1); z <= hd - 1; z++) {
                    acc.put(-hw, baseY + 2, z, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
                    acc.put(hw, baseY + 2, z, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
                }
                acc.lantern(-hw, baseY + 3, hd, false);
                acc.lantern(hw, baseY + 3, hd, false);
                yield baseY + 3;
            }
            case "spire" -> {
                int rx = hw + 1;
                int rz = hd + 1;
                int curY = baseY + 1;
                while (rx >= 1 || rz >= 1) {
                    int cx = Math.max(0, rx);
                    int cz = Math.max(0, rz);
                    for (int x = -cx; x <= cx; x++) {
                        for (int z = -cz; z <= cz; z++) {
                            if (Math.abs(x) == cx || Math.abs(z) == cz || (cx <= 1 && cz <= 1)) {
                                if (cx > 0 && Math.abs(x) == cx && Math.abs(z) < cz) {
                                    acc.stair(x, curY, z, Phase.ROOF, pal.accent.stairs(), x < 0 ? Direction.EAST : Direction.WEST, Half.BOTTOM, Blocks.OAK_STAIRS);
                                } else if (cz > 0 && Math.abs(z) == cz && Math.abs(x) < cx) {
                                    acc.stair(x, curY, z, Phase.ROOF, pal.accent.stairs(), z < 0 ? Direction.NORTH : Direction.SOUTH, Half.BOTTOM, Blocks.OAK_STAIRS);
                                } else {
                                    acc.put(x, curY, z, Phase.ROOF, pal.accent.planks(), Blocks.OAK_PLANKS);
                                }
                            }
                        }
                    }
                    curY++;
                    if (cx > 0 && Math.abs(rx - rz) >= 0) rx--;
                    if (cz > 0) rz--;
                    if (rx < 0) rx = 0;
                    if (rz < 0) rz = 0;
                    if (cx == 0 && cz == 0) break;
                }
                acc.put(0, curY, 0, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
                acc.lantern(0, curY + 1, 0, false);
                yield curY + 1;
            }
            default -> { // "gabled" pitched A-frame roof with gable wall fill & attic window
                int maxSteps = hw + 1;
                for (int yStep = 1; yStep <= maxSteps - 1; yStep++) {
                    int maxAbs = maxSteps - yStep - 1;
                    int y = baseY + yStep;
                    for (int x = -maxAbs; x <= maxAbs; x++) {
                        acc.put(x, y, -hd, Phase.WALLS, pal.wood.planks(), Blocks.OAK_PLANKS);
                        if (x == 0 && yStep <= 2) {
                            acc.put(x, y, hd, Phase.DECOR, pal.pane, Blocks.OAK_FENCE);
                        } else {
                            acc.put(x, y, hd, Phase.WALLS, pal.wood.planks(), Blocks.OAK_PLANKS);
                        }
                    }
                }
                for (int z = -(hd + 1); z <= porchZ; z++) {
                    boolean trimEdge = (z == -(hd + 1) || z == porchZ);
                    Block stairMat = trimEdge ? pal.accent.stairs() : pal.wood.stairs();
                    Block slabMat = trimEdge ? pal.accent.slab() : pal.wood.slab();
                    for (int step = 0; step < maxSteps; step++) {
                        int xAbs = (hw + 1) - step;
                        int y = baseY + step;
                        acc.stair(-xAbs, y, z, Phase.ROOF, stairMat, Direction.EAST, Half.BOTTOM, Blocks.OAK_STAIRS);
                        acc.stair(xAbs, y, z, Phase.ROOF, stairMat, Direction.WEST, Half.BOTTOM, Blocks.OAK_STAIRS);
                        if (trimEdge && step < maxSteps - 1) {
                            acc.stair(-xAbs, y - 1, z, Phase.ROOF, stairMat, Direction.WEST, Half.TOP, Blocks.OAK_STAIRS);
                            acc.stair(xAbs, y - 1, z, Phase.ROOF, stairMat, Direction.EAST, Half.TOP, Blocks.OAK_STAIRS);
                        }
                    }
                    acc.slab(0, baseY + maxSteps - 1, z, Phase.ROOF, slabMat, SlabType.BOTTOM, Blocks.OAK_SLAB);
                }
                yield baseY + maxSteps;
            }
        };
    }

    private static void buildCornerTurret(BlueprintAcc acc, Design d, Palette pal, int hw, int hd, int baseY) {
        int sx = d.towerCorner().contains("right") ? 1 : -1;
        int sz = d.towerCorner().contains("front") ? 1 : -1;
        int x1 = sx > 0 ? hw : -(hw + 1);
        int x2 = sx > 0 ? hw + 1 : -hw;
        int z1 = sz > 0 ? hd : -(hd + 1);
        int z2 = sz > 0 ? hd + 1 : -hd;
        int topY = baseY + 4;

        acc.fill(x1, -1, z1, x2, topY, z2, Phase.WALLS, pal.stone.block(), Blocks.COBBLESTONE);
        for (int tx : new int[]{x1, x2}) {
            for (int tz : new int[]{z1, z2}) {
                acc.put(tx, topY + 1, tz, Phase.ROOF, (tx == x1 ^ tz == z1) ? pal.stone.wall() : pal.stone.trim(), Blocks.COBBLESTONE);
            }
        }
        int beaconX = sx > 0 ? x2 : x1;
        int beaconZ = sz > 0 ? z2 : z1;
        acc.lantern(beaconX, topY + 2, beaconZ, false);
    }

    private static void buildSpecializedWing(BlueprintAcc acc, Design d, Palette pal, int hw) {
        int xMin = -(hw + 4), xMax = -(hw + 1);
        acc.fill(xMin, -1, -2, xMax, -1, 2, Phase.FOUNDATION, pal.stone.block(), Blocks.COBBLESTONE);
        switch (d.wing()) {
            case "greenhouse" -> {
                for (int x = xMin; x <= xMax; x++) {
                    for (int z = -2; z <= 2; z++) {
                        boolean perimeter = (x == xMin || Math.abs(z) == 2);
                        if (perimeter) {
                            acc.put(x, 0, z, Phase.WALLS, pal.stone.block(), Blocks.COBBLESTONE);
                            acc.put(x, 1, z, Phase.DECOR, pal.pane, Blocks.GLASS);
                            acc.put(x, 2, z, Phase.DECOR, pal.pane, Blocks.GLASS);
                        }
                        acc.put(x, 3, z, Phase.ROOF, pal.glass, Blocks.GLASS);
                    }
                }
                acc.put(xMin + 1, -1, 0, Phase.UTILITIES, Blocks.WATER, Blocks.WATER);
                acc.put(xMin + 2, -1, 0, Phase.UTILITIES, Blocks.WATER, Blocks.WATER);
                acc.put(xMin + 1, -1, -1, Phase.UTILITIES, Blocks.FARMLAND, Blocks.DIRT);
                acc.put(xMin + 2, -1, -1, Phase.UTILITIES, Blocks.FARMLAND, Blocks.DIRT);
                acc.put(xMin + 1, -1, 1, Phase.UTILITIES, Blocks.FARMLAND, Blocks.DIRT);
                acc.put(xMin + 2, -1, 1, Phase.UTILITIES, Blocks.FARMLAND, Blocks.DIRT);
                acc.barrel(xMin + 2, 0, -2, Direction.NORTH);
                acc.lantern(xMin + 1, 2, 0, true);
            }
            case "forge" -> {
                acc.logColumn(xMin, 0, 3, -2, Phase.WALLS, pal.wood.log());
                acc.logColumn(xMin, 0, 3, 2, Phase.WALLS, pal.wood.log());
                acc.fill(xMin, 3, -2, xMax, 3, 2, Phase.ROOF, pal.accent.slab(), Blocks.OAK_SLAB);
                acc.furnace(xMin + 1, 0, -2, Blocks.BLAST_FURNACE, Direction.NORTH);
                acc.furnace(xMin + 2, 0, -2, Blocks.FURNACE, Direction.NORTH);
                acc.put(xMin + 1, 0, 2, Phase.UTILITIES, Blocks.ANVIL, Blocks.COBBLESTONE);
                acc.put(xMin + 2, 0, 2, Phase.UTILITIES, Blocks.STONECUTTER, Blocks.COBBLESTONE);
                acc.lantern(xMin, 1, -2, false);
                acc.lantern(xMin, 1, 2, false);
            }
            case "library" -> {
                for (int x = xMin; x <= xMax; x++) {
                    for (int z = -2; z <= 2; z++) {
                        boolean perimeter = (x == xMin || Math.abs(z) == 2);
                        if (perimeter) {
                            acc.put(x, 0, z, Phase.WALLS, pal.wood.planks(), Blocks.OAK_PLANKS);
                            acc.put(x, 1, z, Phase.DECOR, pal.pane, Blocks.OAK_FENCE);
                            acc.put(x, 2, z, Phase.WALLS, pal.wood.planks(), Blocks.OAK_PLANKS);
                        }
                        acc.put(x, 3, z, Phase.ROOF, pal.accent.planks(), Blocks.OAK_PLANKS);
                    }
                }
                acc.put(xMin + 1, 0, -1, Phase.DECOR, Blocks.BOOKSHELF, Blocks.OAK_PLANKS);
                acc.put(xMin + 1, 0, 1, Phase.DECOR, Blocks.BOOKSHELF, Blocks.OAK_PLANKS);
                acc.put(xMin + 2, 0, 0, Phase.UTILITIES, Blocks.ENCHANTING_TABLE, Blocks.CRAFTING_TABLE);
                acc.lantern(xMin + 2, 2, 0, true);
            }
            case "armory" -> {
                for (int x = xMin; x <= xMax; x++) {
                    for (int z = -2; z <= 2; z++) {
                        boolean perimeter = (x == xMin || Math.abs(z) == 2);
                        if (perimeter) {
                            acc.put(x, 0, z, Phase.WALLS, pal.stone.block(), Blocks.COBBLESTONE);
                            acc.put(x, 1, z, Phase.WALLS, pal.stone.block(), Blocks.COBBLESTONE);
                            acc.put(x, 2, z, Phase.WALLS, pal.stone.trim(), Blocks.COBBLESTONE);
                        }
                        acc.put(x, 3, z, Phase.ROOF, pal.stone.slab(), Blocks.COBBLESTONE_SLAB);
                    }
                }
                acc.doubleChest(xMin + 1, 0, 1, Direction.EAST);
                acc.put(xMin + 1, 0, -1, Phase.UTILITIES, Blocks.ANVIL, Blocks.COBBLESTONE);
                acc.lantern(xMin + 2, 2, 0, true);
            }
            case "stables" -> {
                acc.logColumn(xMin, 0, 3, -2, Phase.WALLS, pal.wood.log());
                acc.logColumn(xMin, 0, 3, 2, Phase.WALLS, pal.wood.log());
                acc.fill(xMin, 3, -2, xMax, 3, 2, Phase.ROOF, pal.wood.slab(), Blocks.OAK_SLAB);
                for (int z = -2; z <= 2; z++) {
                    acc.put(xMin, 0, z, Phase.WALLS, z == 0 ? pal.wood.fenceGate() : pal.wood.fence(), Blocks.OAK_FENCE);
                }
                acc.put(xMin + 1, 0, -1, Phase.DECOR, Blocks.HAY_BLOCK, Blocks.OAK_PLANKS);
                acc.put(xMin + 2, 0, -1, Phase.UTILITIES, Blocks.CAULDRON, Blocks.COBBLESTONE);
                acc.lantern(xMin, 1, -2, false);
                acc.lantern(xMin, 1, 2, false);
            }
            default -> {}
        }
    }

    private static void buildDynamicYard(BlueprintAcc acc, Design d, Palette pal, int hw, int hd) {
        int startZ = d.porch() ? hd + 3 : hd + 2;
        if ("lantern_path".equals(d.yard())) {
            for (int z = startZ; z <= startZ + 2; z++) {
                acc.put(-1, -1, z, Phase.FOUNDATION, pal.stone.block(), Blocks.COBBLESTONE);
                acc.put(0, -1, z, Phase.FOUNDATION, pal.stone.trim(), Blocks.COBBLESTONE);
                acc.put(1, -1, z, Phase.FOUNDATION, pal.stone.block(), Blocks.COBBLESTONE);
            }
            acc.put(-2, 0, startZ + 1, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
            acc.put(-2, 1, startZ + 1, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
            acc.lantern(-2, 2, startZ + 1, false);
            acc.put(2, 0, startZ + 1, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
            acc.put(2, 1, startZ + 1, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
            acc.lantern(2, 2, startZ + 1, false);
        } else if ("garden_fountain".equals(d.yard())) {
            int fz = startZ + 2;
            acc.fill(-1, -1, startZ, 1, -1, fz + 1, Phase.FOUNDATION, pal.stone.block(), Blocks.COBBLESTONE);
            for (int fx = -1; fx <= 1; fx++) {
                for (int zz = fz - 1; zz <= fz + 1; zz++) {
                    boolean border = (Math.abs(fx) == 1 || zz == fz - 1 || zz == fz + 1);
                    if (border) {
                        acc.put(fx, 0, zz, Phase.ROOF, pal.stone.slab(), Blocks.COBBLESTONE_SLAB);
                    } else {
                        acc.put(fx, 0, zz, Phase.DECOR, Blocks.WATER, Blocks.WATER);
                    }
                }
            }
            acc.put(0, 0, fz, Phase.WALLS, pal.stone.trim(), Blocks.COBBLESTONE);
            acc.put(0, 1, fz, Phase.WALLS, pal.stone.wall(), Blocks.COBBLESTONE_WALL);
            acc.lantern(0, 2, fz, false);
        } else if ("perimeter_fence".equals(d.yard())) {
            int minX = -(hw + ("none".equals(d.wing()) ? 2 : 5));
            int maxX = hw + 2;
            int minZ = -(hd + 2);
            int maxZ = startZ + 2;
            for (int x = minX; x <= maxX; x++) {
                acc.put(x, -1, minZ, Phase.FOUNDATION, pal.stone.block(), Blocks.COBBLESTONE);
                acc.put(x, 0, minZ, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
                acc.put(x, -1, maxZ, Phase.FOUNDATION, pal.stone.block(), Blocks.COBBLESTONE);
                acc.put(x, 0, maxZ, Phase.ROOF, Math.abs(x) <= 1 ? pal.wood.fenceGate() : pal.wood.fence(), Blocks.OAK_FENCE);
            }
            for (int z = minZ + 1; z < maxZ; z++) {
                acc.put(minX, -1, z, Phase.FOUNDATION, pal.stone.block(), Blocks.COBBLESTONE);
                acc.put(minX, 0, z, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
                acc.put(maxX, -1, z, Phase.FOUNDATION, pal.stone.block(), Blocks.COBBLESTONE);
                acc.put(maxX, 0, z, Phase.ROOF, pal.wood.fence(), Blocks.OAK_FENCE);
            }
            acc.lantern(minX, 1, maxZ, false);
            acc.lantern(maxX, 1, maxZ, false);
            acc.lantern(minX, 1, minZ, false);
            acc.lantern(maxX, 1, minZ, false);
        }
    }

    private static void populateUtilitiesAndDecor(BlueprintAcc acc, Design d, Palette pal, int hw, int hd, int roofBaseY) {
        // 1) Main Door facing front
        acc.door(0, 0, hd, Direction.NORTH, pal.wood.door());
        acc.wallTorch(-1, 2, hd + 1, Direction.NORTH);
        acc.wallTorch(1, 2, hd + 1, Direction.NORTH);

        // 2) Crafting Table + Forges along Left interior wall (dx = -(hw - 1))
        int lx = -(hw - 1);
        int rz = hd - 1;
        acc.put(lx, 0, 1, Phase.UTILITIES, Blocks.CRAFTING_TABLE, Blocks.CRAFTING_TABLE);
        acc.furnace(lx, 0, -1, Blocks.FURNACE, Direction.EAST);
        acc.furnace(lx, 0, -(hd - 1), d.utilities().contains("blast_furnace") ? Blocks.BLAST_FURNACE : Blocks.FURNACE, Direction.EAST);
        if (hd >= 4) {
            acc.furnace(lx, 0, -2, d.utilities().contains("smoker") ? Blocks.SMOKER : Blocks.FURNACE, Direction.EAST);
        }

        // 3) Double Chest storage along Right interior wall (dx = hw - 1) with guaranteed clear airspace above
        int rx = hw - 1;
        acc.doubleChest(rx, 0, -1, Direction.WEST); // WEST clockwise is NORTH (+dz), so occupies (rx, 0, -1) & (rx, 0, 0)
        acc.barrel(rx, 0, 1, Direction.WEST);
        if (hw >= 5 && d.floors() == 1 && hd >= 5) {
            acc.doubleChest(rx, 0, 2, Direction.WEST);
        }

        // 4) Beds (upstairs loft when multi-floor, else centered cleanly along back ground floor)
        int bedFloorY = d.floors() >= 2 ? 4 : 0;
        acc.bed(-1, bedFloorY, -1, Direction.SOUTH, pal.bed1);
        acc.bed(1, bedFloorY, -1, Direction.SOUTH, pal.bed2);
        if (hw >= 5 && d.floors() >= 2) {
            acc.doubleChest(rx, bedFloorY, -1, Direction.WEST);
        }

        // 5) Optional Extras + Cozy Carpet + Interior Torches
        int carpR = Math.max(1, Math.min(hw - 2, 2));
        acc.fill(-carpR, 0, -1, carpR, 0, 1, Phase.DECOR, pal.carpet, Blocks.OAK_SLAB);
        // Clear carpet beneath beds if ground floor
        if (bedFloorY == 0) {
            acc.byPos.remove(acc.wp(-1, 0, -1));
            acc.byPos.remove(acc.wp(1, 0, -1));
            acc.bed(-1, 0, -1, Direction.SOUTH, pal.bed1);
            acc.bed(1, 0, -1, Direction.SOUTH, pal.bed2);
        }
        if (d.utilities().contains("bookshelves") && !"library".equals(d.wing())) {
            acc.put(lx, 0, rz, Phase.DECOR, Blocks.BOOKSHELF, Blocks.OAK_PLANKS);
            acc.put(lx, 1, rz, Phase.DECOR, pal.pot1, Blocks.TORCH);
        }
        if (d.utilities().contains("anvil") && !"forge".equals(d.wing()) && !"armory".equals(d.wing()) && hd >= 4) {
            acc.put(rx, 0, rz, Phase.UTILITIES, Blocks.ANVIL, Blocks.COBBLESTONE);
        }
        if (d.utilities().contains("enchanting") && !"library".equals(d.wing()) && d.floors() >= 2) {
            acc.put(lx, 4, 1, Phase.UTILITIES, Blocks.ENCHANTING_TABLE, Blocks.CRAFTING_TABLE);
        }
        if (d.utilities().contains("brewing")) {
            acc.put(rx, bedFloorY, 1, Phase.UTILITIES, Blocks.BREWING_STAND, Blocks.CRAFTING_TABLE);
        }
        if (d.utilities().contains("stonecutter") && !"forge".equals(d.wing()) && hw >= 4) {
            acc.put(lx + 1, 0, rz, Phase.UTILITIES, Blocks.STONECUTTER, Blocks.COBBLESTONE);
        }

        for (int floor = 0; floor < d.floors(); floor++) {
            int fy = floor * 4;
            acc.wallTorch(lx, fy + 2, 0, Direction.EAST);
            acc.wallTorch(rx, fy + 2, 0, Direction.WEST);
        }
    }

    private static void applyCustomOps(BlueprintAcc acc, Design d, Palette pal, int hw, int hd, boolean freeform) {
        if (d.ops() == null || d.ops().isEmpty()) return;
        for (DesignOp op : d.ops()) {
            String meta = op.meta() == null ? "" : op.meta();
            int minX = Math.min(op.dx1(), op.dx2()), maxX = Math.max(op.dx1(), op.dx2());
            int minY = Math.min(op.dy1(), op.dy2()), maxY = Math.max(op.dy1(), op.dy2());
            int minZ = Math.min(op.dz1(), op.dz2()), maxZ = Math.max(op.dz1(), op.dz2());
            if ("clear".equals(op.op()) || "carve".equals(op.op()) || "air".equals(op.op())) {
                for (int y = minY; y <= maxY; y++)
                    for (int z = minZ; z <= maxZ; z++)
                        for (int x = minX; x <= maxX; x++) acc.carve(x, y, z, !freeform);
                continue;
            }

            Block b = "water".equals(op.op()) ? Blocks.WATER : lookupBlock(op.blockId(), pal.wood.planks());
            if (b == null || b == Blocks.AIR) continue;
            Phase ph = inferPhase(minY, b);
            Direction dir = parseMetaDir(meta, Direction.NORTH);

            switch (op.op()) {
                case "lantern" -> acc.lantern(op.dx1(), op.dy1(), op.dz1(), meta.contains("hang"));
                case "wall_torch" -> acc.wallTorch(op.dx1(), op.dy1(), op.dz1(), dir);
                case "torch" -> acc.put(op.dx1(), op.dy1(), op.dz1(), Phase.DECOR, Blocks.TORCH, Blocks.TORCH);
                case "flower" -> acc.put(op.dx1(), op.dy1(), op.dz1(), Phase.DECOR, b == pal.wood.planks() ? pal.pot1 : b, Blocks.TORCH);
                case "water" -> placeVolume(acc, minX, minY, minZ, maxX, maxY, maxZ, Phase.DECOR, Blocks.WATER, freeform);
                case "pillar" -> {
                    for (int y = minY; y <= maxY; y++) {
                        BlockState ps = b.defaultBlockState();
                        if (ps.hasProperty(RotatedPillarBlock.AXIS)) ps = ps.setValue(RotatedPillarBlock.AXIS, Direction.Axis.Y);
                        acc.placeChecked(op.dx1(), y, op.dz1(), inferPhase(y, b), ps, b, "", freeform);
                    }
                }
                case "stair" -> {
                    Block stairBlk = (b instanceof StairBlock) ? b : pal.stone.stairs();
                    Half half = meta.contains("top") ? Half.TOP : Half.BOTTOM;
                    for (int y = minY; y <= maxY; y++)
                        for (int z = minZ; z <= maxZ; z++)
                            for (int x = minX; x <= maxX; x++) acc.stair(x, y, z, Phase.ROOF, stairBlk, dir, half, Blocks.COBBLESTONE_STAIRS);
                }
                case "slab" -> {
                    Block slabBlk = (b instanceof SlabBlock) ? b : pal.stone.slab();
                    SlabType st = meta.contains("top") ? SlabType.TOP : (meta.contains("double") ? SlabType.DOUBLE : SlabType.BOTTOM);
                    for (int y = minY; y <= maxY; y++)
                        for (int z = minZ; z <= maxZ; z++)
                            for (int x = minX; x <= maxX; x++) acc.slab(x, y, z, Phase.ROOF, slabBlk, st, Blocks.COBBLESTONE_SLAB);
                }
                case "door" -> acc.door(op.dx1(), op.dy1(), op.dz1(), dir, (b instanceof DoorBlock) ? b : pal.wood.door());
                case "bed" -> acc.bed(op.dx1(), op.dy1(), op.dz1(), dir, (b instanceof BedBlock) ? b : pal.bed1);
                case "double_chest" -> acc.doubleChest(op.dx1(), op.dy1(), op.dz1(), dir);
                case "furnace" -> acc.furnace(op.dx1(), op.dy1(), op.dz1(), (b instanceof AbstractFurnaceBlock) ? b : Blocks.FURNACE, dir);
                case "crafting_table" -> acc.put(op.dx1(), op.dy1(), op.dz1(), Phase.UTILITIES, Blocks.CRAFTING_TABLE, Blocks.CRAFTING_TABLE);
                case "ladder" -> acc.ladder(op.dx1(), minY, maxY, op.dz1(), dir);
                case "hollow_box", "walls" -> {
                    boolean capFloorCeil = "hollow_box".equals(op.op());
                    for (int y = minY; y <= maxY; y++) {
                        for (int z = minZ; z <= maxZ; z++) {
                            for (int x = minX; x <= maxX; x++) {
                                boolean edge = (x == minX || x == maxX || z == minZ || z == maxZ
                                    || (capFloorCeil && (y == minY || y == maxY)));
                                if (edge) acc.placeChecked(x, y, z, inferPhase(y, b), b.defaultBlockState(), b, "", freeform);
                                else acc.carve(x, y, z, !freeform);
                            }
                        }
                    }
                }
                case "cylinder", "circle", "ring" -> {
                    int r = clamp(op.dx2() != 0 ? Math.abs(op.dx2()) : Math.max(2, Math.abs(maxX - op.dx1())), 1, 14);
                    boolean ringOnly = "ring".equals(op.op()) || meta.contains("ring") || meta.contains("hollow");
                    for (int y = minY; y <= maxY; y++) {
                        for (int z = op.dz1() - r; z <= op.dz1() + r; z++) {
                            for (int x = op.dx1() - r; x <= op.dx1() + r; x++) {
                                double dist = Math.hypot(x - op.dx1(), z - op.dz1());
                                boolean hit = ringOnly ? (Math.round(dist) == r) : (dist <= r + 0.35);
                                if (!hit) continue;
                                if (b instanceof SlabBlock) {
                                    SlabType st = meta.contains("top") ? SlabType.TOP : SlabType.BOTTOM;
                                    acc.slab(x, y, z, inferPhase(y, b), b, st, Blocks.COBBLESTONE_SLAB);
                                } else {
                                    acc.placeChecked(x, y, z, inferPhase(y, b), b.defaultBlockState(), b, "", freeform);
                                }
                            }
                        }
                    }
                }
                case "dome", "sphere" -> {
                    int r = clamp(op.dx2() != 0 ? Math.abs(op.dx2()) : 4, 1, 12);
                    boolean hollow = meta.contains("hollow") || "dome".equals(op.op());
                    int startDy = "dome".equals(op.op()) ? 0 : -r;
                    for (int dy = startDy; dy <= r; dy++) {
                        if (op.dy1() + dy < -1) continue;
                        for (int dz = -r; dz <= r; dz++) {
                            for (int dx = -r; dx <= r; dx++) {
                                double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                                boolean hit = hollow ? (dist >= r - 1.15 && dist <= r + 0.35) : (dist <= r + 0.35);
                                if (hit) acc.placeChecked(op.dx1() + dx, op.dy1() + dy, op.dz1() + dz, Phase.ROOF, b.defaultBlockState(), b, "", freeform);
                            }
                        }
                    }
                }
                case "cone", "spire" -> {
                    int r0 = clamp(op.dx2() != 0 ? Math.abs(op.dx2()) : 4, 1, 12);
                    int span = Math.max(1, maxY - minY);
                    for (int y = minY; y <= maxY; y++) {
                        double t = (double) (y - minY) / (span + 0.5);
                        int ry = Math.max(0, (int) Math.round(r0 * (1.0 - t)));
                        for (int z = op.dz1() - ry; z <= op.dz1() + ry; z++) {
                            for (int x = op.dx1() - ry; x <= op.dx1() + ry; x++) {
                                if (ry == 0 || Math.abs(x - op.dx1()) == ry || Math.abs(z - op.dz1()) == ry) {
                                    acc.placeChecked(x, y, z, Phase.ROOF, b.defaultBlockState(), b, "", freeform);
                                }
                            }
                        }
                    }
                }
                case "arch" -> {
                    int h = Math.max(2, maxY - minY);
                    if (Math.abs(maxX - minX) >= Math.abs(maxZ - minZ)) {
                        int midX = (minX + maxX) / 2;
                        int halfSpan = Math.max(1, (maxX - minX) / 2);
                        for (int z = minZ; z <= maxZ; z++) {
                            for (int x = minX; x <= maxX; x++) {
                                double norm = (double) (x - midX) / halfSpan;
                                int clearH = Math.max(0, (int) Math.round(h * (1.0 - norm * norm)));
                                for (int dy = 0; dy <= h; dy++) {
                                    int y = minY + dy;
                                    if (dy >= clearH) acc.placeChecked(x, y, z, ph, b.defaultBlockState(), b, "", freeform);
                                    else acc.carve(x, y, z, !freeform);
                                }
                            }
                        }
                    } else {
                        int midZ = (minZ + maxZ) / 2;
                        int halfSpan = Math.max(1, (maxZ - minZ) / 2);
                        for (int x = minX; x <= maxX; x++) {
                            for (int z = minZ; z <= maxZ; z++) {
                                double norm = (double) (z - midZ) / halfSpan;
                                int clearH = Math.max(0, (int) Math.round(h * (1.0 - norm * norm)));
                                for (int dy = 0; dy <= h; dy++) {
                                    int y = minY + dy;
                                    if (dy >= clearH) acc.placeChecked(x, y, z, ph, b.defaultBlockState(), b, "", freeform);
                                    else acc.carve(x, y, z, !freeform);
                                }
                            }
                        }
                    }
                }
                case "fill", "box", "set" -> {
                    if (!freeform && Math.abs(minX) < hw && Math.abs(minZ) < hd && minY <= 1) continue;
                    placeVolume(acc, minX, minY, minZ, maxX, maxY, maxZ, ph, b, freeform);
                }
                default -> {}
            }
        }
    }

    private static void placeVolume(BlueprintAcc acc, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                    Phase ph, Block b, boolean freeform) {
        for (int y = minY; y <= maxY; y++)
            for (int z = minZ; z <= maxZ; z++)
                for (int x = minX; x <= maxX; x++)
                    acc.placeChecked(x, y, z, y < 0 ? Phase.FOUNDATION : ph, b.defaultBlockState(), b, "", freeform);
    }

    private static Phase inferPhase(int y, Block b) {
        if (y < 0) return Phase.FOUNDATION;
        if (b == Blocks.WATER || b instanceof FlowerPotBlock || b == Blocks.TORCH || b == Blocks.WALL_TORCH
            || b == Blocks.LANTERN || b == Blocks.SEA_LANTERN || b instanceof CarpetBlock) return Phase.DECOR;
        if (b instanceof StairBlock || b instanceof SlabBlock) return Phase.ROOF;
        if (b instanceof ChestBlock || b instanceof AbstractFurnaceBlock || b instanceof BedBlock || b instanceof DoorBlock
            || b == Blocks.CRAFTING_TABLE || b == Blocks.ENCHANTING_TABLE || b == Blocks.ANVIL) return Phase.UTILITIES;
        return Phase.WALLS;
    }

    private static Direction parseMetaDir(String meta, Direction def) {
        if (meta == null || meta.isEmpty()) return def;
        if (meta.contains("south")) return Direction.SOUTH;
        if (meta.contains("east")) return Direction.EAST;
        if (meta.contains("west")) return Direction.WEST;
        if (meta.contains("north")) return Direction.NORTH;
        return def;
    }

    private static final class BlueprintAcc {
        final BlockPos origin;
        final Direction front;
        final Palette pal;
        final Map<BlockPos, BuildStep> byPos = new LinkedHashMap<>();

        BlueprintAcc(BlockPos origin, Direction front, Palette pal) {
            this.origin = origin.immutable();
            this.front = front;
            this.pal = pal;
        }

        BlockPos wp(int dx, int dy, int dz) {
            return toWorldPos(origin, front, dx, dy, dz);
        }

        void put(int dx, int dy, int dz, Phase phase, BlockState state, Block fallback, String tag) {
            BlockPos p = wp(dx, dy, dz);
            byPos.put(p, new BuildStep(p, state, phase, MultiKind.SINGLE, Direction.NORTH, state.getBlock(), fallback, tag));
        }

        void put(int dx, int dy, int dz, Phase phase, Block block, Block fallback) {
            put(dx, dy, dz, phase, block.defaultBlockState(), fallback, "");
        }

        void fill(int x1, int y1, int z1, int x2, int y2, int z2, Phase phase, Block block, Block fallback) {
            for (int y = y1; y <= y2; y++) {
                for (int z = z1; z <= z2; z++) {
                    for (int x = x1; x <= x2; x++) {
                        put(x, y, z, phase, block, fallback);
                    }
                }
            }
        }

        void placeChecked(int dx, int dy, int dz, Phase phase, BlockState state, Block fallback, String tag, boolean allowOverwrite) {
            BlockPos p = wp(dx, dy, dz);
            if (!allowOverwrite) {
                BuildStep ex = byPos.get(p);
                if (ex != null && (ex.phase() == Phase.UTILITIES || ex.multi() != MultiKind.SINGLE)) return;
            }
            byPos.put(p, new BuildStep(p, state, phase, MultiKind.SINGLE, Direction.NORTH, state.getBlock(), fallback, tag));
        }

        void carve(int dx, int dy, int dz, boolean protectUtilities) {
            BlockPos p = wp(dx, dy, dz);
            if (protectUtilities) {
                BuildStep ex = byPos.get(p);
                if (ex != null && (ex.phase() == Phase.UTILITIES || ex.multi() != MultiKind.SINGLE)) return;
            }
            byPos.remove(p);
        }

        void fillIfNoUtility(int x1, int y1, int z1, int x2, int y2, int z2, Phase phase, Block block) {
            for (int y = y1; y <= y2; y++) {
                for (int z = z1; z <= z2; z++) {
                    for (int x = x1; x <= x2; x++) {
                        placeChecked(x, y, z, phase, block.defaultBlockState(), Blocks.COBBLESTONE, "", false);
                    }
                }
            }
        }

        void logColumn(int dx, int y1, int y2, int dz, Phase phase, Block logBlock) {
            BlockState s = logBlock.defaultBlockState();
            if (s.hasProperty(RotatedPillarBlock.AXIS)) s = s.setValue(RotatedPillarBlock.AXIS, Direction.Axis.Y);
            for (int y = y1; y <= y2; y++) put(dx, y, dz, phase, s, Blocks.OAK_PLANKS, "");
        }

        void logBeamX(int x1, int x2, int dy, int dz, Phase phase, Block logBlock) {
            Direction.Axis axis = toWorldDir(front, Direction.EAST).getAxis();
            BlockState s = logBlock.defaultBlockState();
            if (s.hasProperty(RotatedPillarBlock.AXIS)) s = s.setValue(RotatedPillarBlock.AXIS, axis);
            for (int x = x1; x <= x2; x++) put(x, dy, dz, phase, s, Blocks.OAK_PLANKS, "");
        }

        void logBeamZ(int dx, int dy, int z1, int z2, Phase phase, Block logBlock) {
            Direction.Axis axis = toWorldDir(front, Direction.NORTH).getAxis();
            BlockState s = logBlock.defaultBlockState();
            if (s.hasProperty(RotatedPillarBlock.AXIS)) s = s.setValue(RotatedPillarBlock.AXIS, axis);
            for (int z = z1; z <= z2; z++) put(dx, dy, z, phase, s, Blocks.OAK_PLANKS, "");
        }

        void stair(int dx, int dy, int dz, Phase phase, Block stairBlock, Direction localFacing, Half half, Block fallback) {
            BlockState s = stairBlock.defaultBlockState()
                .setValue(StairBlock.FACING, toWorldDir(front, localFacing))
                .setValue(StairBlock.HALF, half);
            put(dx, dy, dz, phase, s, fallback, "");
        }

        void slab(int dx, int dy, int dz, Phase phase, Block slabBlock, SlabType type, Block fallback) {
            BlockState s = slabBlock.defaultBlockState().setValue(SlabBlock.TYPE, type);
            put(dx, dy, dz, phase, s, fallback, "");
        }

        void trapdoor(int dx, int dy, int dz, Phase phase, Block trapdoorBlock, Direction localFacing, boolean open, Half half) {
            BlockState s = trapdoorBlock.defaultBlockState()
                .setValue(TrapDoorBlock.FACING, toWorldDir(front, localFacing))
                .setValue(TrapDoorBlock.OPEN, open)
                .setValue(TrapDoorBlock.HALF, half);
            put(dx, dy, dz, phase, s, Blocks.OAK_PLANKS, "");
        }

        void furnace(int dx, int dy, int dz, Block block, Direction localFacing) {
            BlockState s = block.defaultBlockState().setValue(AbstractFurnaceBlock.FACING, toWorldDir(front, localFacing));
            put(dx, dy, dz, Phase.UTILITIES, s, Blocks.FURNACE, "smithy");
        }

        void barrel(int dx, int dy, int dz, Direction localFacing) {
            BlockState s = Blocks.BARREL.defaultBlockState().setValue(BarrelBlock.FACING, toWorldDir(front, localFacing));
            put(dx, dy, dz, Phase.UTILITIES, s, Blocks.CHEST, "storage");
        }

        void door(int dx, int dy, int dz, Direction localFacing, Block doorBlock) {
            Direction wFacing = toWorldDir(front, localFacing);
            BlockPos p = wp(dx, dy, dz);
            BlockState s = doorBlock.defaultBlockState()
                .setValue(DoorBlock.FACING, wFacing)
                .setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER)
                .setValue(DoorBlock.HINGE, DoorHingeSide.LEFT)
                .setValue(DoorBlock.OPEN, false);
            byPos.put(p, new BuildStep(p, s, Phase.UTILITIES, MultiKind.DOOR, wFacing, doorBlock, Blocks.OAK_DOOR, "door"));
            byPos.remove(p.above());
        }

        void bed(int footDx, int dy, int footDz, Direction localFacing, Block bedBlock) {
            Direction wFacing = toWorldDir(front, localFacing);
            BlockPos p = wp(footDx, dy, footDz);
            BlockState s = bedBlock.defaultBlockState()
                .setValue(BedBlock.FACING, wFacing)
                .setValue(BedBlock.PART, BedPart.FOOT);
            byPos.put(p, new BuildStep(p, s, Phase.UTILITIES, MultiKind.BED, wFacing, bedBlock, Blocks.WHITE_BED, "bed"));
            byPos.remove(p.relative(wFacing));
        }

        void doubleChest(int dx, int dy, int dz, Direction localFacing) {
            Direction wFacing = toWorldDir(front, localFacing);
            BlockPos p = wp(dx, dy, dz);
            BlockState s = Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, wFacing)
                .setValue(ChestBlock.TYPE, ChestType.LEFT);
            byPos.put(p, new BuildStep(p, s, Phase.UTILITIES, MultiKind.DOUBLE_CHEST, wFacing, Blocks.CHEST, Blocks.CHEST, "storage"));
            byPos.remove(p.relative(wFacing.getClockWise()));
        }

        void lantern(int dx, int dy, int dz, boolean hanging) {
            BlockState s = Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, hanging);
            put(dx, dy, dz, Phase.DECOR, s, Blocks.TORCH, "light");
        }

        void wallTorch(int dx, int dy, int dz, Direction localFacing) {
            BlockState s = Blocks.WALL_TORCH.defaultBlockState().setValue(WallTorchBlock.FACING, toWorldDir(front, localFacing));
            put(dx, dy, dz, Phase.DECOR, s, Blocks.WALL_TORCH, "light");
        }

        void ladder(int dx, int y1, int y2, int dz, Direction localFacing) {
            BlockState s = Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, toWorldDir(front, localFacing));
            for (int y = y1; y <= y2; y++) put(dx, y, dz, Phase.UTILITIES, s, Blocks.LADDER, "");
        }

        List<BuildStep> compileValidated() {
            // Protect multi-block partners (Chest right half, Bed head, Door upper half), Chest overhead air, and Torch/Lantern supports.
            for (var s : new ArrayList<>(byPos.values())) {
                if (s.multi() == MultiKind.DOUBLE_CHEST) {
                    BlockPos partner = s.pos().relative(s.worldFacing().getClockWise());
                    byPos.remove(partner);
                    byPos.remove(s.pos().above());
                    byPos.remove(partner.above());
                } else if (s.multi() == MultiKind.BED) {
                    byPos.remove(s.pos().relative(s.worldFacing()));
                } else if (s.multi() == MultiKind.DOOR) {
                    byPos.remove(s.pos().above());
                }
            }
            var iter = byPos.entrySet().iterator();
            while (iter.hasNext()) {
                var s = iter.next().getValue();
                if (s.primaryBlock() == Blocks.WALL_TORCH) {
                    Direction dir = s.state().getValue(WallTorchBlock.FACING);
                    BlockPos supPos = s.pos().relative(dir.getOpposite());
                    BuildStep sup = byPos.get(supPos);
                    if (sup == null || sup.state().isAir() || sup.primaryBlock() == Blocks.GLASS_PANE || sup.primaryBlock() instanceof StainedGlassPaneBlock) {
                        iter.remove();
                    }
                } else if (s.primaryBlock() == Blocks.LANTERN) {
                    boolean hanging = s.state().getValue(LanternBlock.HANGING);
                    BlockPos supPos = hanging ? s.pos().above() : s.pos().below();
                    BuildStep sup = byPos.get(supPos);
                    if (sup == null || sup.state().isAir() || sup.primaryBlock() == Blocks.WATER) {
                        iter.remove();
                    }
                }
            }

            var list = new ArrayList<>(byPos.values());
            list.sort(Comparator.comparingInt((BuildStep s) -> s.phase().ordinal())
                .thenComparingInt(s -> s.pos().getY())
                .thenComparingInt(s -> s.pos().getZ())
                .thenComparingInt(s -> s.pos().getX()));
            return list;
        }
    }

    private static int countAllLogs(SimpleContainer bag) {
        int n = 0;
        for (Block log : Wood.RECIPES.keySet()) n += bag.countItem(log.asItem());
        return n;
    }

    private static int countAllPlanks(SimpleContainer bag) {
        int n = 0;
        for (Item plank : Wood.RECIPES.values()) n += bag.countItem(plank);
        return n;
    }

    static BlockPos findBuildSite(ServerLevel level, ServerPlayer p, Villager v, Design design) {
        if (level == null || p == null) return null;
        BlockPos pPos = p.blockPosition();
        Direction lookDir = Direction.fromYRot(p.getYRot());
        int hw = design.halfWidth() + 1;
        int hd = design.halfDepth() + 2;
        BlockPos forwardCenter = pPos.relative(lookDir, Math.max(8, hd + 6));

        var candidates = new ArrayList<BlockPos>();
        candidates.add(forwardCenter);
        for (Direction d : Direction.Plane.HORIZONTAL) {
            candidates.add(pPos.relative(d, hd + 6));
        }
        for (int r = 7; r <= 14; r += 3) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                candidates.add(pPos.relative(d, r));
            }
        }
        if (v != null) {
            candidates.add(v.blockPosition().relative(lookDir, hd + 4));
        }

        BlockPos best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (BlockPos cand : candidates) {
            if (!level.hasChunkAt(cand) || !level.getWorldBorder().isWithinBounds(cand)) continue;
            Direction front = chooseFacingToward(cand, pPos);
            ScoreResult res = scoreFootprint(level, cand, front, hw, hd, pPos);
            if (!res.valid) continue;
            double playerDist = Math.hypot(cand.getX() - pPos.getX(), cand.getZ() - pPos.getZ());
            double score = res.penalty + Math.abs(playerDist - (hd + 5.5)) * 1.5
                + (cand.equals(forwardCenter) ? -3.0 : 0.0);
            if (score < bestScore) {
                bestScore = score;
                best = new BlockPos(cand.getX(), res.baseY, cand.getZ());
            }
        }
        return best;
    }

    private record ScoreResult(boolean valid, int baseY, double penalty) {}

    private static ScoreResult scoreFootprint(ServerLevel level, BlockPos center, Direction front,
                                              int hw, int hd, BlockPos pPos) {
        var ys = new ArrayList<Integer>();
        double penalty = 0;
        for (int dx = -hw; dx <= hw; dx++) {
            for (int dz = -hd; dz <= hd; dz++) {
                BlockPos sample = toWorldPos(center, front, dx, 0, dz);
                if (!level.hasChunkAt(sample) || !level.getWorldBorder().isWithinBounds(sample)) {
                    return new ScoreResult(false, 64, 9999);
                }
                if (sample.getX() == pPos.getX() && sample.getZ() == pPos.getZ()) {
                    return new ScoreResult(false, 64, 9999);
                }
                BlockPos top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, sample);
                BlockPos floor = top.below();
                if (!level.getFluidState(floor).isEmpty() || !level.getFluidState(top).isEmpty()) {
                    penalty += 80.0;
                }
                BlockEntity be = level.getBlockEntity(floor);
                BlockEntity beTop = level.getBlockEntity(top);
                if (be != null || beTop != null) return new ScoreResult(false, 64, 9999);
                ys.add(top.getY());
            }
        }
        if (penalty > 240.0 || ys.isEmpty()) return new ScoreResult(false, 64, 9999);
        ys.sort(Integer::compareTo);
        int baseY = ys.get(ys.size() / 2);
        int variance = 0;
        for (int y : ys) variance += Math.abs(y - baseY);
        return new ScoreResult(true, baseY, penalty + variance * 1.2);
    }

    static boolean tryCraftOnDemand(SimpleContainer bag, Block desired) {
        if (bag == null || desired == null) return false;
        Item target = desired.asItem();
        if (target == Items.AIR) return false;
        if (bag.countItem(target) > 0) return true;

        if (desired == Blocks.OAK_PLANKS || Wood.RECIPES.containsValue(target)) {
            return craftOnePlankBatch(bag);
        }
        if (desired == Blocks.CRAFTING_TABLE) {
            return ensurePlanks(bag, 4) && consumeAnyPlanks(bag, 4) && addResult(bag, new ItemStack(Items.CRAFTING_TABLE, 1));
        }
        if (desired == Blocks.CHEST) {
            return ensurePlanks(bag, 8) && consumeAnyPlanks(bag, 8) && addResult(bag, new ItemStack(Items.CHEST, 1));
        }
        if (desired == Blocks.BARREL) {
            boolean ok = ensurePlanks(bag, 6) && ensureSlabs(bag, 2);
            if (!ok) return false;
            consumeAnyPlanks(bag, 6);
            consumeItem(bag, Items.OAK_SLAB, 2);
            return addResult(bag, new ItemStack(Items.BARREL, 1));
        }
        if (desired == Blocks.OAK_DOOR || desired instanceof DoorBlock) {
            return ensurePlanks(bag, 6) && consumeAnyPlanks(bag, 6) && addResult(bag, new ItemStack(Items.OAK_DOOR, 3));
        }
        if (desired == Blocks.OAK_STAIRS || desired instanceof StairBlock && desired != Blocks.COBBLESTONE_STAIRS && desired != Blocks.STONE_BRICK_STAIRS) {
            return ensurePlanks(bag, 6) && consumeAnyPlanks(bag, 6) && addResult(bag, new ItemStack(Items.OAK_STAIRS, 4));
        }
        if (desired == Blocks.OAK_SLAB || desired instanceof SlabBlock && desired != Blocks.COBBLESTONE_SLAB && desired != Blocks.STONE_BRICK_SLAB) {
            return ensurePlanks(bag, 3) && consumeAnyPlanks(bag, 3) && addResult(bag, new ItemStack(Items.OAK_SLAB, 6));
        }
        if (desired instanceof TrapDoorBlock) {
            return ensurePlanks(bag, 6) && consumeAnyPlanks(bag, 6) && addResult(bag, new ItemStack(Items.OAK_TRAPDOOR, 2));
        }
        if (desired instanceof FenceBlock) {
            if (!ensurePlanks(bag, 4)) return false;
            if (bag.countItem(Items.STICK) < 2 && ensurePlanks(bag, 6)) {
                consumeAnyPlanks(bag, 2);
                addResult(bag, new ItemStack(Items.STICK, 4));
            }
            if (bag.countItem(Items.STICK) < 2) return false;
            return consumeAnyPlanks(bag, 4) && consumeItem(bag, Items.STICK, 2) && addResult(bag, new ItemStack(Items.OAK_FENCE, 3));
        }
        if (desired == Blocks.LADDER) {
            if (bag.countItem(Items.STICK) < 7 && ensurePlanks(bag, 4)) {
                consumeAnyPlanks(bag, 4);
                addResult(bag, new ItemStack(Items.STICK, 8));
            }
            return bag.countItem(Items.STICK) >= 7 && consumeItem(bag, Items.STICK, 7) && addResult(bag, new ItemStack(Items.LADDER, 3));
        }
        if (desired == Blocks.FURNACE) {
            return bag.countItem(Items.COBBLESTONE) >= 8 && consumeItem(bag, Items.COBBLESTONE, 8)
                && addResult(bag, new ItemStack(Items.FURNACE, 1));
        }
        if (desired == Blocks.COBBLESTONE_STAIRS) {
            return bag.countItem(Items.COBBLESTONE) >= 6 && consumeItem(bag, Items.COBBLESTONE, 6)
                && addResult(bag, new ItemStack(Items.COBBLESTONE_STAIRS, 4));
        }
        if (desired == Blocks.COBBLESTONE_SLAB) {
            return bag.countItem(Items.COBBLESTONE) >= 3 && consumeItem(bag, Items.COBBLESTONE, 3)
                && addResult(bag, new ItemStack(Items.COBBLESTONE_SLAB, 6));
        }
        if (desired == Blocks.COBBLESTONE_WALL) {
            return bag.countItem(Items.COBBLESTONE) >= 6 && consumeItem(bag, Items.COBBLESTONE, 6)
                && addResult(bag, new ItemStack(Items.COBBLESTONE_WALL, 6));
        }
        if (desired == Blocks.TORCH || desired == Blocks.WALL_TORCH) {
            if (bag.countItem(Items.STICK) < 1 && ensurePlanks(bag, 2)) {
                consumeAnyPlanks(bag, 2);
                addResult(bag, new ItemStack(Items.STICK, 4));
            }
            Item coal = bag.countItem(Items.COAL) > 0 ? Items.COAL : (bag.countItem(Items.CHARCOAL) > 0 ? Items.CHARCOAL : null);
            if (coal != null && bag.countItem(Items.STICK) >= 1) {
                return consumeItem(bag, coal, 1) && consumeItem(bag, Items.STICK, 1) && addResult(bag, new ItemStack(Items.TORCH, 4));
            }
            return false;
        }
        if (desired instanceof BedBlock) {
            return ensurePlanks(bag, 3) && Wingman.tryCraftSpareBedOffline(bag, Map.of(), true);
        }
        return false;
    }

    private static boolean craftOnePlankBatch(SimpleContainer bag) {
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (s.isEmpty() || !(s.getItem() instanceof BlockItem bi)) continue;
            Item plank = Wood.RECIPES.get(bi.getBlock());
            if (plank == null) continue;
            bag.removeItem(i, 1);
            addResult(bag, new ItemStack(plank, 4));
            return true;
        }
        return false;
    }

    private static boolean ensurePlanks(SimpleContainer bag, int need) {
        while (countAllPlanks(bag) < need && countAllLogs(bag) > 0) {
            if (!craftOnePlankBatch(bag)) break;
        }
        return countAllPlanks(bag) >= need;
    }

    private static boolean ensureSlabs(SimpleContainer bag, int need) {
        if (bag.countItem(Items.OAK_SLAB) >= need) return true;
        if (!ensurePlanks(bag, 3)) return false;
        return consumeAnyPlanks(bag, 3) && addResult(bag, new ItemStack(Items.OAK_SLAB, 6));
    }

    private static boolean consumeAnyPlanks(SimpleContainer bag, int amount) {
        if (countAllPlanks(bag) < amount) return false;
        int left = amount;
        for (int i = 0; i < bag.getContainerSize() && left > 0; i++) {
            ItemStack s = bag.getItem(i);
            if (s.isEmpty() || !Wood.RECIPES.containsValue(s.getItem())) continue;
            int take = Math.min(s.getCount(), left);
            bag.removeItem(i, take);
            left -= take;
        }
        return left == 0;
    }

    static boolean consumeItem(SimpleContainer bag, Item item, int amount) {
        if (bag.countItem(item) < amount) return false;
        int left = amount;
        for (int i = 0; i < bag.getContainerSize() && left > 0; i++) {
            ItemStack s = bag.getItem(i);
            if (s.isEmpty() || s.getItem() != item) continue;
            int take = Math.min(s.getCount(), left);
            bag.removeItem(i, take);
            left -= take;
        }
        return left == 0;
    }

    private static boolean addResult(SimpleContainer bag, ItemStack stack) {
        return bag.addItem(stack).isEmpty();
    }

    static final class Job {
        private enum Stage { IDLE, DESIGNING, MAPPED, GATHERING, CLEARING, CONSTRUCTING }

        private Stage stage = Stage.IDLE;
        private Design design = designForPreset(Style.TIMBER_LODGE);
        private CompletableFuture<VoxelPlan> pendingDesign;
        private volatile int serial;
        private MappedBuild mapped;
        private String rawPrompt = "";
        private String biomeHint = "";
        private String dimension = "";
        private BlockPos siteCenter;
        private Direction front = Direction.SOUTH;
        private final ArrayDeque<Order> pendingGathers = new ArrayDeque<>();
        private Expedition gatherTrip;
        private final ArrayDeque<BlockPos> clearQueue = new ArrayDeque<>();
        private final ArrayDeque<BuildStep> buildQueue = new ArrayDeque<>();
        private final Map<BlockPos, Integer> skippedAttempts = new HashMap<>();
        private int missingBedsCount;
        private int placedCount;
        private int totalPlanned;
        private int deadline;
        private int nextProgressTick;
        private int nextMoveTick;
        private int buildWaitTicks;
        private BlockPos smithyPos;
        private BlockPos storagePos;

        boolean active() { return stage != Stage.IDLE; }

        String status() {
            return switch (stage) {
                case DESIGNING -> "planning the full 3D blueprint with NIM";
                case MAPPED -> mapped.status();
                case GATHERING -> "gathering materials for " + design.title() + (gatherTrip != null ? " (" + gatherTrip.status() + ")" : "");
                case CLEARING -> "preparing site for " + design.title();
                case CONSTRUCTING -> "building " + design.title() + " (" + placedCount + "/" + Math.max(1, totalPlanned) + ")";
                case IDLE -> "idle";
            };
        }

        void cancel(Villager v) {
            serial++;
            mapped = null;
            if (pendingDesign != null) {
                pendingDesign.cancel(false);
                pendingDesign = null;
            }
            if (gatherTrip != null) {
                gatherTrip.cancel(v);
                gatherTrip = null;
            }
            pendingGathers.clear();
            clearQueue.clear();
            buildQueue.clear();
            skippedAttempts.clear();
            stage = Stage.IDLE;
            if (v != null) v.getNavigation().stop();
        }

        String start(ServerPlayer p, Villager v, Backpack bp, Planner planner, Forest.Memory forests,
                     Survey survey, Doors.PassageController doors, Forest.Replanter replanter,
                     String prompt, int now) {
            return start(p, v, bp, planner, forests, survey, doors, replanter, prompt, now, Nim.MODEL);
        }

        String start(ServerPlayer p, Villager v, Backpack bp, Planner planner, Forest.Memory forests,
                     Survey survey, Doors.PassageController doors, Forest.Replanter replanter,
                     String prompt, int now, String model) {
            if (p == null || v == null || !v.isAlive() || bp == null) return "I can't start building right now.";
            ServerLevel level = ChunkAnchor.levelOf(v, p);
            if (p.level() != level) return "I need to be in the same dimension to build there.";

            cancel(v);
            this.rawPrompt = prompt == null ? "base" : prompt;
            this.biomeHint = level.getBiome(p.blockPosition()).unwrapKey()
                .map(k -> k.identifier().toString()).orElse("minecraft:plains");
            this.dimension = level.dimension().identifier().toString();
            this.placedCount = 0;
            this.missingBedsCount = 0;
            this.smithyPos = null;
            this.storagePos = null;
            this.nextProgressTick = now + 80;
            this.nextMoveTick = now;
            this.buildWaitTicks = 0;
            this.deadline = now + 24000;

            boolean saved=rawPrompt.strip().matches("(?i)(?:build )?(?:the )?saved farm[.!]?");
            if (saved || Nim.ready()) {
                this.stage = Stage.DESIGNING;
                int token=serial;
                String request=rawPrompt;
                siteCenter=p.blockPosition().immutable();
                front=Direction.fromYRot(p.getYRot());
                if(saved) {
                    pendingDesign=CompletableFuture.supplyAsync(Architect::savedFarm);
                    return "Checking the saved 45x18x45 farm and nearby land.";
                }
                String context="Biome="+biomeHint+", creative="+p.isCreative();
                pendingDesign=CompletableFuture.supplyAsync(() -> Architect.plan(request,context,
                    (instructions,budget)->Nim.architect(model,instructions,budget),()->token!=serial)).thenCompose(f->f);
                return "I'll design the entire 3D map first, then check the site.";
            }
            if (!rawPrompt.toLowerCase(Locale.ROOT).matches("(?:(?:build|make) )?(?:a |an )?(?:small |large |wooden |stone |timber )?(?:base|house|cabin|lodge|castle|watchtower|tower|fort|home)"))
                return "I need a configured NIM connection to design this custom build.";
            Design chosen = fallbackDesign(rawPrompt, biomeHint, bp.storage());
            return applyDesignAndStart(level, p, v, bp, planner, forests, survey, doors, replanter, chosen, now);
        }

        private String applyDesignAndStart(ServerLevel level, ServerPlayer p, Villager v, Backpack bp,
                                           Planner planner, Forest.Memory forests, Survey survey,
                                           Doors.PassageController doors, Forest.Replanter replanter,
                                           Design chosen, int now) {
            this.design = chosen;
            BlockPos site = findBuildSite(level, p, v, chosen);
            if (site == null) {
                cancel(v);
                return "I couldn't find enough open terrain nearby to build " + chosen.title() + " (" + chosen.width() + "x" + chosen.depth() + ").";
            }

            this.siteCenter = site.immutable();
            this.front = chooseFacingToward(siteCenter, p.blockPosition());
            List<BuildStep> steps = generateBlueprint(chosen, siteCenter, front);
            this.buildQueue.clear();
            this.buildQueue.addAll(steps);
            this.totalPlanned = steps.size();
            this.clearQueue.clear();
            populateClearQueue(level, steps);

            String summary = chosen.width() + "x" + chosen.depth() + ", " + chosen.floors() + " floor(s), "
                + chosen.roof() + " roof"
                + (!"none".equals(chosen.wing()) ? ", " + chosen.wing() + " wing" : "")
                + ", " + chosen.wood() + " + " + chosen.stone();

            if (!p.isCreative()) {
                MaterialPlan needs = estimateCoreNeeds(chosen, bp.storage());
                if (needs.logsNeeded() > 0) pendingGathers.add(new Order("logs", Math.min(28, needs.logsNeeded())));
                if (needs.stoneNeeded() > 0) pendingGathers.add(new Order("block", Math.min(96, needs.stoneNeeded()), "stone"));
                if (needs.coalNeeded() > 0) pendingGathers.add(new Order("block", Math.min(6, needs.coalNeeded()), "coal ore"));
                if (!pendingGathers.isEmpty()) {
                    this.stage = Stage.GATHERING;
                    launchNextGather(p, v, bp.storage(), planner, forests, survey, doors, replanter, now);
                    return "Designed '" + chosen.title() + "' (" + summary + ")! Gathering wood/stone first (" + totalPlanned + " parts)...";
                }
            }

            this.stage = clearQueue.isEmpty() ? Stage.CONSTRUCTING : Stage.CLEARING;
            return "Building AI design '" + chosen.title() + "' (" + summary + ", " + totalPlanned
                + " parts) at " + siteCenter.toShortString() + "!";
        }

        private void populateClearQueue(ServerLevel level, List<BuildStep> steps) {
            var blueprintSet = new HashSet<BlockPos>();
            for (var s : steps) {
                blueprintSet.add(s.pos());
                if (s.multi() == MultiKind.DOOR) blueprintSet.add(s.pos().above());
                if (s.multi() == MultiKind.BED) blueprintSet.add(s.pos().relative(s.worldFacing()));
                if (s.multi() == MultiKind.DOUBLE_CHEST) blueprintSet.add(s.pos().relative(s.worldFacing().getClockWise()));
            }
            int cw = design.clearHalfWidth();
            int cd = design.clearHalfDepth();
            for (int y = design.heightEstimate(); y >= 0; y--) {
                for (int dz = -cd; dz <= cd; dz++) {
                    for (int dx = -cw; dx <= cw; dx++) {
                        BlockPos pos = toWorldPos(siteCenter, front, dx, y, dz);
                        if (!level.hasChunkAt(pos)) continue;
                        BlockState cur = level.getBlockState(pos);
                        if (cur.isAir() || level.getBlockEntity(pos) != null) continue;
                        if (y == 0 || blueprintSet.contains(pos) || cur.canBeReplaced()
                                || Wood.RECIPES.containsKey(cur.getBlock()) || cur.getBlock() instanceof LeavesBlock) {
                            clearQueue.add(pos.immutable());
                        }
                    }
                }
            }
        }

        private void launchNextGather(ServerPlayer p, Villager v, SimpleContainer bag, Planner planner,
                                      Forest.Memory forests, Survey survey, Doors.PassageController doors,
                                      Forest.Replanter replanter, int now) {
            while (!pendingGathers.isEmpty()) {
                Order next = pendingGathers.removeFirst();
                gatherTrip = new Expedition(forests, survey, planner, bag, replanter, doors, p, v, now, next).keepInBag();
                if (!gatherTrip.emptySearch()) return;
                String msg = gatherTrip.outcome();
                gatherTrip = null;
                Kai.say(p, (msg != null ? msg : "Skipping unreachable gather.") + " Continuing base prep.");
            }
            gatherTrip = null;
            stage = clearQueue.isEmpty() ? Stage.CONSTRUCTING : Stage.CLEARING;
            Kai.say(p, "Materials ready — starting construction of '" + design.title() + "'!");
        }

        void fastTick(ServerPlayer p, Villager v, Backpack bp, Survey survey, Survey kaiSurvey, int now) {
            if (stage == Stage.IDLE || stage == Stage.DESIGNING || p == null || v == null || !v.isAlive() || bp == null) return;
            ServerLevel level = ChunkAnchor.levelOf(v, p);
            if (!level.dimension().identifier().toString().equals(dimension)) return;

            if (stage == Stage.MAPPED) {
                if (p.level()!=level || now>=deadline) return;
                if (gatherTrip!=null) gatherTrip.fastTick(p,v,now);
                else mapped.tick(level,p,v,bp,survey,kaiSurvey,now);
                return;
            }
            if (stage == Stage.GATHERING && gatherTrip != null) {
                gatherTrip.fastTick(p, v, now);
                return;
            }
            if (stage == Stage.CLEARING) {
                stepClearing(level, p, v, bp, survey, kaiSurvey);
                return;
            }
            if (stage == Stage.CONSTRUCTING) {
                stepConstructing(level, p, v, bp, survey, kaiSurvey, now);
            }
        }

        String tick(ServerPlayer p, Villager v, Backpack bp, Planner planner, Forest.Memory forests,
                    Survey survey, Survey kaiSurvey, Atlas atlas, Path worldRoot,
                    Doors.PassageController doors, Forest.Replanter replanter, int now) {
            if (stage == Stage.IDLE) return null;
            if (p==null || v==null || !v.isAlive()) {
                cancel(v);
                return "Stopped building because the builder or owner is unavailable.";
            }
            ServerLevel level = ChunkAnchor.levelOf(v, p);
            if (p.level() != level
                    || !level.dimension().identifier().toString().equals(dimension)) {
                cancel(v);
                return "Paused building because dimension or surroundings changed.";
            }
            if (now >= deadline) {
                String last=status();
                cancel(v);
                return "Timed out while "+last+".";
            }

            if (stage == Stage.DESIGNING) {
                if (pendingDesign == null || !pendingDesign.isDone()) return null;
                VoxelPlan plan;
                try {
                    plan=pendingDesign.join();
                } catch (CompletionException | CancellationException ex) {
                    cancel(v);
                    String why=ex.getCause() instanceof VoxelPlan.Invalid invalid ? invalid.getMessage() : Nim.failure(ex);
                    return "No blocks placed. Blueprint failed: "+why.substring(0,Math.min(150,why.length()));
                }
                pendingDesign=null;
                mapped=MappedBuild.site(level,p,plan,siteCenter,front);
                var b=plan.brief;
                String size=b.width()+"x"+b.height()+"x"+b.depth();
                if (mapped==null) {
                    cancel(v);
                    return "I need a loaded "+size+" area nearby with build permission.";
                }
                stage=Stage.MAPPED;
                deadline=now+24000+plan.count()*2;
                Kai.say(p,b.title()+" ("+size+", "+plan.count()+" blocks) at "+mapped.center.toShortString()+
                    ". Planned "+String.join(", ",plan.coverage().keySet())+".");
                return null;
            }

            if (stage==Stage.MAPPED) {
                if (gatherTrip!=null) {
                    if (gatherTrip.tick(p,v,now)) {
                        gatherTrip=null;
                        bp.markDirty();
                        if (mapped.missing!=null && bp.storage().countItem(mapped.missing.asItem())==0)
                            Kai.say(p,"Still missing "+mapped.missing.getName().getString()+". Drop some near me to continue.");
                    }
                    return null;
                }
                if (mapped.failure!=null || mapped.done()) {
                    var result=mapped;
                    cancel(v);
                    if (result.failure!=null) return result.failure+". Stopped at "+result.index+"/"+result.steps.size()+".";
                    if (atlas!=null && worldRoot!=null) try {
                        if (result.storage!=null) atlas.learn(worldRoot,"storage",new Atlas.Spot(dimension,result.storage));
                        if (result.smithy!=null) atlas.learn(worldRoot,"smithy",new Atlas.Spot(dimension,result.smithy));
                    } catch (IOException ignored) {}
                    return "Finished building "+result.plan.brief.title()+" at "+result.center.toShortString()+
                        " ("+result.index+" blocks verified).";
                }
                if (mapped.missing!=null && mapped.attemptedAt!=mapped.attemptKey()) {
                    mapped.attemptedAt=mapped.attemptKey();
                    Block block=mapped.missing;
                    int qty=mapped.missingNeeded();
                    String id=net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block).getPath();
                    boolean raw=id.endsWith("_log") || block==Blocks.COBBLESTONE || block==Blocks.DIRT;
                    if (raw || Order.resolveCraftItem(id)==block.asItem()) {
                        Order order=raw ? new Order("block",qty,block==Blocks.COBBLESTONE?"stone":id.replace('_',' '))
                            : new Order("craft",qty,id);
                        gatherTrip=new Expedition(forests,survey,planner,bp.storage(),replanter,doors,p,v,now,order).keepInBag();
                        if (gatherTrip.emptySearch()) gatherTrip=null;
                    }
                    Kai.say(p,"I need "+qty+" "+id+" next. "+(gatherTrip==null?"Drop supplies for me to continue.":"I'll try gathering them."));
                }
                if(now>=nextProgressTick) {
                    nextProgressTick=now+100;
                    p.sendOverlayMessage(net.minecraft.network.chat.Component.literal("Kai | "+status()));
                }
                return null;
            }

            if (stage == Stage.GATHERING) {
                if (gatherTrip == null) {
                    launchNextGather(p, v, bp.storage(), planner, forests, survey, doors, replanter, now);
                    return null;
                }
                if (gatherTrip.tick(p, v, now)) {
                    gatherTrip = null;
                    bp.markDirty();
                    launchNextGather(p, v, bp.storage(), planner, forests, survey, doors, replanter, now);
                }
                return null;
            }

            if (now >= nextProgressTick) {
                nextProgressTick = now + 100;
                p.sendOverlayMessage(net.minecraft.network.chat.Component.literal("Kai | " + status()));
            }

            if (stage == Stage.CLEARING) {
                stepClearing(level, p, v, bp, survey, kaiSurvey);
                if (clearQueue.isEmpty()) {
                    stage = Stage.CONSTRUCTING;
                    Kai.say(p, "Site cleared! Building '" + design.title() + "'...");
                }
                return null;
            }

            if (stage == Stage.CONSTRUCTING) {
                stepConstructing(level, p, v, bp, survey, kaiSurvey, now);
                if (buildQueue.isEmpty()) {
                    return finishBuild(p, v, atlas, worldRoot, now);
                }
            }
            return null;
        }

        private void stepClearing(ServerLevel level, ServerPlayer p, Villager v, Backpack bp, Survey survey, Survey kaiSurvey) {
            int budget = 4;
            while (budget-- > 0 && !clearQueue.isEmpty()) {
                BlockPos pos = clearQueue.peekFirst();
                if (!level.hasChunkAt(pos) || !Wood.permitted(p, level, pos)) {
                    clearQueue.removeFirst();
                    continue;
                }
                BlockState cur = level.getBlockState(pos);
                if (cur.isAir() || level.getBlockEntity(pos) != null || !Wood.mineable(level, pos, cur)) {
                    clearQueue.removeFirst();
                    continue;
                }
                if (v.blockPosition().distSqr(pos) > 8.0 * 8.0) {
                    v.getNavigation().moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0.88);
                    return;
                }
                clearQueue.removeFirst();
                v.getLookControl().setLookAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
                v.swing(InteractionHand.MAIN_HAND);
                var drops = p.isCreative() ? List.<ItemStack>of()
                    : Block.getDrops(cur, level, pos, null, v, ItemStack.EMPTY);
                if (level.destroyBlock(pos, false, v, 512)) {
                    for (ItemStack d : drops) bp.storage().addItem(d.copy());
                    bp.markDirty();
                    invalidateBoth(pos, survey, kaiSurvey);
                }
            }
        }

        private void stepConstructing(ServerLevel level, ServerPlayer p, Villager v, Backpack bp,
                                      Survey survey, Survey kaiSurvey, int now) {
            int budget = 3;
            while (budget-- > 0 && !buildQueue.isEmpty()) {
                BuildStep step = buildQueue.peekFirst();
                BlockPos pos = step.pos();
                if (!level.hasChunkAt(pos) || !Wood.permitted(p, level, pos)) {
                    buildQueue.removeFirst();
                    continue;
                }

                double horizDistSq = Math.pow(v.getX() - (pos.getX() + 0.5), 2) + Math.pow(v.getZ() - (pos.getZ() + 0.5), 2);
                if (horizDistSq > 8.5 * 8.5) {
                    if (now >= nextMoveTick || v.getNavigation().isDone()) {
                        nextMoveTick = now + 8;
                        v.getNavigation().moveTo(pos.getX() + 0.5, siteCenter.getY(), pos.getZ() + 0.5, 0.88);
                    }
                    if (++buildWaitTicks < 50) return;
                    buildWaitTicks = 0;
                } else {
                    buildWaitTicks = 0;
                }

                if (wouldTrapEntity(p, step) && skippedAttempts.getOrDefault(pos, 0) < 6) {
                    skippedAttempts.merge(pos, 1, Integer::sum);
                    buildQueue.removeFirst();
                    if (buildQueue.size() < 4) return;
                    buildQueue.addLast(step);
                    return;
                }
                if (wouldTrapEntity(v, step)) {
                    BlockPos safe = toWorldPos(siteCenter, front, 0, 0, design.halfDepth() + 3);
                    if (level.isEmptyBlock(safe) && level.isEmptyBlock(safe.above())) {
                        v.snapTo(safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5);
                    }
                }

                buildQueue.removeFirst();
                if (placeBuildStep(level, p, v, bp, step, survey, kaiSurvey)) {
                    placedCount++;
                }
            }
        }

        private static boolean wouldTrapEntity(net.minecraft.world.entity.LivingEntity e, BuildStep step) {
            if (e == null || step.state().isAir() || step.state().getBlock() instanceof CarpetBlock) return false;
            AABB box = e.getBoundingBox();
            if (box.intersects(new AABB(step.pos()))) return true;
            if (step.multi() == MultiKind.DOOR && box.intersects(new AABB(step.pos().above()))) return true;
            if (step.multi() == MultiKind.BED && box.intersects(new AABB(step.pos().relative(step.worldFacing())))) return true;
            if (step.multi() == MultiKind.DOUBLE_CHEST && box.intersects(new AABB(step.pos().relative(step.worldFacing().getClockWise())))) return true;
            return false;
        }

        private boolean placeBuildStep(ServerLevel level, ServerPlayer p, Villager v, Backpack bp,
                                       BuildStep step, Survey survey, Survey kaiSurvey) {
            boolean creative = p.isCreative();
            SimpleContainer bag = bp.storage();
            BlockPos pos = step.pos();
            BlockState targetState = resolvePlayableState(creative, bag, step);
            if (targetState == null) {
                if (step.multi() == MultiKind.BED) missingBedsCount++;
                return false;
            }

            if (step.phase() == Phase.FOUNDATION) {
                for (int down = 1; down <= 2; down++) {
                    BlockPos under = pos.below(down);
                    if (level.hasChunkAt(under) && level.isEmptyBlock(under) && Wood.permitted(p, level, under)) {
                        level.setBlockAndUpdate(under, Blocks.COBBLESTONE.defaultBlockState());
                        invalidateBoth(under, survey, kaiSurvey);
                    }
                }
            }

            boolean ok = switch (step.multi()) {
                case DOOR -> Builder.placeDoor(level, pos, targetState);
                case BED -> Builder.placeBed(level, pos, step.worldFacing(), targetState);
                case DOUBLE_CHEST -> placeDoubleChest(level, pos, step.worldFacing(), targetState);
                case SINGLE -> {
                    boolean placed = level.setBlockAndUpdate(pos, targetState);
                    if (placed && (targetState.getBlock() instanceof IronBarsBlock || targetState.getBlock() instanceof FenceBlock
                            || targetState.getBlock() instanceof WallBlock || targetState.getBlock() instanceof StairBlock)) {
                        BlockState shaped = Block.updateFromNeighbourShapes(targetState, level, pos);
                        if (shaped != targetState) level.setBlockAndUpdate(pos, shaped);
                    }
                    yield placed;
                }
            };
            if (!ok) return false;

            if (step.roleTag().equals("smithy") && smithyPos == null) smithyPos = pos.immutable();
            if (step.roleTag().equals("storage") && storagePos == null) storagePos = pos.immutable();

            v.getLookControl().setLookAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
            HandVisual.show(v,targetState.getBlock().asItem());
            v.swing(InteractionHand.MAIN_HAND);
            level.playSound(null, pos, targetState.getSoundType().getPlaceSound(), SoundSource.BLOCKS, 0.7f, 1.0f);
            invalidateBoth(pos, survey, kaiSurvey);
            bp.markDirty();
            return true;
        }

        private static BlockState resolvePlayableState(boolean creative, SimpleContainer bag, BuildStep step) {
            if (creative) return step.state();

            Block primary = step.primaryBlock();
            Block fallback = step.fallbackBlock();
            int qtyNeeded = step.multi() == MultiKind.DOUBLE_CHEST ? 2 : 1;

            if (consumeOrCraft(bag, primary, qtyNeeded)) return step.state();
            if (fallback != null && fallback != primary && consumeOrCraft(bag, fallback, qtyNeeded)) {
                return adaptStateToFallback(step.state(), fallback);
            }
            if (step.phase() == Phase.FOUNDATION || step.phase() == Phase.WALLS) {
                if (primary instanceof RotatedPillarBlock || primary.getName().getString().contains("Planks")
                        || primary == Blocks.BOOKSHELF) {
                    Item carriedPlank = firstCarriedPlank(bag);
                    if (carriedPlank == null && countAllLogs(bag) > 0 && tryCraftOnDemand(bag, Blocks.OAK_PLANKS)) {
                        carriedPlank = firstCarriedPlank(bag);
                    }
                    if (carriedPlank != null && consumeItem(bag, carriedPlank, 1)) {
                        return Block.byItem(carriedPlank).defaultBlockState();
                    }
                }
                if (consumeItem(bag, Items.COBBLESTONE, 1) || consumeItem(bag, Items.STONE, 1)) {
                    return Blocks.COBBLESTONE.defaultBlockState();
                }
            }
            if (primary instanceof StairBlock) {
                if (consumeOrCraft(bag, Blocks.OAK_STAIRS, 1)) return adaptStateToFallback(step.state(), Blocks.OAK_STAIRS);
                if (consumeOrCraft(bag, Blocks.COBBLESTONE_STAIRS, 1)) return adaptStateToFallback(step.state(), Blocks.COBBLESTONE_STAIRS);
            }
            if (primary instanceof SlabBlock) {
                if (consumeOrCraft(bag, Blocks.OAK_SLAB, 1)) return adaptStateToFallback(step.state(), Blocks.OAK_SLAB);
                if (consumeOrCraft(bag, Blocks.COBBLESTONE_SLAB, 1)) return adaptStateToFallback(step.state(), Blocks.COBBLESTONE_SLAB);
            }
            return null;
        }

        private static boolean consumeOrCraft(SimpleContainer bag, Block block, int qty) {
            if (block == null) return false;
            if (block == Blocks.WATER) return bag.countItem(Items.WATER_BUCKET) > 0;
            Item item = (block == Blocks.WALL_TORCH) ? Items.TORCH : block.asItem();
            if (item == Items.AIR) return false;
            if (block instanceof BedBlock) {
                int slot = Wingman.findBedSlot(bag);
                if (slot >= 0) {
                    bag.removeItem(slot, 1);
                    return true;
                }
                if (tryCraftOnDemand(bag, block)) {
                    slot = Wingman.findBedSlot(bag);
                    if (slot >= 0) {
                        bag.removeItem(slot, 1);
                        return true;
                    }
                }
                return false;
            }
            while (bag.countItem(item) < qty) {
                if (!tryCraftOnDemand(bag, block)) break;
            }
            return consumeItem(bag, item, qty);
        }

        private static BlockState adaptStateToFallback(BlockState original, Block fallback) {
            BlockState target = fallback.defaultBlockState();
            if (original.hasProperty(StairBlock.FACING) && target.hasProperty(StairBlock.FACING)) {
                target = target.setValue(StairBlock.FACING, original.getValue(StairBlock.FACING))
                    .setValue(StairBlock.HALF, original.getValue(StairBlock.HALF));
            } else if (original.hasProperty(SlabBlock.TYPE) && target.hasProperty(SlabBlock.TYPE)) {
                target = target.setValue(SlabBlock.TYPE, original.getValue(SlabBlock.TYPE));
            } else if (original.hasProperty(AbstractFurnaceBlock.FACING) && target.hasProperty(AbstractFurnaceBlock.FACING)) {
                target = target.setValue(AbstractFurnaceBlock.FACING, original.getValue(AbstractFurnaceBlock.FACING));
            } else if (original.hasProperty(BarrelBlock.FACING) && target.hasProperty(ChestBlock.FACING)) {
                Direction d = original.getValue(BarrelBlock.FACING);
                if (d.getAxis().isHorizontal()) target = target.setValue(ChestBlock.FACING, d);
            } else if (original.hasProperty(DoorBlock.FACING) && target.hasProperty(DoorBlock.FACING)) {
                target = target.setValue(DoorBlock.FACING, original.getValue(DoorBlock.FACING))
                    .setValue(DoorBlock.HALF, original.getValue(DoorBlock.HALF))
                    .setValue(DoorBlock.HINGE, original.getValue(DoorBlock.HINGE))
                    .setValue(DoorBlock.OPEN, original.getValue(DoorBlock.OPEN));
            }
            return target;
        }

        private static Item firstCarriedPlank(SimpleContainer bag) {
            for (int i = 0; i < bag.getContainerSize(); i++) {
                ItemStack s = bag.getItem(i);
                if (!s.isEmpty() && Wood.RECIPES.containsValue(s.getItem())) return s.getItem();
            }
            return null;
        }

        private static boolean placeDoubleChest(ServerLevel level, BlockPos leftPos, Direction facing, BlockState leftState) {
            BlockPos rightPos = leftPos.relative(facing.getClockWise());
            BlockState rightState = leftState.setValue(ChestBlock.TYPE, ChestType.RIGHT);
            if (!level.setBlock(leftPos, leftState, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE)) return false;
            if (!level.setBlock(rightPos, rightState, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE)) {
                level.setBlockAndUpdate(leftPos, leftState.setValue(ChestBlock.TYPE, ChestType.SINGLE));
                return true;
            }
            level.updateNeighborsAt(leftPos, Blocks.CHEST);
            level.updateNeighborsAt(rightPos, Blocks.CHEST);
            return true;
        }

        private String finishBuild(ServerPlayer p, Villager v, Atlas atlas, Path worldRoot, int now) {
            Design built = this.design;
            BlockPos doorCenter = toWorldPos(siteCenter, front, 0, 0, 0);
            int placed = this.placedCount;
            int bedsMissing = this.missingBedsCount;
            BlockPos smithy = this.smithyPos;
            BlockPos storage = this.storagePos;
            stage = Stage.IDLE;
            v.getNavigation().stop();

            if (atlas != null && worldRoot != null && !built.isFreeform()) {
                var homeSpot = new Atlas.Spot(dimension, doorCenter);
                try {
                    if (atlas.loadSpot(worldRoot, "home") == null) {
                        atlas.command(worldRoot, now, homeSpot, "sethome", "home", homeSpot);
                    } else {
                        atlas.command(worldRoot, now, homeSpot, "mark", "built_base", homeSpot);
                    }
                    if (smithy != null) atlas.learn(worldRoot, "smithy", new Atlas.Spot(dimension, smithy));
                    if (storage != null) atlas.learn(worldRoot, "storage", new Atlas.Spot(dimension, storage));
                } catch (IOException ignored) { /* Non-fatal landmark save. */ }
            }

            if (built.isFreeform()) {
                return "Finished building '" + built.title() + "' (" + placed + " blocks placed, "
                    + built.stone() + " + " + built.wood() + ") at " + siteCenter.toShortString() + "!";
            }
            String bedNote = bedsMissing > 0
                ? " (Bring 3 wool per bed to finish the " + bedsMissing + " remaining bed" + (bedsMissing == 1 ? "" : "s") + ".)"
                : "";
            return "Finished building '" + built.title() + "' (" + placed
                + " blocks placed — " + built.wood() + " & " + built.stone() + ", " + built.roof() + " roof"
                + (!"none".equals(built.wing()) ? ", " + built.wing() + " wing" : "")
                + ")! Saved landmarks ('home', 'smithy', 'storage')." + bedNote;
        }

        private static void invalidateBoth(BlockPos pos, Survey s1, Survey s2) {
            if (s1 != null) s1.invalidate(pos);
            if (s2 != null) s2.invalidate(pos);
        }
    }
}
