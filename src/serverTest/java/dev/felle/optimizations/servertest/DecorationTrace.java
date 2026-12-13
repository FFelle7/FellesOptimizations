package dev.felle.optimizations.servertest;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.IdentityHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/** Only included by dedicated-smoke --decoration-order. No generation callbacks escape their task. */
public final class DecorationTrace implements ModInitializer {
    private static final int RADIUS = Integer.getInteger("fellesopt.testStageRadius", -1);
    private static final String MODE = System.getProperty("fellesopt.decorationOrder", "");
    private static final AtomicInteger ORDINAL = new AtomicInteger();
    private static final ThreadLocal<Scope> LOCAL = new ThreadLocal<>();
    private boolean started;

    @Override public void onInitialize() {
        if (RADIUS < 1 || RADIUS > 4 || !Boolean.getBoolean("fellesopt.densityProfile") ||
                !(MODE.equals("natural") || MODE.equals("forward") || MODE.equals("reverse")
                    || MODE.equals("south-first") || MODE.equals("east-first")))
            throw new IllegalStateException("Use only on the dedicated disposable fixture");
        try { Files.createDirectory(Path.of("decoration")); }
        catch (IOException e) { throw new UncheckedIOException(e); }
        if (MODE.equals("natural")) return;
        CommandRegistrationCallback.EVENT.register((dispatcher, context, environment) ->
            dispatcher.register(Commands.literal("decorationorder")
                .requires(Commands.<net.minecraft.commands.CommandSourceStack>hasPermission(Commands.LEVEL_ADMINS)
                    .and(source -> source.getEntity() == null))
                .executes(ctx -> {
                    var src = ctx.getSource();
                    if (started || !src.getServer().isSameThread()) return 0;
                    started = true;
                    // Request real dependencies through the owner. Never suspend a generation worker.
                    var cache = src.getLevel().getChunkSource();
                    for (ChunkStatus status : new ChunkStatus[]{ChunkStatus.TERRAIN, ChunkStatus.FEATURES}) {
                        int radius = RADIUS + (status == ChunkStatus.TERRAIN ? 2 : 1);
                        for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                            boolean features = status == ChunkStatus.FEATURES;
                            int x = features && (MODE.equals("reverse") || MODE.equals("east-first")) ? -dx : dx;
                            int z = features && (MODE.equals("reverse") || MODE.equals("south-first")) ? -dz : dz;
                            var result = cache.getChunk(48+x, 48+z, status, true);
                            if (result == null || !result.getPersistedStatus().isOrAfter(status))
                                throw new IllegalStateException("Not ready " + status);
                        }
                        System.out.println("DECORATION_BARRIER " + status + " count=" + ORDINAL.get());
                    }
                    System.out.println("DECORATION_ORDER_DONE " + MODE);
                    return 1;
                })));
    }

    private record Origin(int x, int y, int z) {}

    public static final class Scope implements AutoCloseable {
        private final IdentityHashMap<LevelChunkSection,Origin> origins = new IdentityHashMap<>();
        private final BufferedWriter out;
        private final WorldGenLevel region;
        private WorldgenRandom random;
        private int events;

        Scope(WorldGenLevel level, ChunkAccess target) throws IOException {
            region = level;
            int x = target.getPos().x(), z = target.getPos().z();
            int id = ORDINAL.getAndIncrement();
            if (id >= (RADIUS*2+3)*(RADIUS*2+3)) throw new IllegalStateException("Oversized trace");
            StringBuilder statuses = new StringBuilder();
            for (int cx = x-1; cx <= x+1; cx++) for (int cz = z-1; cz <= z+1; cz++) {
                // WorldGenRegion provides the task's existing dependency view. No new generation may start.
                var chunk = level.getChunk(cx, cz, ChunkStatus.TERRAIN, false);
                if (chunk == null) throw new IllegalStateException("Missing terrain dependency");
                statuses.append(',').append(chunk.getPersistedStatus().getIndex());
                var sections = chunk.getSections();
                for (int i = 0; i < sections.length; i++) {
                    var origin = new Origin(cx << 4, chunk.getSectionYFromSectionIndex(i) << 4, cz << 4);
                    if (origins.put(sections[i], origin) != null) throw new IllegalStateException("Aliased section");
                }
            }
            Path file = Path.of("decoration", x+"_"+z+".csv.gz");
            out = new BufferedWriter(new OutputStreamWriter(new GZIPOutputStream(
                Files.newOutputStream(file, StandardOpenOption.CREATE_NEW), 1<<15), StandardCharsets.UTF_8));
            try { line("B," + id + "," + x + "," + z + statuses); }
            catch (RuntimeException error) { out.close(); throw error; }
        }

        void line(String value) {
            if (++events > 500_000) throw new IllegalStateException("Oversized decoration trace");
            try { out.write(value); out.write('\n'); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        }

        int draws() { return random == null ? -1 : random.getCount(); }

        @Override public void close() {
            LOCAL.remove();
            try (out) { line("E," + draws()); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        }
    }

    public static Scope start(WorldGenLevel level, ChunkAccess chunk) {
        var p = chunk.getPos();
        if (Math.abs(p.x()-48) > RADIUS+1 || Math.abs(p.z()-48) > RADIUS+1) return null;
        if (LOCAL.get() != null) throw new IllegalStateException("Nested decoration");
        try {
            Scope scope = new Scope(level, chunk);
            LOCAL.set(scope);
            return scope;
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public static void seed(WorldgenRandom rng, long base, int index, int step) {
        Scope s = LOCAL.get();
        if (s == null) return;
        if (s.random != null && s.random != rng) throw new IllegalStateException("Changed decoration RNG");
        s.random = rng;
        s.line("S," + step + "," + index + "," + base + "," + rng.getCount());
    }

    public static void feature(PlacedFeature feature) {
        Scope s = LOCAL.get();
        if (s != null) s.line("F," + s.region.registryAccess().lookupOrThrow(Registries.PLACED_FEATURE).getKey(feature));
    }

    public static void structure(StructureStart start) {
        Scope s = LOCAL.get();
        if (s != null) s.line("T," + s.region.registryAccess().lookupOrThrow(Registries.STRUCTURE).getKey(start.getStructure()));
    }

    public static void change(LevelChunkSection section, int x, int y, int z, BlockState before, BlockState after) {
        Scope s = LOCAL.get();
        if (s == null) return;
        Origin o = s.origins.get(section);
        if (o == null) throw new IllegalStateException("Mutation outside task halo");
        String prefix = (after == null ? "R," : "W,") + (o.x+x) + "," + (o.y+y) + "," + (o.z+z) + "," + Block.getId(before);
        s.line(prefix + "," + (after == null ? -1 : Block.getId(after)) + "," + s.draws());
    }
}
