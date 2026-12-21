package companion;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

// Server-thread state. A saved goal never grants permission to make network calls.
final class Mind {
    static final int BUDGET=8;
    static final int MAX_GOAL_STEPS=32;
    static final String INSTRUCTIONS="""
        You are Kai, an autonomous tool-using Minecraft agent (Observe -> Choose Tool -> Verify Outcome -> Adapt -> Finish).
        Reason over observations, bag inventory, gear, health, nearby survey ores, past tool outcomes, and the player's broad goal/direction.
        Work step-by-step until EVERY part of the user's request or useful survival preparation is verified complete, then choose END.
        Select one exact key from availableSkills:
        - BUILD_CUSTOM: design and build any freeform 3D structure (fountain, bridge, statue, shrine, gazebo, pagoda, observatory, custom base) described concisely in your "goal" field.
        - CRAFT_GOAL: craft or smelt ANY specific item/station described in your "goal" (e.g. "craft 1 enchanting_table", "craft 1 anvil", "craft 4 glass_pane").
        - MINE_GOAL: mine/gather up to 16 chunks (including underground staircasing/branch-mining) for ANY block/ore described in your "goal" (e.g. "mine 6 diamond ore", "mine 16 stone").
        - FIND_BLOCK: scan 16 chunks for a block named in your "goal" and set compass to nearest vein.
        - Or use fast kit skills (UPGRADE_GEAR, COOK_FOOD, STOCK_TORCHES, STORE_EXTRAS, BUILD_BASE, WALK_*, SCOUT, PICKUP, REGROUP).
        After a failure, diagnose why from recentResults and adapt (gather prerequisites, walk to unexplored ground, pick a craftable dependency, or refine target).
        Never invent outcomes or repeat failed steps unchanged. Return ONLY valid JSON with two strings:
        {"goal":"concise actionable objective or item/block/build target (<=100 chars)","skill":"exact offered key"}.
        """;
    record Plan(String goal,String skill) {}
    record Entry(String goal,String skill,boolean success,String evidence) {}
    record Save(String direction,String goal,List<Entry> history,String unfinished) {}
    private static final Gson GSON=new Gson();
    final Path file;
    final ArrayDeque<Entry> history=new ArrayDeque<>();
    String direction="", goal="", running="";
    boolean active, waiting, continuous;
    String decisionSource="",question="";
    int remaining, next, generation, stepsTaken;

    void extendForProgress() {
        if (active && stepsTaken < MAX_GOAL_STEPS && remaining <= 1) remaining = 2;
    }

    Mind(Path root) throws IOException {this(root,"kai-goal.json");}
    Mind(Path root,String name) throws IOException {
        file=root.resolve(name);
        if (!Files.exists(file)) return;
        try {
            var saved=GSON.fromJson(Files.readString(file),Save.class);
            direction=Objects.requireNonNull(saved.direction());
            goal=Objects.requireNonNull(saved.goal());
            for (var item:saved.history()) append(Objects.requireNonNull(item));
            if (!saved.unfinished().isEmpty()) {
                append(new Entry(goal,saved.unfinished(),false,"World closed before verification. Reassess."));
                save();
            }
        } catch(RuntimeException e) { throw new IOException("Invalid Kai goal snapshot",e); }
    }
    private void append(Entry e) {
        if(history.size()>=6) history.removeFirst();
        history.addLast(e);
    }
    private void save() throws IOException {
        Path tmp=Files.createTempFile(file.getParent(),"kai-goal-",".tmp");
        try {
            Files.writeString(tmp,GSON.toJson(new Save(direction,goal,List.copyOf(history),running)));
            // Indexers can hold a transient Windows sharing lock on the previous snapshot.
            for (int retry=0;;retry++) {
                try {
                    try { Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE); }
                    catch(AtomicMoveNotSupportedException ex) { Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING); }
                    break;
                } catch (AccessDeniedException ex) {
                    if (retry>=3) throw ex;
                    java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L << retry);
                }
            }
        } finally { Files.deleteIfExists(tmp); }
    }
    void start(String focus,int now) throws IOException {
        if(active) throw new IllegalStateException();
        if (!focus.isBlank() && !(DecisionLoop.FREE.equals(focus) && focus.equals(direction))) {
            direction=focus; goal=""; history.clear();
        }
        decisionSource=question="";
        next=now; remaining=BUDGET; stepsTaken=0; generation++; waiting=false;
        save();
        active=true;
    }
    void pause(String why) throws IOException {
        active=false; waiting=false; generation++;
        if (!running.isEmpty()) { append(new Entry(goal,running,false,why)); running=""; }
        save();
    }
    void clear() throws IOException {
        active=false; waiting=false; stepsTaken=0; generation++;
        history.clear(); running=goal=direction="";
        Files.deleteIfExists(file);
    }
    boolean ready(int now) { return active && !waiting && running.isEmpty() && remaining>0 && now>=next; }
    int issue(int now) {
        if (!ready(now)) throw new IllegalStateException();
        waiting=true;
        if(!continuous) remaining--;
        stepsTaken++;
        next=now+(continuous?1200:400);
        return ++generation;
    }
    boolean current(int token) { return active && waiting && generation==token; }
    void accept(int token,Plan choice) throws IOException {
        if(!current(token)) throw new IllegalStateException();
        waiting=false; goal=choice.goal(); running=choice.skill();
        save();
    }
    void result(boolean ok,String evidence,int now) throws IOException {
        if (running.isEmpty()) throw new IllegalStateException();
        append(new Entry(goal,running,ok,evidence));
        if ((!continuous && remaining==0) || running.equals("END")) active=false;
        running=""; next=Math.max(next,now+40);
        save();
    }
    void excludeFailed(Map<String,String> offered) {
        var last=history.peekLast();
        if (last!=null && !last.success()) offered.remove(last.skill());
    }
    String context(String observation,Map<String,String> options) {
        return GSON.toJson(Map.of("playerDirection",direction,"currentGoal",goal,"recentResults",List.copyOf(history),
            "observations",observation,"availableSkills",options,"decisionsIncludingThis",continuous?"ongoing":remaining));
    }
    String status() {
        String message=goal.isBlank()?"No goal chosen yet.":"Goal: "+goal+".";
        if (!active) return message+" Paused.";
        if(continuous && running.isEmpty() && !waiting) {
            var last=history.peekLast();
            return (direction.equals(DecisionLoop.FREE)?"Free play":"Player goal: "+direction)
                +" | "+(last==null?"Planning next step":(last.success()?"Last result: ":"Last setback: ")+last.evidence());
        }
        if(continuous) return (direction.equals(DecisionLoop.FREE)?"Free play":"Player goal: "+direction)
            +" | "+(waiting?"Thinking":running.isEmpty()?"Reviewing results":running)
            +(waiting || goal.isBlank()?"":" | "+goal)+(decisionSource.isBlank()?"":" | "+decisionSource);
        return message+" "+(running.isEmpty()?(waiting?"Thinking":"Reviewing results"):running)+" | "+remaining+" calls left.";
    }
    static Plan decode(String raw,Set<String> allowed) {
        var obj=JsonParser.parseString(raw).getAsJsonObject();
        if (!obj.keySet().equals(Set.of("goal","skill"))) throw new IllegalArgumentException();
        for (String key:obj.keySet()) if (!obj.get(key).isJsonPrimitive() ||
            !obj.getAsJsonPrimitive(key).isString()) throw new IllegalArgumentException();
        String goal=obj.get("goal").getAsString().strip(), skill=obj.get("skill").getAsString();
        if (!allowed.contains(skill) || goal.length()>100 || goal.isEmpty() || goal.startsWith("/")
            || goal.chars().anyMatch(c->Character.isISOControl(c) || c==167)) throw new IllegalArgumentException();
        return new Plan(goal,skill);
    }
}


