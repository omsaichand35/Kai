package companion;

import com.google.gson.*;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.*;

/** Fully expanded local y,z,x array. Null is untouched space. Cuts only affect this array. */
final class VoxelPlan {
    static final class Invalid extends IllegalArgumentException {
        final String partial;
        Invalid(String msg){this(msg,null);}
        Invalid(String msg,String partial){super(msg);this.partial=partial;}
    }
    private record Cell(BlockState state,String part) {}
    private record LocalStep(int x,int y,int z,BlockState state,Builder.MultiKind multi,int dx,int dz,String part) {}
    private static final Set<String> KNOWN_SHAPES=Set.of(
        "box","fill","cube","cuboid","rect","solid",
        "hollow","hollow_box","hollow_cube",
        "walls","wall",
        "oval","ellipsoid","sphere",
        "shell",
        "cylinder","cyl",
        "ring","tube",
        "cone","line","pyramid"
    );
    static boolean isKnownShape(String raw) {
        return raw!=null && KNOWN_SHAPES.contains(raw.strip().toLowerCase(Locale.ROOT));
    }
    final Architect.Brief brief;
    private final Cell[][][] cells;
    private final List<LocalStep> localSteps=new ArrayList<>();
    private final Map<Block,Integer> materials=new LinkedHashMap<>();
    private final Map<String,Integer> coverage=new LinkedHashMap<>();
    private int ops,work,count;
    private VoxelPlan(Architect.Brief b) {
        brief=b;
        cells=new Cell[b.height()][b.depth()][b.width()];
    }
    private static boolean isPassable(Cell c) {
        if(c==null || c.state.isAir()) return true;
        Block b=c.state.getBlock();
        return b instanceof DoorBlock || b instanceof CarpetBlock || b instanceof TorchBlock
            || b instanceof FlowerPotBlock || b instanceof FenceGateBlock;
    }

    String checkEnterableInterior(String prompt) {
        if(prompt==null || prompt.isBlank()) return null;
        String low=prompt.toLowerCase(Locale.ROOT);
        if(low.contains("solid ")) return null;
        if(!low.matches(".*\\b(?:house|home|starter|stater|cabin|cottage|villa|mansion|castle|fortress|keep|bastion|bunker|barn|farmhouse|tower|watchtower|pagoda|temple|shrine|library|forge|smithy|armory|workshop|hall|greenhouse|treehouse|base|room)\\b.*"))
            return null;
        int w=brief.width(), h=brief.height(), d=brief.depth();
        if(w<5 || d<5 || h<4) return null;
        int volume=w*h*d;
        int standable=0;
        for(int y=1;y<=h-2;y++) for(int z=1;z<=d-2;z++) for(int x=1;x<=w-2;x++) {
            if(isPassable(cells[y][z][x]) && isPassable(cells[y+1][z][x])) standable++;
        }
        int minStandable=Math.max(4,((w-2)*(d-2))/8);
        if(standable<minStandable || (volume>=250 && count>volume*0.72)) {
            return "Structure is solid ("+count+"/"+volume+" cells filled, "+standable+" open standing spots). "
                +"Use 'walls' or 'hollow' (NOT 'box') for walls/rooms, put roof strictly above the wall cavity, cut a doorway, and place interior furniture inside.";
        }
        return null;
    }

    int count(){return count;}
    Map<Block,Integer> materials(){return Collections.unmodifiableMap(materials);}
    Map<String,Integer> coverage(){return Collections.unmodifiableMap(coverage);}
    BlockState at(int x,int y,int z) {
        var c=cells[y][z][x];
        return c==null?Blocks.AIR.defaultBlockState():c.state;
    }

    static VoxelPlan compile(Architect.Brief b,String json) {
        return compile(b,json,"");
    }
    static VoxelPlan compile(Architect.Brief b,String json,String prompt) {
        var out=new VoxelPlan(b);
        var root=JsonParser.parseString(json).getAsJsonObject();
        var required=new LinkedHashSet<String>();
        for (var p:b.parts()) required.add(p.id());
        if (!required.equals(root.keySet())) {
            var missing=new LinkedHashSet<>(required);
            missing.removeAll(root.keySet());
            var extra=new LinkedHashSet<>(root.keySet());
            extra.removeAll(required);
            String msg=!missing.isEmpty() ? "Missing parts "+missing : "";
            if(!extra.isEmpty()) msg=(msg.isEmpty()?"":msg+", ")+"unexpected parts "+extra;
            throw new Invalid(msg.isEmpty()?"Include exactly these parts "+required:msg);
        }
        var errors=new LinkedHashSet<String>();
        for (var entry:root.entrySet()) {
            String part=entry.getKey();
            if (!entry.getValue().isJsonArray()) {
                errors.add(part+" must be an array of operations");
                continue;
            }
            var group=entry.getValue().getAsJsonArray();
            if (group.isEmpty()) throw new Invalid("Missing geometry for "+part);
            for (var raw:group) {
                try { out.draw(part,raw.getAsJsonArray(),prompt.toLowerCase(Locale.ROOT)); }
                catch (Invalid e) {
                    errors.add(e.getMessage());
                    if (errors.size()>=12 || out.ops>150 || out.work>5_000_000) break;
                } catch (IllegalStateException | ClassCastException | ArithmeticException | UnsupportedOperationException e) {
                    String kind=raw.isJsonArray()?"bad element":raw.isJsonObject()?"object instead of array":raw.isJsonPrimitive()?"primitive instead of array":"null";
                    String detail=e instanceof ArithmeticException?"non-integer coordinate":kind;
                    errors.add("Invalid operation in "+part+" ("+detail+")");
                    if (errors.size()>=12) break;
                }
            }
        }
        if (!errors.isEmpty()) throw new Invalid(String.join(", ",errors));
        for (var layer:out.cells) for (var row:layer) for (var c:row) if (c!=null) {
            out.coverage.merge(c.part,1,Integer::sum);
        }
        required.removeAll(out.coverage.keySet());
        if (!required.isEmpty()) throw new Invalid("Missing or overwritten features "+required);
        out.finalizeSteps();
        if (out.count==0 || out.count>24000) throw new Invalid("Use 1 to 24000 blocks, got "+out.count);
        return out;
    }

    private void finalizeSteps() {
        int h=brief.height(), d=brief.depth(), w=brief.width();
        boolean[][][] used=new boolean[h][d][w];
        int[][] dirs={{1,0},{-1,0},{0,1},{0,-1}};
        for(int y=0;y<h;y++) for(int z=0;z<d;z++) for(int x=0;x<w;x++) {
            if(used[y][z][x]) continue;
            Cell c=cells[y][z][x];
            if(c==null || c.state.isAir()) continue;
            var state=c.state;
            Block block=state.getBlock();
            Builder.MultiKind multi=Builder.MultiKind.SINGLE;
            int dx=0, dz=0;
            if(block instanceof DoorBlock) {
                if(y+1<h && cells[y+1][z][x]!=null && cells[y+1][z][x].state.is(block)) {
                    used[y+1][z][x]=true;
                } else if(y+1<h && cells[y+1][z][x]!=null && !cells[y+1][z][x].state.isAir()) {
                    continue;
                }
                state=state.setValue(DoorBlock.HALF,DoubleBlockHalf.LOWER).setValue(DoorBlock.OPEN,false);
                multi=Builder.MultiKind.DOOR;
            } else if(block instanceof BedBlock) {
                boolean paired=false;
                for(int[] dir:dirs) {
                    int nx=x+dir[0], nz=z+dir[1];
                    if(nx<0 || nx>=w || nz<0 || nz>=d || used[y][nz][nx]) continue;
                    Cell n=cells[y][nz][nx];
                    if(n!=null && n.state.is(block)) {
                        used[y][nz][nx]=true;
                        dx=dir[0]; dz=dir[1];
                        paired=true;
                        break;
                    }
                }
                if(!paired) {
                    for(int[] dir:dirs) {
                        int nx=x+dir[0], nz=z+dir[1];
                        if(nx<0 || nx>=w || nz<0 || nz>=d) continue;
                        Cell n=cells[y][nz][nx];
                        if(n==null || n.state.isAir()) {
                            dx=dir[0]; dz=dir[1];
                            paired=true;
                            break;
                        }
                    }
                }
                if(!paired) continue;
                state=state.setValue(BedBlock.PART,BedPart.FOOT);
                multi=Builder.MultiKind.BED;
            } else if(block instanceof LanternBlock) {
                boolean below=y==0 || (cells[y-1][z][x]!=null && !cells[y-1][z][x].state.isAir());
                boolean above=y+1<h && cells[y+1][z][x]!=null && !cells[y+1][z][x].state.isAir();
                if(below) state=state.setValue(LanternBlock.HANGING,false);
                else if(above) state=state.setValue(LanternBlock.HANGING,true);
                else {
                    state=Blocks.SEA_LANTERN.defaultBlockState();
                    block=Blocks.SEA_LANTERN;
                }
            } else if(block instanceof TorchBlock) {
                boolean below=y==0 || (cells[y-1][z][x]!=null && !cells[y-1][z][x].state.isAir());
                if(!below) {
                    state=Blocks.SEA_LANTERN.defaultBlockState();
                    block=Blocks.SEA_LANTERN;
                }
            } else if(block instanceof CarpetBlock) {
                boolean below=y==0 || (cells[y-1][z][x]!=null && !cells[y-1][z][x].state.isAir());
                if(!below) continue;
            }
            localSteps.add(new LocalStep(x,y,z,state,multi,dx,dz,c.part));
            count++;
            materials.merge(block,1,Integer::sum);
        }
    }

    // Validate complete operations before keeping them for a continuation. Coverage is
    // checked only after assembly because cuts may depend on another part.
    static int validPrefix(Architect.Brief b,JsonObject prefix,String prompt) {
        var scratch=new VoxelPlan(b);
        int valid=0;
        for(var group:prefix.entrySet()) {
            try {
                for(var op:group.getValue().getAsJsonArray())
                    scratch.draw(group.getKey(),op.getAsJsonArray(),prompt.toLowerCase(Locale.ROOT));
            } catch(RuntimeException invalid) {break;}
            valid++;
        }
        return valid;
    }

    private static int number(JsonArray a,int i) {
        var e=a.get(i);
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) throw new Invalid("Integer coordinates required");
        int n=e.getAsBigDecimal().intValueExact();
        if(n < -128 || n>128) throw new Invalid("Coordinate too large");
        return n;
    }
    static BlockState material(String raw) {
        String name=raw.strip().toLowerCase(Locale.ROOT).replace("minecraft:","").replace(' ','_');
        for (var color:net.minecraft.world.item.DyeColor.values()) {
            if (name.equals(color.getName()+"_glass")) name=color.getName()+"_stained_glass";
            else if (name.equals(color.getName()+"_glass_pane")) name=color.getName()+"_stained_glass_pane";
        }
        if(name.equals("air")) return Blocks.AIR.defaultBlockState();
        if (!name.matches("[a-z0-9_]{1,60}")) throw new Invalid("Use vanilla block ids");
        var block=BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(name)).orElse(null);
        if (block==null || !Builder.isSafeCustomBlockId(name) || block.asItem()==Items.AIR
            || block instanceof FallingBlock || block instanceof WallTorchBlock
            || name.contains("piston") || name.contains("redstone") || name.contains("portal")
            || name.contains("infested") || name.contains("sculk") || name.contains("spawn")
            || name.contains("coral") || name.contains("ice") && !name.contains("packed") && !name.contains("blue_ice")
            || name.equals("sponge") || name.equals("dragon_egg") || name.equals("respawn_anchor")
            || name.equals("structure_void") || name.equals("magma_block"))
            throw new Invalid("Replace unsupported block "+name+" with inert solid blocks");
        var state=block.defaultBlockState();
        if (block instanceof LeavesBlock) return state.setValue(LeavesBlock.PERSISTENT,true);
        if (block instanceof DoorBlock) return state.setValue(DoorBlock.HALF,DoubleBlockHalf.LOWER).setValue(DoorBlock.OPEN,false);
        if (block instanceof BedBlock) return state.setValue(BedBlock.PART,BedPart.FOOT);
        if (block instanceof ChestBlock || block instanceof AbstractFurnaceBlock || block==Blocks.BARREL || block instanceof LecternBlock)
            return state;
        if (state.hasBlockEntity() || !(state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE,BlockPos.ZERO)
            || block instanceof StairBlock || block instanceof SlabBlock || block instanceof FenceBlock
            || block instanceof FenceGateBlock || block instanceof IronBarsBlock || block instanceof WallBlock
            || block instanceof TrapDoorBlock || block instanceof LanternBlock || block instanceof TorchBlock
            || block instanceof CarpetBlock || block instanceof FlowerPotBlock || block instanceof ComposterBlock
            || block instanceof AbstractCauldronBlock || block instanceof FarmlandBlock || block instanceof ChainBlock))
            throw new Invalid("Replace unsupported block "+name+" with stable blocks");
        return state;
    }
    private void draw(String part,JsonArray a,String request) {
        if (++ops>150 || a.size()!=8 && a.size()!=12)
            throw new Invalid("Use up to 150 operations of 8 or 12 fields (got "+a.size()+" in "+part+")");
        String shape=a.get(0).getAsString().strip().toLowerCase(Locale.ROOT);
        var cell=new Cell(material(a.get(1).getAsString()),part);
        int repeat=a.size()==12?number(a,8):1;
        if(repeat<1 || repeat>65) throw new Invalid("Repeat count must be 1 to 65");
        for (int copy=0;copy<repeat;copy++) {
            int[] from=new int[3], to=new int[3];
            for(int axis=0;axis<3;axis++) {
                int offset=a.size()==12?copy*number(a,9+axis):0;
                from[axis]=number(a,2+axis)+offset;
                to[axis]=number(a,5+axis)+offset;
                // A horizontal roof/detail plane at y=height is a common inclusive-bound error.
                if(axis==1 && repeat==1 && from[1]==brief.height() && to[1]==from[1])
                    from[1]=to[1]=brief.height()-1;
                if (Math.min(from[axis],to[axis])<0 || Math.max(from[axis],to[axis])>=brief.size()[axis])
                    throw new Invalid(part+" exceeds "+"XYZ".charAt(axis)+" bounds 0.."+(brief.size()[axis]-1));
            }
            // Keep the model's opening dimensions and threshold, but carve through decorative infill.
            if (shape.equals("box") && part.toLowerCase(Locale.ROOT).matches("(?:front_)?(?:door|doorway|entrance|entry)")
                    && request.matches(".*\\bfront (?:doorway|entrance|opening)\\b.*")
                    && Math.abs(from[1]-to[1])>=1 && Math.abs(from[2]-to[2])<=2) {
                if (Math.min(from[2],to[2])==0) {
                    from[2]=brief.depth()-1-from[2];
                    to[2]=brief.depth()-1-to[2];
                }
                from[1]=Math.max(1,from[1]);
                to[1]=Math.max(1,to[1]);
                raster(shape,new Cell(Blocks.AIR.defaultBlockState(),part),from,to);
            } else {
                String label=BuiltInRegistries.BLOCK.getKey(cell.state.getBlock()).getPath().replace('_',' ');
                if (shape.equals("box") && repeat==1 && !cell.state.isAir() && from[1]==to[1]
                        && request.matches(".*\\b(?:a|an|one|single) (?:central|centered|centre|center) "+label+"\\b.*")) {
                    for(int i=0;i<3;i++) from[i]=to[i]=(from[i]+to[i])/2;
                }
                raster(shape,cell,from,to);
            }
        }
    }
    private void put(Cell c,int x,int y,int z) {
        if (c.state.isAir() && (cells[y][z][x]==null || cells[y][z][x].state.isAir())) return;
        cells[y][z][x]=c;
    }
    private static double norm(int i,int n) { return (2.0*i+1-n)/n; }
    private void raster(String kind,Cell cell,int[] a,int[] b) {
        int x0=Math.min(a[0],b[0]),y0=Math.min(a[1],b[1]),z0=Math.min(a[2],b[2]);
        int w=Math.abs(a[0]-b[0])+1,h=Math.abs(a[1]-b[1])+1,d=Math.abs(a[2]-b[2])+1;
        if (kind.equals("line")) {
            int n=Math.max(1,Math.max(w,Math.max(h,d))-1);
            for(int i=0;i<=n;i++) put(cell,a[0]+Math.round((b[0]-a[0])*i/(float)n),
                a[1]+Math.round((b[1]-a[1])*i/(float)n),a[2]+Math.round((b[2]-a[2])*i/(float)n));
            return;
        }
        work+=w*h*d;
        if (work>5_000_000) throw new Invalid("Too many overlapping volumes");
        for (int y=0;y<h;y++) for (int z=0;z<d;z++) for (int x=0;x<w;x++) {
            boolean edge=x==0 || x==w-1 || z==0 || z==d-1;
            double u=Math.abs(norm(x,w)),v=Math.abs(norm(y,h)),t=Math.abs(norm(z,d));
            double r=u*u+t*t, q=r+v*v;
            double taper=(h-y)/(double)h;
            boolean draw=switch(kind) {
                case "box","fill","cube","cuboid","rect","solid" -> true;
                case "hollow","hollow_box","hollow_cube" -> edge || y==0 || y==h-1;
                case "walls","wall" -> edge;
                case "oval","ellipsoid","sphere" -> q<=1;
                case "shell" -> q<=1 && (q+4*(u+1.0/w)/w>1 || q+4*(t+1.0/d)/d>1 || q+4*(v+1.0/h)/h>1);
                case "cylinder","cyl" -> r<=1;
                case "ring","tube" -> r<=1 && (r+4*(u+1.0/w)/w>1 || r+4*(t+1.0/d)/d>1);
                case "cone" -> r<=taper*taper || u<=1.0/w && t<=1.0/d;
                case "pyramid" -> u<=Math.max(taper,1.0/w) && t<=Math.max(taper,1.0/d);
                default -> throw new Invalid("Unknown shape "+kind);
            };
            if(draw) put(cell,x0+x,y0+y,z0+z);
        }
    }

    private static Direction localDirToWorld(Direction front,int dx,int dz) {
        if(dx>0) return front.getCounterClockWise();
        if(dx<0) return front.getClockWise();
        if(dz<0) return front.getOpposite();
        return front;
    }

    List<Builder.BuildStep> steps(BlockPos center,Direction front) {
        var list=new ArrayList<Builder.BuildStep>(localSteps.size());
        var facing=BlockStateProperties.HORIZONTAL_FACING;
        for(var ls:localSteps) {
            var pos=Builder.toWorldPos(center,front,brief.width()/2-ls.x,ls.y,ls.z-brief.depth()/2);
            Block block=ls.state.getBlock();
            String tag=block instanceof ChestBlock || block==Blocks.BARREL?"storage":block instanceof AbstractFurnaceBlock?"smithy":ls.part;
            var state=ls.state;
            Direction stepFacing=ls.multi==Builder.MultiKind.BED ? localDirToWorld(front,ls.dx,ls.dz) : front;
            if (state.hasProperty(facing)) state=state.setValue(facing,stepFacing);
            list.add(new Builder.BuildStep(pos,state,Builder.Phase.WALLS,ls.multi,stepFacing,block,null,tag));
        }
        return List.copyOf(list);
    }
}
