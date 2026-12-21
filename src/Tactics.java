package companion;

/** Fast combat decisions from current evidence. Sight alone never authorizes a hit. */
final class Tactics {
    enum Move { WATCH, RETREAT, SIDESTEP, AIM, STRIKE, INTERCEPT, THROW, PILLAR, GUARD }
    record Contact(double distance,double toPlayer,boolean targetsKai,boolean targetsPlayer,
                   boolean hitKai,boolean hitPlayer,boolean assisting,boolean primed,boolean windingUp) {
        boolean direct() {return hitKai || hitPlayer || assisting || primed;}
        boolean dangerToPlayer() {return hitPlayer || targetsPlayer && toPlayer<=5 || primed && toPlayer<=7;}
        boolean active() {
            return direct() || targetsKai && (distance<=4.5 || windingUp)
                || targetsPlayer && (toPlayer<=5 || windingUp);
        }
        double priority(float playerHealth) {
            if(!active()) return Double.NEGATIVE_INFINITY;
            double score=20-distance;
            if(primed) score+=100;
            if(dangerToPlayer()) score+=playerHealth<=8?45:18;
            if(hitPlayer || hitKai) score+=12;
            if(distance<=3 && targetsKai) score+=16;
            if(assisting) score+=6;
            return score;
        }
    }

    static Move decide(Contact c, float health,int nearby,boolean creeper,boolean bowRange,
                       boolean clear,boolean canMove,boolean busy,boolean armed,boolean overextended) {
        if(!c.active()) return Move.WATCH;
        boolean outmatched=health<=6 || (nearby>=3 && (health<14 || !armed)) || (!armed && nearby>=2);
        if(c.primed && c.distance<8 || creeper && c.distance<4.5 || outmatched && c.distance<6)
            return canMove?Move.RETREAT:Move.WATCH;
        if(bowRange) {
            if(clear) return Move.AIM;
            return canMove && !overextended?Move.SIDESTEP:Move.WATCH;
        }
        if(creeper || outmatched) return Move.WATCH;
        if(c.distance<=3) return Move.STRIKE;
        if(!canMove || overextended || busy && c.distance>4.5) return Move.WATCH;
        if(c.distance<=5 || c.distance<=9 && (c.dangerToPlayer() || c.assisting))
            return Move.INTERCEPT;
        return Move.WATCH;
    }

    static boolean recent(int now,int when) { return now>=when && now-when<=60; }

    static boolean safeFooting(Miner.World world,net.minecraft.core.BlockPos feet) {
        return Miner.hasSolidFloor(world,feet.below()) && Miner.isPassable(world,feet)
            && Miner.isPassable(world,feet.above());
    }
}
