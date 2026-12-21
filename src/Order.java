package companion;

import java.util.*;
import java.util.regex.Pattern;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Block;

// Resolve ordinary requests locally so a network failure never strands a gathering order.
record Order(String product, int amount, String blockQuery) {
    Order(String product, int amount) {
        this(product, amount, null);
    }

    private static final Pattern BLOCKED_WORDS = Pattern.compile(
        ".*\\b(?:not|never|stop|avoid|dont|don t|don't|no|without|instead|unless|if|why|how|explain|couldn't|should|pretend|imagine|cancel|except|only)\\b.*");

    private static final Pattern LEAD_IN = Pattern.compile(
        "^(?:(?:hey|kai|bro|please|pls|plz|kindly|can you|could you|would you|will you|can u|could u|i want you to|i need you to|go and|go|just|now)\\s+)*");

    private static final Pattern ACTION_LEAD = Pattern.compile(
        "^(?:(?:(get|collect|gather|bring|fetch|chop(?: down)?|cut(?: down)?|harvest|mine|dig(?: up)?|grab|take|make|craft|build|smelt|cook)(?:\\s+(?:me|us))?)|(?:(?:i|we)\\s+(need|want)))\\s+(.+)$");

    private static final Pattern QTY_PREFIX = Pattern.compile(
        "^(some|a|an|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|twenty|thirty|forty|fifty|sixty|\\d+)\\s+(.+)$");

    private static final Map<String, Integer> NUMBER_WORDS = Map.ofEntries(
        Map.entry("one", 1), Map.entry("two", 2), Map.entry("three", 3), Map.entry("four", 4),
        Map.entry("five", 5), Map.entry("six", 6), Map.entry("seven", 7), Map.entry("eight", 8),
        Map.entry("nine", 9), Map.entry("ten", 10), Map.entry("eleven", 11), Map.entry("twelve", 12),
        Map.entry("thirteen", 13), Map.entry("fourteen", 14), Map.entry("fifteen", 15), Map.entry("sixteen", 16),
        Map.entry("twenty", 20), Map.entry("thirty", 30), Map.entry("forty", 40), Map.entry("fifty", 50),
        Map.entry("sixty", 60));

    static Order parse(String prompt) {
        if (prompt == null || prompt.isBlank()) return null;
        String text = prompt.toLowerCase(Locale.ROOT).replaceAll("[,!? .]+", " ").strip();
        if (text.isEmpty() || BLOCKED_WORDS.matcher(text).matches()) return null;

        text = LEAD_IN.matcher(text).replaceFirst("").strip();
        var actionMatcher = ACTION_LEAD.matcher(text);
        if (!actionMatcher.matches()) return null;

        String verb = actionMatcher.group(1) != null ? actionMatcher.group(1) : actionMatcher.group(2);
        String tail = actionMatcher.group(3).strip()
            .replaceFirst("\\s+(?:please|pls|plz|bro|thanks|thank you)$", "")
            .replaceFirst("\\s+and\\s+(?:come back|bring (?:it|them) back)$", "")
            .replaceFirst("\\s+for\\s+(?:me|us)$", "")
            .replaceFirst("\\s+(?:please|pls|plz|bro)$", "")
            .strip();
        if (tail.isEmpty()) return null;

        String countToken = null;
        String target = tail;
        var qm = QTY_PREFIX.matcher(tail);
        if (qm.matches()) {
            countToken = qm.group(1);
            target = qm.group(2).strip();
        }
        target = target.replaceFirst("^(?:more\\s+)?(?:blocks?|pieces?|chunks?|items?|units?)\\s+(?:of\\s+)?", "")
            .replaceFirst("^of\\s+", "").strip();
        if (target.isEmpty()) return null;

        if (countToken != null && !countToken.equals("some") && !countToken.equals("a") && !countToken.equals("an")) {
            int parsed = parseCount(countToken);
            if (parsed <= 0 || parsed > 64) return null;
        }

        if (target.equals("stick") && (countToken==null || List.of("a","an","one","1").contains(countToken)))
            return new Order("craft",1,"minecraft:stick");
        String craftProduct = switch (target) {
            case "wooden planks", "planks", "plank" -> "planks";
            case "sticks", "stick" -> "sticks";
            case "chest" -> "chest";
            case "crafting table", "table", "workbench" -> "table";
            default -> null;
        };
        if (craftProduct != null) {
            if (craftProduct.equals("planks") && ((target.equals("plank") && countToken==null)
                    || countToken!=null && List.of("a","an","one","1").contains(countToken)))
                return new Order("planks",1,"plank");
            if (countToken == null || List.of("some", "a", "an", "one", "1").contains(countToken)) {
                return new Order(craftProduct, 1);
            }
            int craftQty = parseCount(countToken);
            if (craftProduct.equals("planks") && craftQty > 0) return new Order("planks",craftQty);
            Item craftItem = switch (craftProduct) {
                case "chest" -> Items.CHEST;
                case "table" -> Items.CRAFTING_TABLE;
                case "sticks" -> Items.STICK;
                default -> null;
            };
            if (craftItem != null && craftQty > 0 && craftQty <= 64) {
                return new Order("craft", craftQty, BuiltInRegistries.ITEM.getKey(craftItem).toString());
            }
            return null;
        }

        boolean craftOnlyVerb = verb.equals("make") || verb.equals("craft") || verb.equals("build")
            || verb.equals("smelt") || verb.equals("cook");
        if (target.equals("wood") || target.equals("log") || target.equals("logs") || target.equals("tree") || target.equals("trees")) {
            int qty = resolveQuantity(countToken, target.equals("log"), target.equals("tree") || target.equals("trees"));
            return new Order("logs", qty);
        }

        if (craftOnlyVerb) {
            Item craftItem = resolveCraftItem(target);
            if (craftItem == null) return null;
            int qty = resolveQuantity(countToken, countToken == null || countToken.equals("a") || countToken.equals("an"), false);
            return new Order("craft", qty, BuiltInRegistries.ITEM.getKey(craftItem).toString());
        }

        BlockQuery q = BlockQuery.parse(target);
        if (!q.isEmpty()) {
            for (Block b : q.blocks) {
                if (Wood.isHarvestableBlock(b)) {
                    int qty = resolveQuantity(countToken, countToken != null && (countToken.equals("a") || countToken.equals("an")), false);
                    return new Order("block", qty, target);
                }
            }
        }

        Item fallbackItem = resolveCraftItem(target);
        if (fallbackItem != null) {
            int qty = resolveQuantity(countToken, countToken == null || countToken.equals("a") || countToken.equals("an"), false);
            return new Order("craft", qty, BuiltInRegistries.ITEM.getKey(fallbackItem).toString());
        }
        return null;
    }

    private static final Map<String, String> CRAFT_ALIASES = Map.ofEntries(
        Map.entry("workbench", "crafting_table"),
        Map.entry("table", "crafting_table"),
        Map.entry("cobble", "cobblestone"),
        Map.entry("pick", "wooden_pickaxe"),
        Map.entry("pickaxe", "wooden_pickaxe"),
        Map.entry("axe", "wooden_axe"),
        Map.entry("shovel", "wooden_shovel"),
        Map.entry("spade", "wooden_shovel"),
        Map.entry("sword", "wooden_sword"),
        Map.entry("hoe", "wooden_hoe"),
        Map.entry("wooden pick", "wooden_pickaxe"),
        Map.entry("stone pick", "stone_pickaxe"),
        Map.entry("copper pick", "copper_pickaxe"),
        Map.entry("iron pick", "iron_pickaxe"),
        Map.entry("golden pick", "golden_pickaxe"),
        Map.entry("gold pick", "golden_pickaxe"),
        Map.entry("diamond pick", "diamond_pickaxe"),
        Map.entry("netherite pick", "netherite_pickaxe"),
        Map.entry("bed", "white_bed"),
        Map.entry("boat", "oak_boat"),
        Map.entry("door", "oak_door"),
        Map.entry("fence", "oak_fence"),
        Map.entry("stairs", "oak_stairs")
    );

    static Item resolveCraftItem(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String text = raw.toLowerCase(Locale.ROOT).trim().replace('_', ' ').replaceAll("\\s+", " ");
        text = CRAFT_ALIASES.getOrDefault(text, text).replace('_', ' ');
        String normalized = text.replace(' ', '_');
        Item exact = findItem(text, normalized);
        if (exact != null) return exact;
        String singular = singularizeItem(text);
        if (!singular.equals(text)) {
            singular = CRAFT_ALIASES.getOrDefault(singular, singular).replace('_', ' ');
            return findItem(singular, singular.replace(' ', '_'));
        }
        return null;
    }

    private static Item findItem(String text, String normalized) {
        Identifier id = Identifier.tryParse(normalized.contains(":") ? normalized : "minecraft:" + normalized);
        if (id != null && BuiltInRegistries.ITEM.containsKey(id)) {
            Item item = BuiltInRegistries.ITEM.getValue(id);
            return isUnobtainable(item) ? null : item;
        }
        for (Item item : BuiltInRegistries.ITEM) {
            if (isUnobtainable(item)) continue;
            if (item.getName(new ItemStack(item)).getString().toLowerCase(Locale.ROOT).equals(text)) {
                return item;
            }
        }
        return null;
    }

    private static boolean isUnobtainable(Item item) {
        return item == Items.AIR || item == Items.BEDROCK || item == Items.BARRIER
            || item == Items.COMMAND_BLOCK || item == Items.CHAIN_COMMAND_BLOCK || item == Items.REPEATING_COMMAND_BLOCK
            || item == Items.STRUCTURE_BLOCK || item == Items.STRUCTURE_VOID || item == Items.JIGSAW
            || item == Items.LIGHT || item == Items.SPAWNER || item == Items.TRIAL_SPAWNER
            || item == Items.VAULT || item == Items.END_PORTAL_FRAME || item == Items.REINFORCED_DEEPSLATE
            || item == Items.DEBUG_STICK || item == Items.KNOWLEDGE_BOOK;
    }

    private static String singularizeItem(String s) {
        if (s.length() > 3 && (s.endsWith("ches") || s.endsWith("shes") || s.endsWith("sses") || s.endsWith("xes"))) {
            return s.substring(0, s.length() - 2);
        }
        if (s.length() > 3 && s.endsWith("s") && !s.endsWith("ss") && !s.endsWith("us")
                && !s.endsWith("glass") && !s.endsWith("shears") && !s.endsWith("stairs")) {
            return s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static int resolveQuantity(String countToken, boolean singularDefault, boolean treeDefault) {
        if (countToken == null || countToken.equals("some")) return singularDefault ? 1 : 4;
        if (countToken.equals("a") || countToken.equals("an")) return treeDefault ? 4 : 1;
        return parseCount(countToken);
    }

    private static int parseCount(String token) {
        Integer word = NUMBER_WORDS.get(token);
        if (word != null) return word;
        try {
            return Integer.parseInt(token);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    static boolean promisesWood(String reply) {
        String words = reply.toLowerCase(Locale.ROOT).replace('’', (char) 39);
        return words.matches(".*(?:i'll|i will|i'm going to|let me|on my way to|on it!?|i'm on it!?|heading to|chopping).*?(?:get|bring|gather|collect|chop|fetch|cut|mine|harvest|chopping).*?(?:wood|log|tree).*");
    }

    static boolean promisesAction(String reply) {
        if (promisesWood(reply)) return true;
        String words = reply.toLowerCase(Locale.ROOT).replace('’', (char) 39);
        return words.matches(".*(?:on it!?|i'm on it!?|heading to|on my way to|i'll (?:go |mine|get|gather|collect|chop|dig|bring|make|craft|smelt)|let me (?:go |mine|get|gather|collect|chop|dig|make|craft|smelt)).*");
    }

    static Order fromGoalText(String text, boolean preferCraft) {
        if (text == null || text.isBlank()) return null;
        Order parsed = parse(text);
        if (parsed != null) return parsed;
        String clean = text.toLowerCase(Locale.ROOT).replaceAll("[,!?.;:()]+", " ").replaceAll("\\s+", " ").strip();
        if (clean.isEmpty()) return null;
        String[] tokens = clean.split(" ");
        int qty = preferCraft ? 1 : 4;
        boolean explicitQty = false;
        for (String tok : tokens) {
            int n = tok.matches("\\d+") ? parseCount(tok) : NUMBER_WORDS.getOrDefault(tok, -1);
            if (n > 0 && n <= 64) {
                qty = n;
                explicitQty = true;
                break;
            }
        }
        // Scan 3-word down to 1-word phrases for a concrete craftable item or harvestable block.
        for (int len = Math.min(3, tokens.length); len >= 1; len--) {
            for (int i = 0; i <= tokens.length - len; i++) {
                String phrase = String.join(" ", Arrays.copyOfRange(tokens, i, i + len));
                if (preferCraft) {
                    Order craft = resolveCraftOrder(phrase, qty);
                    if (craft != null) return craft;
                } else {
                    if (List.of("wood", "log", "logs", "tree", "trees").contains(phrase)) {
                        return new Order("logs", qty);
                    }
                    BlockQuery q = BlockQuery.parse(phrase);
                    if (!q.isEmpty()) {
                        for (Block b : q.blocks) {
                            if (Wood.isHarvestableBlock(b)) return new Order("block", qty, phrase);
                        }
                    }
                }
            }
        }
        for (int len = Math.min(3, tokens.length); len >= 1; len--) {
            for (int i = 0; i <= tokens.length - len; i++) {
                String phrase = String.join(" ", Arrays.copyOfRange(tokens, i, i + len));
                Order fallback = preferCraft ? resolveMineOrder(phrase, qty, explicitQty) : resolveCraftOrder(phrase, qty);
                if (fallback != null) return fallback;
            }
        }
        return null;
    }

    static String extractQueryFromGoalText(String text) {
        if (text == null || text.isBlank()) return "";
        String clean = text.toLowerCase(Locale.ROOT).replaceAll("[,!?.;:()]+", " ").replaceAll("\\s+", " ").strip();
        String[] tokens = clean.split(" ");
        for (int len = Math.min(3, tokens.length); len >= 1; len--) {
            for (int i = 0; i <= tokens.length - len; i++) {
                String phrase = String.join(" ", Arrays.copyOfRange(tokens, i, i + len));
                if (!BlockQuery.parse(phrase).isEmpty()) return phrase;
            }
        }
        return "";
    }

    static Order fromNim(Nim.Decision d) {
        if (d == null) return null;
        int qty = d.amount() > 0 ? Math.min(64, d.amount()) : 0;
        String target = d.target() == null ? null : d.target().strip();
        return switch (d.action()) {
            case WOOD -> new Order("logs", qty > 0 ? qty : 4);
            case PLANKS -> new Order("planks", Math.max(1,qty));
            case STICKS -> qty > 1
                ? new Order("craft", qty, BuiltInRegistries.ITEM.getKey(Items.STICK).toString())
                : new Order("sticks", 1);
            case TABLE -> qty > 1
                ? new Order("craft", qty, BuiltInRegistries.ITEM.getKey(Items.CRAFTING_TABLE).toString())
                : new Order("table", 1);
            case CHEST -> qty > 1
                ? new Order("craft", qty, BuiltInRegistries.ITEM.getKey(Items.CHEST).toString())
                : new Order("chest", 1);
            case CRAFT -> resolveCraftOrder(target, qty > 0 ? qty : 1);
            case MINE -> resolveMineOrder(target, qty > 0 ? qty : 4, d.amount() > 0);
            default -> null;
        };
    }

    private static Order resolveCraftOrder(String target, int qty) {
        if (target == null || target.isBlank()) return null;
        String norm = target.toLowerCase(Locale.ROOT).trim().replaceAll("[_,]+", " ").replaceAll("\\s+", " ");
        if (norm.equals("planks") || norm.equals("wooden planks") || norm.equals("plank")) {
            return new Order("planks",qty);
        }
        if (qty == 1) {
            String legacy = switch (norm) {
                case "sticks", "stick" -> "sticks";
                case "chest" -> "chest";
                case "crafting table", "table", "workbench" -> "table";
                default -> null;
            };
            if (legacy != null) return new Order(legacy, 1);
        }
        Item item = resolveCraftItem(target);
        return item != null ? new Order("craft", qty, BuiltInRegistries.ITEM.getKey(item).toString()) : null;
    }

    private static Order resolveMineOrder(String target, int qty, boolean explicitQty) {
        if (target == null || target.isBlank()) return null;
        String norm = target.toLowerCase(Locale.ROOT).trim().replaceAll("[_,]+", " ").replaceAll("\\s+", " ");
        if (List.of("wood", "log", "logs", "tree", "trees", "timber").contains(norm)) {
            return new Order("logs", qty);
        }
        BlockQuery q = BlockQuery.parse(norm);
        if (!q.isEmpty()) {
            for (Block b : q.blocks) {
                if (Wood.isHarvestableBlock(b)) return new Order("block", qty, norm);
            }
        }
        Item fallback = resolveCraftItem(target);
        return fallback != null
            ? new Order("craft", explicitQty ? qty : 1, BuiltInRegistries.ITEM.getKey(fallback).toString())
            : null;
    }

    private static final Pattern EXPLICIT_NEGATION = Pattern.compile(
        ".*\\b(?:don'?t|do not|never|avoid|without|cancel)\\s+(?:go|get|collect|gather|mine|dig|chop|cut|harvest|make|craft|build|smelt|cook|find|search|locate|follow|wait|set|mark|give|help)\\b.*");
    private static final Pattern PURE_QUESTION = Pattern.compile(
        "^(?:how do i|how does|how can i|why do|why does|why is|why are|explain|what happens if|imagine|pretend)\\b.*");
    private static final Pattern VERB_AMOUNT = Pattern.compile(
        "\\b(?:get|bring|craft|make|mine|collect|gather|chop|cut|harvest|dig|smelt|cook)(?:\\s+(?:me|us))?\\s+(\\d+)\\b");

    static boolean allowNimDecision(String prompt, Nim.Decision decision) {
        if (decision == null) return false;
        switch (decision.action()) {
            case KEEP, SCAN, TOOL, HOME, FIND, GUIDE, SCOUT -> { return true; }
            default -> {}
        }
        String words = prompt == null ? "" : prompt.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9' ]+", " ").replaceAll("\\s+", " ").strip();
        if (EXPLICIT_NEGATION.matcher(words).matches()
                || words.startsWith("don't ") || words.startsWith("do not ") || words.startsWith("never ")) {
            return false;
        }
        if (PURE_QUESTION.matcher(words).matches()) {
            return false;
        }
        if (List.of(Nim.Action.WOOD, Nim.Action.PLANKS, Nim.Action.STICKS, Nim.Action.TABLE, Nim.Action.CHEST,
                Nim.Action.CRAFT, Nim.Action.MINE).contains(decision.action())) {
            var m = VERB_AMOUNT.matcher(words);
            while (m.find()) {
                try {
                    int n = Integer.parseInt(m.group(1));
                    if (n <= 0 || n > 64) return false;
                } catch (NumberFormatException ignored) {
                    return false;
                }
            }
        }
        return true;
    }

    static boolean authorizes(String text, Nim.Action action) {
        String words = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9']+", " ").strip();
        if (BLOCKED_WORDS.matcher(words).matches()) return false;
        // Reject amounts above 64 while permitting standard 1..64 counts.
        for (String tok : words.split("\\s+")) {
            if (tok.matches("\\d+")) {
                try {
                    int n = Integer.parseInt(tok);
                    if (n <= 0 || n > 64) return false;
                } catch (NumberFormatException ignored) {
                    return false;
                }
            }
        }
        if (!words.matches("(?:(?:kai|hey|bro|please|pls|plz|kindly|can|could|will|would|you|u|go|and|now|just) )*(?:get|bring|craft|collect|chop|cut|gather|fetch|make|build|harvest|mine|dig|smelt|cook) .*")) {
            return false;
        }
        String object = switch (action) {
            case WOOD -> "wood|logs?|trees?";
            case TABLE -> "table|workbench";
            case STICKS -> "sticks?";
            case CHEST -> "chest";
            case PLANKS -> "planks?";
            default -> "never_match";
        };
        return words.matches(".*\\b(?:" + object + ")\\b.*");
    }

    // Player deliveries specify a total. Builder and autonomous gather jobs already specify deficits.
    record Delivery(Order work, Map<Item,Integer> held, int total) {
        int stocked() { return held.values().stream().mapToInt(Integer::intValue).sum(); }
        boolean ready() { return total>0 && stocked()==total; }
        int refreshLogs(SimpleContainer bag,Map<Item,Integer> cargo) {
            if(total<=0 || !work.product().equals("logs")) throw new IllegalStateException();
            cargo.clear();
            int left=total;
            for (Block log:Wood.RECIPES.keySet()) {
                Item item=log.asItem();
                int take=Math.min(left,bag.countItem(item));
                if (take>0) cargo.put(item,take);
                left-=take;
                if(left==0) break;
            }
            return total-left;
        }
    }

    Delivery delivery(SimpleContainer bag, Planner planner, String request) {
        if (product.equals("explore") || ((product.equals("logs") || product.equals("block"))
                && request.toLowerCase(Locale.ROOT).matches(".*\\b(?:mine|dig|chop|cut|harvest)\\b.*")))
            return new Delivery(this,Map.of(),0);
        int total=amount;
        var accepted=new LinkedHashSet<Item>();
        Item target=null;
        switch(product) {
            case "logs" -> Wood.RECIPES.keySet().forEach(b->accepted.add(b.asItem()));
            case "planks" -> {
                total=plankCount();
                accepted.addAll(Wood.RECIPES.values());
            }
            case "sticks","table","chest" -> {
                total=recipe().count;
                target=recipe().output;
            }
            case "craft" -> target=resolveCraftItem(blockQuery);
            case "block" -> {
                var blocks=BlockQuery.parse(blockQuery).blocks;
                target=planner.resourceDrop(blocks);
                if (Set.of("iron","gold","copper").contains(blockQuery)) {
                    Item ingot=resolveCraftItem(blockQuery+" ingot");
                    if (ingot!=null && bag.countItem(ingot)>0) target=ingot;
                }
                if(target==null) target=resolveCraftItem(blockQuery);
                if(target==null) blocks.forEach(b->accepted.add(b.asItem()));
            }
        }
        if(target!=null) accepted.add(target);
        var held=stock(bag,accepted,total);
        int missing=total-held.values().stream().mapToInt(Integer::intValue).sum();
        Order work=this;
        if(target!=null && (product.equals("craft") || planner.hasRecipe(target) || planner.hasRawSource(target)))
            work=new Order("craft",total,BuiltInRegistries.ITEM.getKey(target).toString());
        else if(missing>0 && (product.equals("logs") || product.equals("block")))
            work=new Order(product,missing,blockQuery);
        return new Delivery(work,Map.copyOf(held),total);
    }

    private static Map<Item,Integer> stock(SimpleContainer bag,Collection<Item> items,int limit) {
        var result=new LinkedHashMap<Item,Integer>();
        for(Item item:items) {
            if(limit==0) break;
            if(item==Items.AIR || result.containsKey(item)) continue;
            int take=Math.min(limit,bag.countItem(item));
            if(take>0) result.put(item,take);
            limit-=take;
        }
        return result;
    }

    private int plankCount() { return amount==1 && blockQuery==null?4:amount; }

    Skills.Recipe recipe() { return Skills.Recipe.valueOf(product.toUpperCase(Locale.ROOT)); }

    int needed(SimpleContainer bag) {
        if (product.equals("logs") || product.equals("block") || product.equals("craft")) return amount;
        if (product.equals("explore")) return 0;
        int logs = Wood.RECIPES.keySet().stream().mapToInt(block -> bag.countItem(block.asItem())).sum();
        int boards = Wood.RECIPES.values().stream().mapToInt(bag::countItem).sum();
        if (product.equals("planks")) return Math.max(0, (plankCount()-boards+3)/4-logs);
        return Math.max(0, (recipe().cost - boards - 4 * logs + 3) / 4);
    }

    // Only the output goes to the player. Keep unrelated supplies in Kai's bag.
    boolean prepare(SimpleContainer bag, Map<Item, Integer> cargo) {
        if (product.equals("logs") || product.equals("block") || product.equals("craft") || product.equals("explore")) return true;
        if (needed(bag) > 0) return false;
        if (product.equals("planks")) {
            int wanted=plankCount();
            var boards=stock(bag,Wood.RECIPES.values(),wanted);
            int count=boards.values().stream().mapToInt(Integer::intValue).sum();
            while(count<wanted) {
                Wood.craft(bag);
                boards=stock(bag,Wood.RECIPES.values(),wanted);
                int next=boards.values().stream().mapToInt(Integer::intValue).sum();
                if(next<=count) return false;
                count=next;
            }
            cargo.clear();
            cargo.putAll(boards);
            return true;
        }
        var recipe = recipe();
        if (!new Goal(recipe, 0).attempt(bag).done()) return false;
        cargo.clear();
        cargo.put(recipe.output, recipe.count);
        return true;
    }
}
