package companion;

import java.util.*;
import java.util.regex.Pattern;

/** A model can propose one supported skill, never executable chat or a command string. */
final class Understanding {
    record Result(Speech.Intent intent, Order order, String reply) {}
    static Result answer(String text) { return new Result(null,null,text); }
    static Result route(String action,String value) { return new Result(new Speech.Intent(action,value),null,null); }
    static Result task(Order order) {
        return order==null?answer("Which Minecraft item or block did you mean?"):new Result(null,order,null);
    }
    private static final Pattern CAUTION=Pattern.compile(
        "(?:^|\\s)(?:pretend|imagine|hypothetically|unless|what if|what would|what happens|if we|if i|if you|how (?:can|could|do|would|should) (?:i|we|you)|should (?:i|we)|is it worth|tell me how|explain|do not|never|don'?t (?!have\\b)|not to|instead of|without)\\b");
    static boolean cautious(String prompt) {
        String text=prompt.toLowerCase(Locale.ROOT).replace('’','\'').replaceAll("[^a-z0-9' ]"," ").replaceAll(" +"," ").strip();
        return CAUTION.matcher(text).find() || text.startsWith("if ") || text.startsWith("why ");
    }

    static Result interpret(String input,Nim.Decision d) {
        String target=d.target()==null?"":d.target().strip().toLowerCase(Locale.ROOT);
        String place=Atlas.place(target);
        int n=d.amount();
        if (d.action()==Nim.Action.KEEP || d.action()==Nim.Action.CLARIFY)
            return answer(Order.promisesAction(d.reply())?"What would you like me to do next?":d.reply());
        boolean readOnly=switch(d.action()) {
            case STATUS, BAG, RECAP, MIND, HOME, PLACE, TOOL, CHECKLIST -> true;
            default -> false;
        };
        if (!readOnly && (!Order.allowNimDecision(input,d) || cautious(input)))
            return answer("I haven't changed anything. Did you want advice or a task?");
        if (switch(d.action()) {
            case MINE, CRAFT, WOOD, STICKS, TABLE, PLANKS, CHEST, DEPOSIT -> true;
            default -> false;
        }) {
            var counts=Pattern.compile("\\b\\d+\\b").matcher(input);
            if (counts.find()) {
                int typed;
                try { typed=Integer.parseInt(counts.group()); }
                catch (NumberFormatException overflow) { typed=-1; }
                if (typed<1 || typed>64 || (n!=typed && !counts.find()))
                    return answer("How many should I get, from 1 to 64?");
            }
        }
        if (n<0 || n>64) return answer("How many should I get, from 1 to 64?");
        return switch(d.action()) {
            case CRAFT, MINE, WOOD, TABLE, PLANKS, STICKS, CHEST -> task(Order.fromNim(d));
            case FIND, TOOL -> target.isEmpty()?answer("Which block should I check?"):
                route(d.action().name().toLowerCase(Locale.ROOT),target.replace('_',' '));
            case VISIT, HARVEST, PLACE, GUIDE, MARK -> {
                if (!Atlas.valid(place)) yield answer("Which place do you mean?");
                yield switch(d.action()) {
                    case VISIT -> route("errand","go to "+place);
                    case HARVEST -> route("errand","harvest crops at "+place);
                    default -> route(d.action().name().toLowerCase(Locale.ROOT),place);
                };
            }
            case DEPOSIT -> {
                if (target.isEmpty() || BaseTask.resolve(target)==null) yield answer("Which item should I put away?");
                if (d.destination()==null || !Atlas.valid(d.destination())) yield answer("Where should I put the "+target.replace('_',' ')+"?");
                yield route("errand","put "+(n==0?"":n+" ")+target+" in "+d.destination());
            }
            case CHECKLIST -> route("checklist","checklist");
            case NEED, PROGRESS, DONE -> {
                if (target.isBlank() || target.contains(" and ")) yield answer("Which single item should I update?");
                if (d.action()!=Nim.Action.DONE && n==0) yield answer("How many "+target+" should I record?");
                String prefix=switch(d.action()) {
                    case NEED -> "we still need "+n+" ";
                    case PROGRESS -> "we got "+n+" ";
                    default -> "check off ";
                };
                yield route("checklist",prefix+target.replace('_',' '));
            }
            case BUILD -> route("build",input.strip());
            case INDEPENDENT -> target.isEmpty()?answer("What should I work on?"):route("independent",target);
            case GIVE, STORE -> target.isEmpty()?route(d.action().name().toLowerCase(Locale.ROOT),""):
                answer("Do you want me to store a specific item at a landmark or share my general supplies?");
            case FOLLOW, WAIT, STOP, AUTO, SETHOME, HOME, BAG, STATUS, RECAP, MIND, RESUME, SCOUT, SCAN ->
                route(d.action().name().toLowerCase(Locale.ROOT),"");
            case KEEP, CLARIFY -> throw new IllegalStateException();
        };
    }

    // Keep network failure useful for familiar requests. Never infer a task from the assistant's prose.
    static Result local(String input) {
        if (cautious(input)) return null;
        var order=Order.parse(input);
        if (order!=null) return task(order);
        return null;
    }
}
