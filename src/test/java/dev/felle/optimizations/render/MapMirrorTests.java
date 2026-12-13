package dev.felle.optimizations.render;

import static dev.felle.optimizations.TestSupport.check;
import java.util.Arrays;
import java.util.Random;
import net.minecraft.world.level.material.MapColor;

final class MapMirrorTests {
    static void run() {
        var random = new Random(624003);
        for (int n : new int[]{1,64,256}) {
            MapColorMirror.clear();
            Object[] keys = new Object[n];
            byte[][] colors = new byte[n][MapColorMirror.PIXELS];
            int[][] pixels = new int[n][MapColorMirror.PIXELS];
            for (int k=0;k<n;k++) {
                keys[k]=new Object();
                random.nextBytes(colors[k]);
                for (int i=0;i<colors[k].length;i++) pixels[k][i]=MapColor.getColorFromPackedId(colors[k][i]);
                MapColorMirror.remember(keys[k],pixels[k],colors[k]);
            }
            int[] uploads = {0};
            for (int frame=0;frame<8;frame++) for (int k=0;k<n;k++) {
                byte[] now=colors[k];
                int[] image=pixels[k];
                byte[] last=MapColorMirror.previous(keys[k],image);
                check(last!=null && last!=now,"no alias");
                if (frame==1) now[0]++;
                if (frame==2) now[now.length-1]++;
                if (frame==3 || frame==4) {
                    for (int j=0;j<258;j++) now[127+j]=(byte) random.nextInt();
                }
                if (frame==5) random.nextBytes(now);
                int changes=0;
                for (int j=0;j<now.length;j++) if (now[j]!=last[j]) changes++;
                long start=MapColorMirror.conversions();
                int before=uploads[0];
                MapColorMirror.update(keys[k],last,now,(x,y,c)->image[y*128+x]=c,()->uploads[0]++);
                check(Arrays.equals(last,now),"old mirror");
                check(uploads[0]-before==(changes==0?0:1),"upload count");
                check(MapColorMirror.conversions()-start==changes,"conversion count");
                for (int j=0;j<now.length;j++) {
                    if (image[j]!=MapColor.getColorFromPackedId(now[j])) throw new AssertionError("map pixel "+j);
                }
            }
        }
        Object key=new Object(), image=new Object();
        byte[] changed=new byte[MapColorMirror.PIXELS];
        MapColorMirror.remember(key,image,changed);
        check(MapColorMirror.previous(key,new Object())==null,"replacement");
        for (boolean afterWrite : new boolean[]{true,false}) {
            MapColorMirror.remember(key,image,changed);
            changed[0]++;
            int[] sent={0};
            try {
                MapColorMirror.update(key,MapColorMirror.previous(key,image),changed,(x,y,c)->{
                    if (!afterWrite) throw new IllegalStateException();
                },()->{sent[0]++;throw new IllegalStateException();});
                throw new AssertionError("expected injected failure");
            } catch (IllegalStateException expected) {
                check(sent[0]==(afterWrite?1:0) && MapColorMirror.previous(key,image)==null,"no replay or stale hit");
            }
        }
        MapColorMirror.clear();
        MapColorMirror.remember(key,image,changed);
        long evictions=MapColorMirror.evictions();
        for (int i=0;i<600;i++) MapColorMirror.remember(new Object(),image,changed);
        check(MapColorMirror.evictions()-evictions==105 && MapColorMirror.previous(key,image)==null,"LRU cap");
        check(MapColorMirror.estimatedBytes()<=8388608,"8 MiB");
        long old=MapColorMirror.generation();
        MapColorMirror.clear();
        check(MapColorMirror.generation()==old+1 && MapColorMirror.entries()==0,"generation");
    }
}
