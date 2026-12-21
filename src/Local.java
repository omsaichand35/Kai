package companion;

import java.util.Locale;

// Only exact, non-destructive phrases are actionable on an offline fallback.
final class Local {
    static Nim.Decision respond(String prompt) {
        String words=prompt.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]"," ")
            .strip().replaceAll(" +"," ").replaceFirst("^(please |can you |could you )","")
            .replaceFirst(" please$","");
        return switch(words) {
            case "follow","follow me","come","come here","come with me" ->
                new Nim.Decision(Nim.Action.FOLLOW,"On my way!");
            case "wait","stay","wait here","stay here" ->
                new Nim.Decision(Nim.Action.WAIT,"I'll wait here.");
            case "scout","find a tree","find some wood","find wood","look for logs","find a nearby log" ->
                new Nim.Decision(Nim.Action.SCOUT,"Looking around.");
            case "hi","hello","hey","hello kai","hey kai","hi kai","how are you" ->
                new Nim.Decision(Nim.Action.KEEP,"Hey! I'm here. Let's find some wood or explore together.");
            default -> {
                String depth=Geology.answerDepthQuestion(prompt);
                yield new Nim.Decision(Nim.Action.KEEP, depth!=null ? depth
                    : "Offline right now. Try 'follow me', 'get me 10 iron ore', 'make an iron pickaxe', 'find diamond' or 'scan'.");
            }
        };
    }
}
