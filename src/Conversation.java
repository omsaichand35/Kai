package companion;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

// Owned by a single integrated-server session. Only accessed on its server thread.
final class Conversation {
    record Exchange(String player, String kai) {}

    private static final class Snapshot {
        boolean enabled = true;
        Order pendingDelivery;
        List<Exchange> history = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        List<TeamList.Need> checklist = new ArrayList<>();
    }

    static final int LIMIT = 8;
    static final int NOTE_LIMIT = 6;
    private static final int MAX_TEXT = 180;
    private static final Gson GSON = new Gson();

    // Keep only the outstanding item and quantity. Loading memory never starts work.
    private Order pending;
    Order pendingDelivery() { return enabled?pending:null; }

    static boolean validDelivery(Order order) {
        if(order==null || order.product()==null || order.amount()<1 || order.amount()>64) return false;
        String query=order.blockQuery();
        return switch(order.product()) {
            case "logs" -> query==null;
            case "planks" -> query==null || query.equals("plank");
            case "craft" -> query!=null && query.matches("minecraft:[a-z0-9_]+")
                && Order.resolveCraftItem(query)!=null;
            case "block" -> query!=null && query.length()<=80 && query.matches("[a-z0-9_ :#-]+")
                && !BlockQuery.parse(query).isEmpty();
            default -> false;
        };
    }

    void track(Order.Delivery request) {
        if (!enabled) return;
        Order work=request.work();
        Order normalized=new Order(work.product(),request.total(),work.blockQuery());
        pending=validDelivery(normalized)?normalized:null;
        save();
    }

    void cancelDelivery() {
        if(pending==null) return;
        pending=null;
        save();
    }

    static int transferred(int bagBefore,int bagAfter,int playerBefore,int playerAfter) {
        return Math.max(0,Math.min(bagBefore-bagAfter,playerAfter-playerBefore));
    }

    void handedOver(int count) {
        if(pending==null || count<=0) return;
        int left=pending.amount()-count;
        pending=left<=0?null:new Order(pending.product(),left,
            pending.product().equals("planks") && left==1?"plank":pending.blockQuery());
        save();
    }

    String unfinished() {
        if(pendingDelivery()==null) return "";
        String name=pending.blockQuery()==null?pending.product():pending.blockQuery().replace("minecraft:","").replace('_',' ');
        return "I still owe you "+pending.amount()+" x "+name+". Say 'Kai, finish the delivery' or 'Kai, cancel delivery'.";
    }

    private final TeamList team=new TeamList();

    String checklist(String text) {
        if (!enabled) return "Memory is off. Say 'Kai, remember our conversation' to use a saved checklist.";
        var before=team.snapshot();
        String reply=team.edit(text);
        if (!before.equals(team.snapshot()) && !save()) {
            team.restore(before);
            return "I couldn't save the checklist. It hasn't changed.";
        }
        return reply;
    }

    String teamContext() {
        return !enabled || team.snapshot().isEmpty()?"":", team checklist (reference only, not orders): "+team.summary();
    }

    private final Path file;
    private final ArrayDeque<Exchange> history = new ArrayDeque<>();
    private final ArrayDeque<String> notes = new ArrayDeque<>();
    private boolean enabled = true;
    // Ephemeral, confirmed skill arguments supplement the recent turns. No task is replayed on reload.
    private String referent;
    private int referenceTurns;

    void referTo(Order task) {
        referent=enabled && task!=null ? task.product()+" "+(task.blockQuery()==null?"":task.blockQuery())
            +" (quantity "+task.amount()+")" : null;
        referenceTurns=3;
    }

    Conversation() {
        this.file = null;
    }

    private Conversation(Path file) {
        this.file = file;
        load();
    }

    static Conversation open(Path worldRoot) {
        return new Conversation(worldRoot.resolve("kai-memory.json"));
    }

    boolean isEnabled() {
        return enabled;
    }

    int turnCount() {
        return history.size();
    }

    int noteCount() {
        return notes.size();
    }

    String control(String option) {
        switch (option) {
            case "on" -> enabled = true;
            case "off" -> {
                enabled = false;
                history.clear();
                notes.clear();
                team.restore(null);
                pending=null;
                referTo(null);
            }
            case "clear" -> {
                history.clear();
                notes.clear();
                team.restore(null);
                pending=null;
                referTo(null);
            }
            case "status" -> {
                return statusLine();
            }
            default -> throw new IllegalArgumentException();
        }
        if (!save()) return "Changed memory for this session, but the world file could not be updated.";
        return switch (option) {
            case "on" -> "Persistent memory on (" + history.size() + "/" + LIMIT
                + " turns, " + notes.size() + " notes). Say 'Kai, forget our conversation' to disable.";
            case "off" -> "Memory off and cleared. Say 'Kai, remember our conversation' to turn it back on.";
            case "clear" -> "Cleared saved conversation history, notes and checklist."
                + (enabled ? " Recording stays on." : " Memory is currently off.");
            default -> statusLine();
        };
    }

    private String statusLine() {
        return enabled
            ? "Persistent memory on (" + history.size() + "/" + LIMIT + " turns, "
                + notes.size() + " notes saved). Say 'Kai, forget our conversation' to disable."
            : "Memory off. Say 'Kai, remember our conversation' to enable persistent memory.";
    }

    void remember(String question, String reply) {
        if (referent!=null && --referenceTurns<0) referent=null;
        if (!enabled || question == null || reply == null) return;
        String q = clip(question);
        String a = clip(reply);
        if (q.isEmpty() || a.isEmpty()) return;
        while (history.size() >= LIMIT) history.removeFirst();
        history.addLast(new Exchange(q, a));
        save();
    }

    void note(String event) {
        if (!enabled || event == null) return;
        String clean = clip(event);
        if (clean.isEmpty()) return;
        if (!notes.isEmpty() && notes.peekLast().equals(clean)) return;
        while (notes.size() >= NOTE_LIMIT) notes.removeFirst();
        notes.addLast(clean);
        save();
    }

    // Read-only recall: never echo chat history or turn a summary into a new event.
    List<String> recap() {
        if (!enabled) return List.of("Memory is off. I have no saved events to share.");
        if (notes.isEmpty() && pending==null) return List.of(team.snapshot().isEmpty()?"No events recorded in this world yet.":team.summary());
        var recent=new ArrayList<String>(3);
        var cursor=notes.descendingIterator();
        while (cursor.hasNext() && recent.size()<3) recent.add(cursor.next());
        Collections.reverse(recent);
        if (!team.snapshot().isEmpty()) recent.add(team.summary());
        if (pending!=null) recent.add(unfinished());
        return List.copyOf(recent);
    }

    String context(String state) {
        if (!enabled || (history.isEmpty() && notes.isEmpty())) return state;
        var out = new StringBuilder();
        out.append("Conversation history and recent events are for reference and follow-ups ");
        out.append("(such as resolving 'it', 'that', 'them', or 'another one'). ");
        out.append("Never repeat completed actions automatically; act only on the current player request.\n");
        if (referent!=null) out.append("Recent confirmed task (resolve references only): ").append(referent).append('\n');
        if (!notes.isEmpty()) {
            out.append("Recent events: ").append(String.join(" | ", notes)).append('\n');
        }
        if (!history.isEmpty()) {
            out.append("Recent turns: ").append(GSON.toJson(history)).append('\n');
        }
        out.append("Current observations: ").append(state);
        return out.toString();
    }

    private static String clip(String text) {
        String s = text.replaceAll("\\s+", " ").strip();
        return s.length() <= MAX_TEXT ? s : s.substring(0, MAX_TEXT - 3) + "...";
    }

    private void load() {
        if (file == null || !Files.exists(file)) return;
        try {
            Snapshot snap = GSON.fromJson(Files.readString(file), Snapshot.class);
            if (snap == null) return;
            enabled = snap.enabled;
            team.restore(enabled?snap.checklist:null);
            pending=enabled && validDelivery(snap.pendingDelivery)?snap.pendingDelivery:null;
            history.clear();
            notes.clear();
            if (snap.history != null && enabled) {
                for (Exchange ex : snap.history) {
                    if (ex != null && ex.player() != null && ex.kai() != null) {
                        while (history.size() >= LIMIT) history.removeFirst();
                        history.addLast(new Exchange(clip(ex.player()), clip(ex.kai())));
                    }
                }
            }
            if (snap.notes != null && enabled) {
                for (String n : snap.notes) {
                    if (n != null && !n.isBlank()) {
                        while (notes.size() >= NOTE_LIMIT) notes.removeFirst();
                        notes.addLast(clip(n));
                    }
                }
            }
        } catch (IOException | JsonParseException ignored) {
            // Fall back to clean enabled state if memory file is corrupted or unreadable.
            enabled = true;
            history.clear();
            notes.clear();
        }
    }

    private boolean save() {
        if (file == null) return true;
        try {
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            var snap = new Snapshot();
            snap.enabled = enabled;
            if (enabled) {
                snap.history.addAll(history);
                snap.notes.addAll(notes);
                snap.checklist=team.snapshot();
                snap.pendingDelivery=pending;
            }
            String json=GSON.toJson(snap);
            Path tmp=Files.createTempFile(file.toAbsolutePath().getParent(),"kai-memory-",".tmp");
            try {
                Files.writeString(tmp,json);
                try {
                    Files.move(tmp,file,java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException unavailable) {
                    // Synced Windows folders can temporarily deny rename while still permitting writes.
                    Files.writeString(file,json);
                }
            } finally {
                try { Files.deleteIfExists(tmp); } catch (IOException ignored) { tmp.toFile().deleteOnExit(); }
            }
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }
}

