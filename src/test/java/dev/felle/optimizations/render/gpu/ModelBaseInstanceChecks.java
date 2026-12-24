package dev.felle.optimizations.render.gpu;

import static dev.felle.optimizations.TestSupport.check;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import dev.felle.optimizations.TestSupport;

/** Address and ownership tests. Never create a device, load a world, or issue a draw. */
public final class ModelBaseInstanceChecks {
    private static final int STRIDE = InstancedEntityPipeline.ENTITY_INSTANCE_STRIDE;
    private ModelBaseInstanceChecks() {}

    private static final class Buffer implements GpuBuffer {
        private final long bytes;
        private final int usage;
        private int closes;
        Buffer(long bytes, int usage) { this.bytes = bytes; this.usage = usage; }
        @Override public long size() { return bytes; }
        @Override public int usage() { return usage; }
        @Override public boolean isClosed() { return closes != 0; }
        @Override public GpuBufferSlice.MappedView map(long offset, long size, boolean read, boolean write) {
            throw new AssertionError("Unexpected map");
        }
        @Override public void close() { closes++; }
    }

    public static void register(TestSupport t) {
        t.test("model storage qualification expires even within one mesh generation", () -> {
            var permit = new DeviceStorage.RendererPermit();
            check(!permit.live(), "unobserved encoder");
            permit.observeEncoder(true);
            check(permit.live() && permit.live(), "lost healthy renderer between preparation and draw");
            permit.revoke();
            check(!permit.live(), "cached renderer survived a storage fault or shutdown");
            permit.revoke();
            permit.observeEncoder(true);
            check(!permit.live(), "re-armed after teardown");
        });
        t.test("an unqualified or second encoder cannot grant a model storage permit", () -> {
            for (boolean first : new boolean[]{false, true}) {
                var permit = new DeviceStorage.RendererPermit();
                permit.observeEncoder(first);
                check(permit.live() == first, "first encoder choice");
                permit.observeEncoder(true);
                check(!permit.live(), "second encoder");
            }
            var failed = new DeviceStorage.RendererPermit();
            failed.revoke();
            failed.observeEncoder(true);
            check(!failed.live(), "fault before encoder observation");
        });
        t.test("all first-instance addresses match the original divisor-one slice", () -> {
            int stride = InstancedEntityPipeline.ENTITY_INSTANCE_STRIDE;
            int limit = GpuInstancedModelRenderer.MAX_INSTANCES_PER_FRAME * stride;
            check(stride == InstancedEntityPipeline.ENTITY_INSTANCE_FORMAT.getVertexSize() && limit <= 16*1024*1024, "expected layout");
            for (int offset=0; offset<limit; offset+=stride) {
                int count = Math.min(37,(limit-offset)/stride);
                check(ModelBaseInstance.validRange(offset,count,limit), "valid instance span rejected");
                int first = offset/stride;
                check(first*stride == offset && (first+count-1)*stride+stride-1 == offset+count*stride-1,
                        "changed first or last attribute address");
            }
        });
        t.test("reject empty, overflowing, misaligned and stale instance spans", () -> {
            for (int[] span : new int[][]{{0,0,STRIDE},{0,-1,STRIDE},{-STRIDE,1,STRIDE},{1,1,2*STRIDE},{0,1,STRIDE+1},
                    {STRIDE,1,STRIDE},{0,2,STRIDE},{0,Integer.MAX_VALUE,STRIDE},{0,1,0},{0,1,STRIDE*200000}}) {
                check(!ModelBaseInstance.validRange(span[0],span[1],span[2]), "range should fail");
            }
        });
        t.test("the mesh owns one immutable view, without new GPU ownership", () -> {
            var trial = new ModelBaseInstance();
            Buffer vertices = new Buffer(144, GpuBuffer.USAGE_VERTEX);
            Buffer indices = new Buffer(12, GpuBuffer.USAGE_INDEX);
            var mesh = new GpuModelPartMeshCache.MeshEntry(null,0,vertices,1,144,1);
            var stale = new GpuModelPartMeshCache.MeshEntry(null,1,vertices,1,144,1);
            check(!trial.admit(stale,0,1,STRIDE,indices) && stale.staticSlice == null, "stale mesh");
            check(!trial.admit(mesh,0,1,STRIDE,new Buffer(10,GpuBuffer.USAGE_INDEX)), "short index buffer");
            check(trial.admit(mesh,0,1,STRIDE,indices), "exact mesh rejected");
            var view = mesh.staticSlice;
            check(view.buffer() == vertices && view.offset() == 0 && view.length() == 144, "view changed");
            check(trial.admit(mesh,STRIDE,1,2*STRIDE,indices) && mesh.staticSlice == view, "view was replaced");
            check(vertices.closes == 0 && indices.closes == 0, "unexpected resource retirement");
            vertices.close();
            check(!trial.admit(mesh,0,1,STRIDE,indices), "closed mesh");
            check(vertices.closes == 1 && indices.closes == 0, "double retirement");
        });
    }
}
