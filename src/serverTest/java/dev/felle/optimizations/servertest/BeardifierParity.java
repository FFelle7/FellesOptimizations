package dev.felle.optimizations.servertest;

import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;

/** Match the volume sampler, including indices on the low side of a strided intersection. */
final class BeardifierParity {
    private record Trial(Beardifier sampler,DensityVolume volume,DensityBuffer reference) {}
    static String run() {
        var random=new Random(1190);
        var trials=new ArrayList<Trial>();
        int disjoint=0, strided=0, checked=0, nonzero=0, clippedErrors=0, tailErrors=0;
        for (var adjustment:TerrainAdjustment.values()) {
            for (int i=0;i<64;i++) {
                int x=random.nextInt(121)-60,y=random.nextInt(63)-32,z=random.nextInt(121)-60;
                int sx=1+(i&3), sy=1+((i>>2)&3), sz=1+((i>>4)&3);
                var v=new DensityVolume(9,7,9,x,y,z,sx,sy,sz);
                if (sx+sy+sz>3) strided++;
                int start=(i%7==0)?48:1;
                var box=new BoundingBox(x+start,y+1,z+1,x+start+8,y+5,z+8);
                if (!v.intersects(box)) disjoint++;
                var p=new Beardifier.Rigid(box,adjustment,i%3);
                var sampler=new Beardifier(List.of(p),List.of(),box);
                var buffer=DensityBuffer.createUnpooled(v.size()+3);
                buffer.fill(-42.0f);
                trials.add(new Trial(sampler,v,buffer));
            }
        }
        boolean saved=WorldgenOptimizations.isRuntimeEnabled();
        try {
            WorldgenOptimizations.setRuntimeEnabled(false);
            for (Trial t:trials) t.sampler.sampleVolume(null,t.reference,t.volume);
            WorldgenOptimizations.setRuntimeEnabled(true);
            for (Trial t:trials) {
                var out=DensityBuffer.createUnpooled(t.reference.size());
                out.fill(-42.0f);
                t.sampler.sampleVolume(null,out,t.volume);
                for (int i=0;i<out.size();i++) {
                    if (Float.floatToRawIntBits(t.reference.get(i))!=Float.floatToRawIntBits(out.get(i))) {
                        if (i>=t.volume.size()) tailErrors++;
                        else clippedErrors++;
                    }
                    checked++;
                    if (out.get(i)!=0.0f) nonzero++;
                }
            }
        } finally {
            WorldgenOptimizations.setRuntimeEnabled(saved);
        }
        if (clippedErrors+tailErrors>0) throw new AssertionError("Beardifier mismatches inVolume="+clippedErrors
            +" tail="+tailErrors+" checked="+checked);
        if (checked==0 || nonzero==0 || disjoint==0 || strided==0) throw new AssertionError("Inactive fixture");
        return "trials="+trials.size()+" disjoint="+disjoint+" strided="+strided+" rawFloats="+checked+" nonzero="+nonzero;
    }
}
