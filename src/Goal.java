package companion;

import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;

// A recipe is one transaction: free input slots first and preserve surplus planks.
final class Goal {
    final Skills.Recipe recipe;
    final int until;
    String last="";
    Goal(Skills.Recipe recipe,int now) { this.recipe=recipe; until=now+1200; }
    record Outcome(boolean done,String message) {}
    Outcome attempt(SimpleContainer bag) {
        int planks=0,logs=0;
        for(int i=0;i<bag.getContainerSize();i++) {
            var s=bag.getItem(i);
            if (s.isEmpty() || !(s.getItem() instanceof BlockItem b)) continue;
            if (Wood.RECIPES.containsValue(b)) planks+=s.getCount();
            if (Wood.RECIPES.containsKey(b.getBlock())) logs+=s.getCount();
        }
        int gap=recipe.cost-planks-4*logs;
        if (gap>0) return new Outcome(false,"For "+recipe.name().toLowerCase(java.util.Locale.ROOT)+
            " I still need "+gap+" planks or "+((gap+3)/4)+" log(s).");
        var staged=new SimpleContainer(bag.getContainerSize());
        for(int i=0;i<bag.getContainerSize();i++) staged.setItem(i,bag.getItem(i).copy());
        int remaining=recipe.cost;
        for(int i=0;i<staged.getContainerSize() && remaining>0;i++) {
            var s=staged.getItem(i);
            if (!s.isEmpty() && Wood.RECIPES.containsValue(s.getItem()))
                remaining-=staged.removeItem(i,remaining).getCount();
        }
        ItemStack spare=ItemStack.EMPTY;
        while (remaining>0) {
            int before=remaining;
            for(int i=0;i<staged.getContainerSize();i++) {
                var s=staged.getItem(i);
                if (s.isEmpty() || !(s.getItem() instanceof BlockItem b)) continue;
                var plank=Wood.RECIPES.get(b.getBlock());
                if (plank==null) continue;
                staged.removeItem(i,1);
                remaining-=4;
                if (remaining<0) spare=new ItemStack(plank,-remaining);
                break;
            }
            if (remaining==before) return new Outcome(false,"No suitable log in my bag.");
        }
        var result=new ItemStack(recipe.output,recipe.count);
        String name=result.getItem().getName(result).getString();
        if (!staged.addItem(result).isEmpty() || (!spare.isEmpty() && !staged.addItem(spare).isEmpty()))
            return new Outcome(false,"My bag needs more space. Use /kai give.");
        for(int i=0;i<bag.getContainerSize();i++) bag.setItem(i,staged.getItem(i));
        return new Outcome(true,"Finished "+recipe.count+" x "+name+". Use /kai give.");
    }
}

