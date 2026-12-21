package companion;

import java.util.*;
import java.util.regex.Pattern;

/** Remaining quantities, separate from the rolling chat window. Repeating a need sets the balance. */
final class TeamList {
    record Need(String item,int remaining,String purpose) {
        String describe() { return remaining+" "+item+(purpose.isEmpty()?"":" for "+purpose); }
    }
    private static final Pattern ENTRY=Pattern.compile("(?:(\\d{1,5}|a|an|one) )?(?:more )?([a-z][a-z0-9 _'-]{0,39}?)(?: for ([a-z0-9][a-z0-9 _'-]{0,47}))?");
    private static final int LIMIT=24;
    private final Map<String,Need> needs=new LinkedHashMap<>();
    List<Need> snapshot() { return List.copyOf(needs.values()); }
    void restore(List<Need> entries) {
        needs.clear();
        if (entries==null) return;
        for (Need n:entries) {
            if (needs.size()==LIMIT) break;
            if (n!=null && n.item()!=null && n.purpose()!=null && n.remaining()>0 && n.remaining()<=9999
                    && n.item().matches("[a-z][a-z0-9 _'-]{0,39}") && n.purpose().length()<=48)
                needs.put(n.item(),n);
        }
    }
    static String key(String item) {
        return switch(item.strip()) {
            case "iron ingot","iron ingots" -> "iron";
            case "gold ingot","gold ingots" -> "gold";
            case "diamonds" -> "diamond";
            case "logs" -> "log";
            case "torches" -> "torch";
            case "enchantment table" -> "enchanting table";
            default -> item.strip();
        };
    }
    String summary() {
        if (needs.isEmpty()) return "Our team checklist is empty.";
        return "We still need "+String.join(", ",needs.values().stream().map(Need::describe).toList())+".";
    }
    static boolean recognizes(String text) {
        return text.matches("(?:what (?:else )?do we (?:still )?need|(?:show (?:me )?)?(?:(?:our|the) )?(?:team )?checklist|what's (?:left )?on our checklist)")
            || text.matches("(?:we still need|we need to get|add to (?:our |the )?(?:team )?checklist|we got|we collected|check off|remove from (?:our |the )?checklist) .+")
            || text.matches("we need .+ for .+")
            || text.matches("we need \\d+ more .+");
    }
    String edit(String text) {
        if (!recognizes(text)) return summary();
        if (text.startsWith("what") || text.startsWith("show") || text.endsWith("checklist") && !text.startsWith("we ")) return summary();
        boolean done=text.startsWith("check off ") || text.startsWith("remove ");
        boolean progress=text.startsWith("we got ") || text.startsWith("we collected ");
        String body=text.replaceFirst("^(?:we still need|we need to get|we need|add to (?:our |the )?(?:team )?checklist|we got|we collected|check off|remove from (?:our |the )?checklist) ","");
        var next=new LinkedHashMap<>(needs);
        for (String part:body.split(" and ",-1)) {
            var m=ENTRY.matcher(part.replaceFirst("^the ",""));
            if (!m.matches()) return "Try 'we still need 12 iron for armor and an enchanting table'.";
            int count=m.group(1)==null || !Character.isDigit(m.group(1).charAt(0))?1:Integer.parseInt(m.group(1));
            if (count<1 || count>9999) return "Use a quantity from 1 to 9999.";
            String key=key(m.group(2));
            Need old=next.get(key);
            if (done || progress) {
                if (old==null) return "I don't have "+key+" on our checklist.";
                if (done || old.remaining()<=count) next.remove(key);
                else next.put(key,new Need(key,old.remaining()-count,old.purpose()));
            } else {
                String purpose=m.group(3)!=null?m.group(3):old==null?"":old.purpose();
                next.put(key,new Need(key,count,purpose));
            }
        }
        if (next.size()>LIMIT) return "Our checklist has room for "+LIMIT+" items.";
        needs.clear();
        needs.putAll(next);
        return summary();
    }
}
