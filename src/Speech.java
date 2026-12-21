package companion;

import java.util.Locale;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

public final class Speech {
    private static final Pattern ADDRESS=Pattern.compile("(?i)^(?:hey[ ,]+)?@?kai(?:[\\s,.:!?-]+(.*)|$)");
    public static String addressed(String raw) {
        var m=ADDRESS.matcher(raw.strip());
        if (!m.matches()) return null;
        return m.group(1)==null || m.group(1).isBlank()?"hello":m.group(1).strip();
    }

    /** Scoped to one local connection. Unaddressed chat stays private by default. */
    public static final class Dialogue {
        private long until;
        private static final long TIMEOUT=5*60*1000L;
        public record Input(String prompt,String notice) {}
        public Input accept(String raw,long now) {
            if (raw==null || raw.isBlank() || raw.stripLeading().startsWith("/")) return null;
            String addressed=Speech.addressed(raw);
            boolean direct=now<until;
            if (addressed==null && !direct) return null;
            String text=addressed!=null?addressed:raw.strip();
            String words=text.toLowerCase(Locale.ROOT).replaceAll("[.!?]+$","").strip();
            if (addressed!=null && words.equals("start direct chat")) {
                until=now+TIMEOUT;
                return new Input(null,"Direct chat on for 5 minutes after each message. All normal chat goes to Kai and may be sent to NVIDIA. Say 'end direct chat' to exit.");
            }
            if (words.equals("end direct chat")) {
                until=0;
                return new Input(null,"Direct chat off. Start messages with Kai to talk to me.");
            }
            if (direct) until=now+TIMEOUT;
            return new Input(text,null);
        }
    }

    record Intent(String action,String prompt) {}
    private static final Set<String> OLD=Set.of("wait","follow","status","wood","make","bag","give","planks","help","locate",
        "auto","stop","scout","sticks","table","chest","sethome","home","marks","compassoff","explore","forest","target","scan","survey","store","deposit");
    // Keep old typed shortcuts usable without advertising a command tree.
    static Intent slash(String input) {
        String text=input.strip();
        String[] parts=text.split("\\s+",2);
        String first=parts[0].toLowerCase(Locale.ROOT);
        String arg=parts.length==2?parts[1]:"";
        if (arg.isEmpty() && OLD.contains(first)) return new Intent(first.equals("survey")?"scan":(first.equals("deposit")?"store":first),"");
        if (first.equals("build")) return new Intent("build",arg.isEmpty()?"base":arg);
        if (Set.of("tp","teleport","summon").contains(first)) return new Intent("teleport",arg);
        if (first.equals("gather")) {
            if (arg.isEmpty()) return new Intent("gather","4");
            if (arg.matches("[1-9]|1[0-6]")) return new Intent("gather",arg);
            if (arg.matches("[-+]?\\d+")) return new Intent("limit","");
        }
        if (first.equals("goal")) {
            if (arg.matches("sticks|table|chest")) return new Intent("goal",arg.toUpperCase(Locale.ROOT));
            if (!arg.isEmpty()) return new Intent("independent",arg);
        }
        if (first.equals("memory") && (arg.isEmpty() || arg.matches("on|off|status|clear")))
            return new Intent("memory",arg.isEmpty()?"status":arg);
        if (Set.of("ask","talk","model","guide","mark","find","tool").contains(first) && !arg.isEmpty())
            return new Intent(first,arg);
        return spoken(text);
    }

    static Intent spoken(String input) {
        String words=input.toLowerCase(Locale.ROOT).replaceAll("[,.!?]+"," ").strip().replaceAll(" +"," ")
            .replaceFirst("^(?:can you |could you |would you )?(?:please )?","").replaceFirst(" please$","");
        // A material exclusion inside a direct build request is part of the design.
        boolean exclusion=words.matches("^(?:build|construct|erect|design) .+ without .+")
            && !Understanding.cautious(words.replace(" without "," "))
            && !words.matches(".*\\bwithout (?:building|constructing|making|permission|asking)\\b.*");
        if (Understanding.cautious(input) && !exclusion) {
            String tool=extractToolTarget(words);
            return tool==null?new Intent("ask",input):new Intent("tool",tool);
        }
        for(String start:List.of("follow my goal ","work on my goal ","your goal is ","focus on "))
            if(words.startsWith(start)) return new Intent("independent",words.substring(start.length()).strip());
        if(words.equals("follow my goal")) return new Intent("resume","");
        if (TeamList.recognizes(words)) return new Intent("checklist",words);
        if (words.startsWith("work independently on ") && words.length()>22)
            return new Intent("independent",words.substring("work independently on ".length()));
        if (words.startsWith("autonomously ") && words.length()>13)
            return new Intent("independent",words.substring("autonomously ".length()));
        if (words.startsWith("goal ") && words.length()>5)
            return new Intent("independent",words.substring("goal ".length()));
        if (words.equals("be autonomous") || words.equals("go autonomous") || words.equals("act autonomously")
                || words.equals("work autonomously") || words.equals("autonomous mode"))
            return new Intent("independent","");
        if (words.equals("prepare us for mining") || words.equals("prepare for mining")
                || words.equals("prep for mining") || words.equals("gear up")
                || words.equals("gear up for mining") || words.equals("get us ready for mining")
                || words.equals("prepare mining kit"))
            return new Intent("independent","prepare us for mining: upgrade armor and pickaxe, craft shield and torches, cook food, store surplus");
        if (words.equals("help out") || words.equals("help me out") || words.equals("help around base") || words.equals("prep around base"))
            return new Intent("independent","help out: cook raw food, upgrade gear, craft torches, and store surplus");
        // Route complex structures with all original punctuation, measurements and clauses intact.
        if (extractBuildTarget(words)!=null || words.matches("^(?:construct|erect|design|build) .+")
                && !words.matches("^build (?:me |us )?(?:a |an )?(?:[a-z]+ )?(?:furnace|table|pickaxe|axe|shovel|sword|chest|shield|torch|torches|sticks|planks|boat|bed|bucket|helmet|boots|leggings|chestplate|crafting table)$"))
            return new Intent("build",input.strip());
        if (isCompoundGoal(words)) return new Intent("independent",words);
        String action=switch(words) {
            case "play on your own","play independently","free play","play your own game","do your own thing","do your thing","do what you want","go independent","work independently" -> "independent";
            case "resume your goal","continue your goal" -> "resume";
            case "finish the delivery","resume delivery","resume the delivery","finish the order","continue the delivery",
                 "finish what i asked","finish what i asked for","bring me the rest","get me the rest" -> "resumeDelivery";
            case "cancel delivery","cancel the delivery","forget the delivery","cancel the order" -> "cancelDelivery";
            case "what is your goal","what's your goal","what are you planning","what is your plan" -> "mind";
            case "forget your goal" -> "forgetgoal";
            case "recap","give me a recap","what happened","what happened last time",
                "what did we do last time","what did we do","catch me up","show me your diary" -> "recap";
            case "stop","stop now","cancel","cancel that","never mind","nevermind","stop everything" -> "stop";
            case "follow","follow me","come back","come here","come with me","let's go","stick with me" -> "follow";
            case "wait","stay","stay here","wait here","hold on","stay put","stop following me" -> "wait";
            case "status","what are you doing","how's it going" -> "status";
            case "where are you","where are you now" -> "locate";
            case "what do you have","what are you carrying","show me your bag","what's in your bag" -> "bag";
            case "give me everything","hand it over","give me your supplies","give me the supplies" -> "give";
            case "store","deposit","store extras","store surplus","store loot","deposit loot","deposit extras","deposit surplus",
                "put extras in chest","put loot in chest","put items in chest","put stuff away","empty your bag","store items" -> "store";
            case "tp","tp here","tp to me","tp kai","tp kai here","tp kai to me",
                "teleport","teleport here","teleport to me","teleport kai","teleport kai here","teleport kai to me",
                "come to me","summon","summon kai","summon kai here","bring kai","bring kai here","warp here","warp to me" -> "teleport";
            case "explore","find a forest","find a tree","look for trees" -> "explore";
            case "where are the trees","where did you find wood" -> "forest";
            case "remember this as home","this is home","set home here" -> "sethome";
            case "where is home","where's home" -> "home";
            case "stop guiding me","hide the compass" -> "compassoff";
            case "scan","survey","scan area","scan the area","scan chunks","survey area","survey the area","what is around","what's around","what blocks are nearby","what blocks are around" -> "scan";
            case "help","what can you do" -> "help";
            default -> null;
        };
        if (action!=null) return new Intent(action,"");
        if (words.equals("remember our conversation")) return new Intent("memory","on");
        if (words.equals("forget our conversation")) return new Intent("memory","off");
        if (words.matches("(guide me |show me the way |take me )(back )?home")) return new Intent("guide","home");
        if (words.equals("guide me to you")) return new Intent("guide","kai");
        for (String prefix:new String[]{"mark this as ","remember this as ","guide me to ","show me the way to "}) {
            if (!words.startsWith(prefix)) continue;
            var name=Atlas.place(words.substring(prefix.length()));
            if (Atlas.valid(name)) return new Intent(prefix.startsWith("mark") || prefix.startsWith("remember")?"mark":"guide",name);
        }
        if (words.startsWith("this is ") || words.startsWith("remember this place as ")) {
            String name=Atlas.place(words.replaceFirst("^(?:this is |remember this place as )",""));
            if (Atlas.valid(name) && (words.startsWith("remember") || Set.of("smithy","farm","storage","mine").contains(name)))
                return new Intent("mark",name);
        }
        if (BaseTask.parse(words)!=null) return new Intent("errand",words);
        if (words.matches("(?:where is|where's) .+")) {
            String place=Atlas.place(words.replaceFirst("^(?:where is|where's) ",""));
            if (Set.of("smithy","farm","mine","storage").contains(place)) return new Intent("place",place);
        }
        String toolTarget=extractToolTarget(words);
        if (toolTarget!=null) return new Intent("tool",toolTarget);
        String findTarget=extractFindTarget(words);
        if (findTarget!=null) return new Intent("find",findTarget);
        return new Intent("ask",input);
    }

    private static boolean isCompoundGoal(String words) {
        if (words==null || words.isBlank()) return false;
        String actionVerbs="(?:mine|get|collect|gather|chop|cut|dig|craft|make|smelt|cook|build|construct|create|design|store|deposit|upgrade|gear|prepare|prep|find|scan|explore|light)";
        return words.matches("^"+actionVerbs+"\\b.+\\s+(?:and then|then|and)\\s+(?:also\\s+)?"+actionVerbs+"\\b.*$");
    }

    private static String extractBuildTarget(String words) {
        if (words==null || words.isBlank()) return null;
        if (words.matches("^(?:not |don't |dont |never |stop ).*")) return null;
        var m=Pattern.compile("^(?:build|make|construct|create|design|set up)(?:\\s+(?:me|us|our|the|a|an))*\\s+(?:[a-z0-9_-]+\\s+){0,5}?(base|house|home|cabin|lodge|cottage|castle|fort|fortress|keep|stronghold|bastion|bunker|tower|watchtower|outpost|lookout|mansion|villa|pagoda|temple|shrine|citadel|palace|spire|dome|observatory|fountain|gazebo|pavilion|sanctuary|greenhouse|forge|smithy|library|armory|stables|barn|hall|workshop|farmhouse|treehouse|courtyard)(?:\\b.*)?$").matcher(words);
        return m.matches() ? words : null;
    }

    private static String extractToolTarget(String words) {
        for (String prefix:new String[]{
                "what tool mines ","which tool mines ","what tool breaks ","which tool breaks ",
                "what tool do i need for ","what tool do we need for ","what tool for ","which tool for ",
                "what do i need to mine ","how do i mine ","what mines "}) {
            if (!words.startsWith(prefix)) continue;
            String rest=words.substring(prefix.length()).strip()
                .replaceFirst("^(?:some|any|the|a|an)\\s+","");
            if (!rest.isEmpty()) return rest;
        }
        return null;
    }

    private static String extractFindTarget(String words) {
        for (String prefix:new String[]{
                "find me ","find ","where is ","where's ","where are ","search for ","look for ","scan for ","locate "}) {
            if (!words.startsWith(prefix)) continue;
            String rest=words.substring(prefix.length()).strip();
            rest=rest.replaceFirst("^(?:some|any|nearest|closest|nearby|the|a|an)\\s+","");
            rest=rest.replaceFirst("\\s+(?:for me|for us|nearby|around here|around|near me|in these chunks|in the chunks)$","");
            if (rest.isEmpty() || rest.matches("(?:out|what|why|how|when|if|whether|we|you|our|there)\\b.*")
                    || Set.of("you","me","it","them","something","anything").contains(rest)) {
                return null;
            }
            return rest;
        }
        return null;
    }
}


