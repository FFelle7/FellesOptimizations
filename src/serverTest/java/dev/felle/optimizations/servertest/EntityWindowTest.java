package dev.felle.optimizations.servertest;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.util.Continuation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.Visibility;
import net.minecraft.world.phys.AABB;

final class EntityWindowTest {
    private static volatile int checksum;
    private static void expect(boolean ok) {
        if (!ok) throw new AssertionError("E6 oracle mismatch");
    }

    private static List<Entity> query(EntitySectionStorage<Entity> store,AABB box,int limit,boolean typed,int residue) {
        List<Entity> out=new ArrayList<>();
        AbortableIterationConsumer<Entity> filter=e-> {
            if (e.getX()*e.getX()+e.getZ()*e.getZ()<729 && Math.floorMod(e.getId(),3)!=residue) out.add(e);
            return Continuation.abortIf(out.size()>=limit);
        };
        if (typed) store.getEntities(EntityTypeTest.<Entity,ArmorStand>forClass(ArmorStand.class),box,filter::accept);
        else store.getEntities(box,filter);
        return out;
    }

    static void run(GameTestHelper helper) {
        var store=new EntitySectionStorage<>(Entity.class,k->Visibility.TICKING);
        var owner=Thread.currentThread();
        var rng=new Random(624003);
        expect(helper.getLevel().getServer().isSameThread() && EntityWindow.owner==null);
        var movers=new ArrayList<ArmorStand>();
        for (int i=0;i<256;i++) {
            int x=i%4-2;
            var stand=new ArmorStand(helper.getLevel(),x*16+1+rng.nextDouble()*14,8,7.5+rng.nextDouble());
            store.getOrCreateSection(SectionPos.asLong(x,0,0)).add(stand);
            movers.add(stand);
        }
        // A sparse column outside the selected Z plus empty and inaccessible sections.
        for(int x=-2;x<=2;x++) for(int z=-32;z<=32;z++) if(z!=0)
            store.getOrCreateSection(SectionPos.asLong(x,0,z));
        store.getOrCreateSection(SectionPos.asLong(0,0,-1)).add(new ArmorStand(helper.getLevel(),7,8,-8));
        EntityWindow.accepted=EntityWindow.declined=EntityWindow.visits=EntityWindow.aborted=0;
        int delivered=0;
        try {
            for (int i=0;i<4096;i++) {
                EntityWindow.owner=null;
                var mover=movers.get(i%256);
                int from=SectionPos.posToSectionCoord(mover.getX());
                expect(store.getSection(SectionPos.asLong(from,0,0)).remove(mover));
                int to=i%5==0?rng.nextInt(4)-2:from;
                mover.setPos(to*16+1+rng.nextDouble()*14,8,7.5+rng.nextDouble());
                store.getOrCreateSection(SectionPos.asLong(to,0,0)).add(mover);
                store.getSection(SectionPos.asLong(-1,0,0)).updateChunkStatus(Visibility.values()[i%3]);
                double x=rng.nextInt(65)-32;
                double z=switch(i%8) {case 1->-8;case 2->0;case 3->12;default->8;};
                var b=new AABB(x-6,i%9==0?3:6,z-2,x+6,11,z+2);
                int n=i%4==0?1:512;
                var ref=query(store,b,n,(i&2)!=0,i%3);
                EntityWindow.owner=owner;
                var got=query(store,b,n,(i&2)!=0,i%3);
                expect(ref.equals(got));
                delivered+=got.size();
            }
            long hits=EntityWindow.accepted, fallback=EntityWindow.declined, stops=EntityWindow.aborted;
            expect(hits>1000 && fallback>500 && stops>10 && delivered>10000);
            var range=new AABB(-26,6,6,26,10,9);
            // Change the next column inside a callback. Mutations must be observed lazily.
            for(boolean fast:new boolean[]{false,true}) {
                EntityWindow.owner=fast?owner:null;
                var next=store.getSection(SectionPos.asLong(-1,0,0));
                next.updateChunkStatus(Visibility.TICKING);
                var seen=new ArrayList<EntitySection<Entity>>();
                store.forEachAccessibleNonEmptySection(range,section-> {
                    seen.add(section);
                    if (seen.size()==1) {
                        next.updateChunkStatus(Visibility.HIDDEN);
                        store.remove(SectionPos.asLong(1,0,0));
                    }
                    return Continuation.CONTINUE;
                });
                expect(seen.equals(List.of(store.getSection(SectionPos.asLong(-2,0,0)),
                        store.getSection(SectionPos.asLong(0,0,0)))));
                store.getOrCreateSection(SectionPos.asLong(1,0,0)).add(movers.get(1));
            }
            int[] thrown={0};
            var failure=new IllegalArgumentException("sentinel");
            try {
                store.forEachAccessibleNonEmptySection(range,s->{thrown[0]++;throw failure;});
                throw new AssertionError("consumer did not fail");
            } catch(IllegalArgumentException ex) { expect(ex==failure && thrown[0]==1); }
            var bean=(ThreadMXBean)ManagementFactory.getThreadMXBean();
            expect(bean.isThreadAllocatedMemoryEnabled());
            var narrow=new AABB(-9,6,6,9,10,9);
            AbortableIterationConsumer<EntitySection<Entity>> count=s->{checksum+=s.size();return Continuation.CONTINUE;};
            int reference=-1;
            var samples=new ArrayList<Long>();
            for(int arm=0;arm<6;arm++) {
                EntityWindow.owner=(arm==1 || arm==3 || arm==4)?owner:null;
                checksum=0;
                long begin=bean.getCurrentThreadAllocatedBytes();
                for(int j=0;j<20_000;j++) store.forEachAccessibleNonEmptySection(narrow,count);
                long allocated=bean.getCurrentThreadAllocatedBytes()-begin;
                if (arm==0) reference=checksum;
                expect(reference>0 && checksum==reference);
                if (arm>=2) samples.add(allocated);
            }
            System.out.println("ENTITY_WINDOW queries=4096 accepted="+hits+" fallback="+fallback+" abort="+stops+
                " delivered="+delivered+" thrown="+thrown[0]+" checksum="+reference+" bytesABBA="+samples);
        } finally {
            EntityWindow.owner=null;
        }
    }
}
