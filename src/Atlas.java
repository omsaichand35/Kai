package companion;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

final class Atlas {
    record Spot(String dimension,BlockPos pos) {
        static Spot parse(String value) {
            String[] parts=value.strip().split(" at ",2);
            if (parts.length!=2 || !parts[0].matches("[a-z0-9_./:-]+")) throw new IllegalArgumentException();
            String[] xyz=parts[1].split(", *");
            if (xyz.length!=3) throw new IllegalArgumentException();
            return new Spot(parts[0],new BlockPos(Integer.parseInt(xyz[0]),Integer.parseInt(xyz[1]),Integer.parseInt(xyz[2])));
        }
        String serialize() { return dimension+" at "+pos.toShortString(); }
        String guide(BlockPos here) {
            double x=(double)pos.getX()-here.getX(), z=(double)pos.getZ()-here.getZ();
            double y=(double)pos.getY()-here.getY();
            if (Math.hypot(x,z)<=2 && Math.abs(y)<=2) return "Arrived";
            int sector=Math.floorMod((int)Math.round(Math.atan2(x,-z)*4/Math.PI),8);
            String dir=List.of("N","NE","E","SE","S","SW","W","NW").get(sector);
            String flat=(x==0 && z==0)?"Here":dir+" "+Math.round(Math.hypot(x,z))+" blocks";
            return flat+(y==0?"":" | "+Math.round(Math.abs(y))+(y>0?" up":" down"));
        }
    }

    private Spot target;
    private int nextObserve;
    private int recentDig, digCount;
    private Spot mineCandidate;
    private static final List<String> ROLES=List.of("smithy","farm","storage","mine");

    static String place(String input) {
        String name=input.toLowerCase(Locale.ROOT).strip().replaceFirst("^(?:our |the |my )?","").replace(' ','_');
        return switch (name) {
            case "furnace_room","furnaces","forge" -> "smithy";
            case "crop_farm","fields" -> "farm";
            case "storage_room","storage_chests","chests","storage_chest" -> "storage";
            case "mine_shaft","mineshaft","active_mine","active_mine_shaft","mines" -> "mine";
            default -> name;
        };
    }

    // Automatic observations never replace an explicit landmark.
    void learn(Path root,String role,Spot spot) throws IOException {
        if (!ROLES.contains(role)) return;
        Path file=root.resolve("kai-auto-"+role+".txt");
        if (Files.exists(path(root,role))) return;
        if (Files.exists(file)) {
            if (!role.equals("mine")) return;
            Spot old=loadSpot(root,role);
            if (old!=null && old.dimension().equals(spot.dimension()) && old.pos().distSqr(spot.pos())<144) return;
        }
        Files.writeString(file,spot.serialize());
    }

    void dug(ServerPlayer p,int now) {
        if (p.level().canSeeSky(p.blockPosition())) return;
        var here=new Spot(p.level().dimension().identifier().toString(),p.blockPosition().immutable());
        if (now-recentDig>160 || mineCandidate==null || !mineCandidate.dimension().equals(here.dimension())
                || mineCandidate.pos().distSqr(here.pos())>144) digCount=0;
        mineCandidate=here;
        recentDig=now;
        digCount++;
    }

    boolean clearLearned(Path root) {
        mineCandidate=null;
        digCount=0;
        boolean cleared=true;
        for (String role:ROLES) {
            try { Files.deleteIfExists(root.resolve("kai-auto-"+role+".txt")); }
            catch (IOException error) { cleared=false; }
        }
        return cleared;
    }

    void observe(Path root,ServerPlayer p,int now) {
        if (now<nextObserve) return;
        nextObserve=now+100;
        try {
            if (mineCandidate!=null && digCount>=3 && now-recentDig<=160) {
                learn(root,"mine",mineCandidate);
                digCount=0;
            }
            Spot home=loadSpot(root,"home");
            var level=p.level();
            String dim=level.dimension().identifier().toString();
            var here=p.blockPosition();
            if (home==null || !home.dimension().equals(dim) || home.pos().distSqr(here)>64*64) return;
            var seen=new HashMap<String,BlockPos>();
            int crops=0;
            for (BlockPos pos:BlockPos.withinManhattan(here,4,2,4)) {
                if (!level.hasChunkAt(pos)) continue;
                var block=level.getBlockState(pos).getBlock();
                String role=null;
                if (block instanceof net.minecraft.world.level.block.AbstractFurnaceBlock) role="smithy";
                else if (block instanceof net.minecraft.world.level.block.CropBlock) { crops++; role="farm"; }
                else if (block instanceof net.minecraft.world.level.block.ChestBlock
                        || block==net.minecraft.world.level.block.Blocks.BARREL) role="storage";
                if (role!=null) seen.putIfAbsent(role,pos.immutable());
            }
            if (crops<3) seen.remove("farm");
            for (var e:seen.entrySet()) learn(root,e.getKey(),new Spot(dim,e.getValue()));
        } catch (IOException ignored) { /* Optional observations must never disable Kai. */ }
    }

    private String label;
    private int until;
    private int nextSave;
    private Spot cached;
    void stop() { target=null; }
    void point(int now,Spot spot,String name) {
        label=name;
        target=spot;
        until=now+2400;
    }
    void tick(int now,ServerPlayer p) {
        if (target==null) return;
        if (now>=until || !target.dimension.equals(p.level().dimension().identifier().toString())) {
            target=null;
            Kai.say(p,"Compass stopped.");
            return;
        }
        String line=target.guide(p.blockPosition());
        p.sendOverlayMessage(Component.literal(label+" | "+line));
        if (line.equals("Arrived")) target=null;
    }

    void record(Path root,int now,Spot spot) {
        boolean movedFar=cached==null || !cached.dimension().equals(spot.dimension())
            || cached.pos().distSqr(spot.pos())>=24*24;
        if (!movedFar && now<nextSave) return;
        nextSave=now+600;
        if (spot.equals(cached)) return;
        try {
            Files.writeString(root.resolve("kai-last.txt"),spot.serialize());
            cached=spot;
        } catch(IOException ignored) { /* Navigation must not prevent following. */ }
    }

    static boolean valid(String name) { return name.matches("[a-z0-9_-]{1,24}"); }
    private static Path path(Path root,String name) {
        if (!valid(name)) throw new IllegalArgumentException();
        return switch(name) {
            case "home" -> root.resolve("kai-home.txt");
            case "kai" -> root.resolve("kai-last.txt");
            default -> root.resolve("kai-mark-"+name+".txt");
        };
    }
    String command(Path root,int now,Spot here,String action,String input,Spot last) {
        String name=place(input);
        if (action.equals("sethome") || action.equals("home")) name="home";
        if (action.equals("locate")) name="kai";
        try {
            if (action.equals("marks")) {
                try (var stream=Files.list(root)) {
                    var list=stream.map(f->f.getFileName().toString())
                        .filter(n->n.matches("kai-mark-[a-z0-9_-]{1,24}\\.txt"))
                        .map(n->n.substring(9,n.length()-4)).sorted().toList();
                    var all=new TreeSet<>(list);
                    for (String role:ROLES) if (loadSpot(root,role)!=null) all.add(role);
                    return "Guide targets: home, kai"+(all.isEmpty()?"":", "+String.join(", ",all));
                }
            }
            if (!valid(name)) return "Use a 1-24 character name with letters, numbers, dash or underscore.";
            Path file=path(root,name);
            if (action.equals("mark") || action.equals("sethome")) {
                if (name.equals("kai")) return "The name kai tracks my last position.";
                Files.writeString(file,here.serialize());
                return "Saved "+name+" at "+here.pos.toShortString()+". Say 'Kai, guide me to "+name+"'.";
            }
            Spot dest=last!=null && name.equals("kai")?last:
                loadSpot(root,name);
            if (dest==null) return "No saved position for "+name+".";
            if (action.equals("guide")) {
                if (!here.dimension.equals(dest.dimension)) return "Different dimension. "+dest.serialize();
                label=name;
                target=dest;
                until=now+2400;
                return "Compass to "+name+" for two minutes. Say 'Kai, hide the compass' to cancel.";
            }
            return name+" (last saved): "+dest.serialize();
        } catch(IOException | IllegalArgumentException e) {
            return "I couldn't read or save that landmark.";
        }
    }

    Spot loadSpot(Path root, String name) {
        if (root == null || name == null || !valid(name)) return null;
        try {
            Path file = path(root, name);
            if (!Files.exists(file) && ROLES.contains(name)) file=root.resolve("kai-auto-"+name+".txt");
            return Files.exists(file) ? Spot.parse(Files.readString(file)) : null;
        } catch (IOException | IllegalArgumentException ignored) {
            return null;
        }
    }

    String summary(Path root, Spot here) {
        if (root == null) return "none";
        var parts = new ArrayList<String>();
        try {
            for (String role:ROLES) {
                Spot spot=loadSpot(root,role);
                if (spot!=null) parts.add(role+" ("+(spot.dimension().equals(here.dimension())?spot.guide(here.pos()):spot.dimension())+")");
            }
            Path home = path(root, "home");
            if (Files.exists(home)) {
                Spot s = Spot.parse(Files.readString(home));
                String rel = s.dimension().equals(here.dimension()) ? s.guide(here.pos()) : s.dimension();
                parts.add("home (" + rel + ")");
            }
            try (var stream = Files.list(root)) {
                var marks = stream.map(f -> f.getFileName().toString())
                    .filter(n -> n.matches("kai-mark-[a-z0-9_-]{1,24}\\.txt"))
                    .filter(n->!ROLES.contains(n.substring(9,n.length()-4)))
                    .sorted().limit(5).toList();
                for (String fileName : marks) {
                    String name = fileName.substring(9, fileName.length() - 4);
                    Spot s = Spot.parse(Files.readString(root.resolve(fileName)));
                    String rel = s.dimension().equals(here.dimension()) ? s.guide(here.pos()) : s.dimension();
                    parts.add(name + " (" + rel + ")");
                }
            }
        } catch (IOException | IllegalArgumentException ignored) { /* Non-fatal observation lookup. */ }
        return parts.isEmpty() ? "none" : String.join(", ", parts);
    }
}

