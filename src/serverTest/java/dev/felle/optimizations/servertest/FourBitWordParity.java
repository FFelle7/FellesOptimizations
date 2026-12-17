package dev.felle.optimizations.servertest;

import dev.felle.optimizations.sim.SharedChunkSections;
import dev.felle.optimizations.sim.TrackedBitStorage;
import dev.felle.optimizations.sim.worldgen.FastPaletteCount;
import dev.felle.optimizations.sim.worldgen.FourBitStorage;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.IdMapper;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

/** Opt-in GameTest of the transformed 26.3 save path. Detached containers only. */
final class FourBitWordParity {
    private FourBitWordParity() {}

    private enum Case { UNIFORM, MIXED, ORDER, LAST_ROW, SPARSE, WIDE, BUSY, ALIAS, RECOVERY, PAIR, PAIR_SPARSE }

    static List<String> verify(GameTestHelper helper) {
        helper.assertTrue(SharedChunkSections.isActive() && WorldgenOptimizations.FOUR_BIT_REQUESTED
            && WorldgenOptimizations.isRuntimeEnabled(), "Four-bit parity requires active WG-7 and S1");
        var ids = new IdMapper<Object>();
        for (int i = 0; i < 1024; i++) ids.add(new Object());
        var report = new ArrayList<String>();
        report.add("PASS fourBitWords");
        try {
            // These are the transformed owner's per-thread buffers. Their contents distinguish
            // actual local work from positive process-wide counters on unrelated save threads.
            int[] remap = (int[]) scratch("FELLESOPT_REMAP");
            long[] words = (long[]) scratch("FELLESOPT_PACK_WORDS");
            int[] out = (int[]) scratch("FELLESOPT_BUF_4096");
            helper.assertTrue(remap.length == 513 && remap[512] == 0 && words.length == 256 && out.length == 4096,
                "Unexpected or already occupied WG-7 scratch");
            int[] priorRemap = remap.clone(), priorOut = out.clone();
            long[] priorWords = words.clone();
            try {
                for (Case c : Case.values()) report.add(run(helper, ids, c, remap, words, out));
            } finally {
                System.arraycopy(priorRemap, 0, remap, 0, remap.length);
                System.arraycopy(priorOut, 0, out, 0, out.length);
                System.arraycopy(priorWords, 0, words, 0, words.length);
            }
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("WG-7 GameTest could not inspect the transformed owner", failure);
        }
        return report;
    }

    static Object scratch(String key) throws ReflectiveOperationException {
        for (var field : PalettedContainer.class.getDeclaredFields()) {
            if (field.getType() == ThreadLocal.class && Modifier.isStatic(field.getModifiers())
                && field.getName().contains(key)) {
                field.setAccessible(true);
                var local = (ThreadLocal<?>) field.get(null);
                if (local != null) return local.get();
            }
        }
        throw new NoSuchFieldException(key);
    }

    private static String run(GameTestHelper helper, IdMapper<Object> ids, Case c, int[] remap,
                              long[] words, int[] out) throws ReflectiveOperationException {
        var strategy = Strategy.createForBlockStates(ids);
        var section = new PalettedContainer<>(ids.byId(0), strategy);
        // Grow the source palette first. UNIFORM thus exercises 4-bit storage even
        // though its canonical saved representation has no storage payload.
        boolean pair = c == Case.PAIR || c == Case.PAIR_SPARSE;
        for (int i = 0; i < (c == Case.WIDE ? 32 : pair ? 2 : 16); i++)
            section.set(i & 15, i >> 8, (i >> 4) & 15, ids.byId(i));
        var first = new ArrayList<Object>();
        int[] expected = new int[4096];
        long[] sourceWords = new long[256], savedWords = new long[256];
        for (int i = 0; i < 4096; i++) {
            int id = switch (c) {
                case UNIFORM -> 12;
                case MIXED, RECOVERY -> i < 3072 ? 15 : (i * 11 + 3) & 15;
                case LAST_ROW -> i < 4080 ? 5 : (i * 11 + 7) & 15;
                case SPARSE -> (i * 11 + 7) & 15;
                case PAIR -> (i >> 4) & 1;
                case PAIR_SPARSE -> i & 1;
                default -> ((i >> 4) * 11 + 7) & 15;
            };
            Object value = ids.byId(id);
            section.set(i & 15, i >> 8, (i >> 4) & 15, value);
            int index = first.indexOf(value);
            if (index < 0) { index = first.size(); first.add(value); }
            expected[i] = index;
            sourceWords[i >> 4] |= (long) id << ((i & 15) * 4);
            savedWords[i >> 4] |= (long) index << ((i & 15) * 4);
        }
        var data = FastPaletteCount.readData(section);
        helper.assertTrue(data != null, "Missing section data");
        var field = data.getClass().getDeclaredField("storage");
        field.setAccessible(true);
        var storage = (SimpleBitStorage) field.get(data);
        helper.assertTrue(storage.getBits() == (c == Case.WIDE ? 5 : 4)
            && storage instanceof FourBitStorage && storage instanceof TrackedBitStorage, "Storage mixin missing " + c);
        var tracked = (TrackedBitStorage) storage;
        helper.assertTrue(!tracked.fellesopt$rawExposed(), "Premature alias " + c);
        if (c == Case.ALIAS) {
            // Deliberately trip the S1 marker on this detached input only. Never mutate or retain the array.
            storage.getRaw();
            helper.assertTrue(tracked.fellesopt$rawExposed(), "S1 failed to observe deliberate alias");
        }

        int uniform = switch (c) {
            case UNIFORM, ORDER, PAIR -> 256;
            case MIXED, RECOVERY -> 192;
            case LAST_ROW -> 255;
            default -> 0;
        };
        boolean copy = uniform != 0 || c == Case.SPARSE || c == Case.PAIR_SPARSE;
        var counter = switch (c) {
            case SPARSE, PAIR_SPARSE -> WorldgenOptimizations.FOUR_BIT_SPARSE;
            case ALIAS -> WorldgenOptimizations.FOUR_BIT_ALIAS;
            case BUSY -> WorldgenOptimizations.REENCODE_FALLBACK;
            case WIDE -> WorldgenOptimizations.REENCODES;
            default -> WorldgenOptimizations.FOUR_BIT_SECTIONS;
        };
        long before = counter.sum(), rows = WorldgenOptimizations.FOUR_BIT_UNIFORM_WORDS.sum();
        Arrays.fill(words, -1L);
        Arrays.fill(out, -1);
        int busy = c == Case.BUSY ? 1 : 0;
        remap[512] = busy; // Simulate entry while the outer encoder owns this thread's scratch.
        if (pair) remap[15] = 12345;
        try {
            var packed = section.pack(strategy);
            // A two-entry source leaves the last slot untouched on the generic
            // path. This proves local admission even if another thread also saves.
            if (pair) helper.assertTrue(remap[15] == (c == Case.PAIR ? -1 : 12345), "Wrong branch " + c);
            helper.assertTrue(remap[512] == busy, "WG-7 ownership changed " + c);
            helper.assertTrue(first.equals(packed.paletteEntries()), "Wrong destination order " + c);
            if (first.size() == 1) {
                helper.assertTrue(packed.bitsPerEntry() == 0 && packed.storage().isEmpty(), "Unexpected singleton payload");
            } else {
                helper.assertTrue(first.size() == (pair ? 2 : 16) && packed.bitsPerEntry() == 4 && packed.storage().isPresent(),
                    "Wrong saved palette width " + c);
                try (var stream = packed.storage().orElseThrow()) {
                    helper.assertTrue(Arrays.equals(savedWords, stream.toArray()), "Saved words differ " + c);
                }
            }
        } finally {
            remap[512] = 0;
        }
        helper.assertTrue(counter.sum() > before, "Expected WG-7 branch did not run " + c);
        if (uniform > 0) helper.assertTrue(WorldgenOptimizations.FOUR_BIT_UNIFORM_WORDS.sum() - rows >= uniform,
            "Missing admitted uniform rows " + c);
        if (copy) helper.assertTrue(Arrays.equals(sourceWords, words), "Wrong input snapshot " + c);
        else helper.assertTrue(Arrays.stream(words).allMatch(v -> v == -1L), "Unexpected snapshot " + c);
        if (busy != 0) helper.assertTrue(Arrays.stream(out).allMatch(v -> v == -1), "Nested call overwrote scratch");
        else helper.assertTrue(Arrays.equals(expected, out), "Wrong thread-local encoding " + c);
        helper.assertTrue(tracked.fellesopt$rawExposed() == (c == Case.ALIAS), "WG-7 altered alias status " + c);
        return c + " entries=" + first.size() + " checked=4096 snapshot=" + copy + " expectedUniform=" + uniform;
    }
}
