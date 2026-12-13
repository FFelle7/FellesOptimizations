package dev.felle.optimizations.smoke.audit;

import java.util.Arrays;
import java.util.Locale;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.item.ItemStackRenderState.FoilType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.resources.model.geometry.BakedQuad;

/** Development-only counters. The render thread owns every preparation scope. */
public final class HumanoidRenderAudit {
    public enum Pass { WORLD, HAND, SCREEN, UNCLASSIFIED }

    private enum Group { PLAYER_SKIN, PLAYER_ARMOR, PLAYER_TRIM, PLAYER_GLINT, PLAYER_OUTLINE, AVATAR_OTHER, DECAL, OTHER }
    private enum Items { FIRST_PERSON, THIRD_PERSON, GROUND, OTHER }
    private enum ItemReject { FOIL, WRITER, MATERIAL_CHANGE, BLENDING, SORTING, TINT, EMISSION, ANIMATED }

    private static final PassCounters[] COUNTERS = Arrays.stream(Pass.values())
        .map(pass -> new PassCounters()).toArray(PassCounters[]::new);
    private static Pass nextPass;
    private static Frame current;
    private static long playerLayerSetup, playerLayerSetupNanos;

    private HumanoidRenderAudit() {}

    public static Pass identifyNextPass(Pass pass) {
        Pass previous = nextPass;
        nextPass = pass;
        return previous;
    }

    public static Frame beginPreparation() {
        Frame previous = current;
        Pass pass = nextPass == null ? Pass.UNCLASSIFIED : nextPass;
        nextPass = null;
        current = new Frame(COUNTERS[pass.ordinal()]);
        current.counters.preparations++;
        return previous;
    }

    public static void endPreparation(Frame previous, long nanos) {
        current.counters.preparationNanos += nanos;
        current = previous;
    }

    public static int model(ModelFeatureRenderer.Submit<?> submit) {
        if (current == null) return -1;
        int previous = current.activeGroup;
        current.activeGroup = group(submit).ordinal();
        current.group().submits++;
        return previous;
    }

    public static void endModel(int previous, long nanos) {
        if (current == null) return;
        current.group().prepareNanos += nanos;
        current.activeGroup = previous;
    }

    private static Group group(ModelFeatureRenderer.Submit<?> submit) {
        if (submit.sheetedDecalPose() != null) return Group.DECAL;
        if (submit.model().getClass() != PlayerModel.class || !(submit.state() instanceof AvatarRenderState)) {
            return submit.state() instanceof AvatarRenderState ? Group.AVATAR_OTHER : Group.OTHER;
        }
        var type = submit.renderType();
        if (type.isOutline()) return Group.PLAYER_OUTLINE;
        var pipeline = type.pipeline();
        if (pipeline == RenderPipelines.ARMOR_CUTOUT_NO_CULL_GLINT || type == RenderTypes.trimmedArmorGlint()) return Group.PLAYER_GLINT;
        if (pipeline == RenderPipelines.ARMOR_DECAL_CUTOUT_NO_CULL) return Group.PLAYER_TRIM;
        if (pipeline == RenderPipelines.ARMOR_CUTOUT_NO_CULL) {
            return submit.uvMapping() == null ? Group.PLAYER_ARMOR : Group.PLAYER_TRIM;
        }
        return pipeline == RenderPipelines.ENTITY_TRANSLUCENT || pipeline == RenderPipelines.ENTITY_CUTOUT
            || pipeline == RenderPipelines.ENTITY_TRANSLUCENT_CULL ? Group.PLAYER_SKIN : Group.AVATAR_OTHER;
    }

    public static void poseSetup(Model<?> model, Object state, long nanos) {
        if (current == null || current.activeGroup < 0) return;
        GroupCounters group = current.group();
        group.setup++;
        group.setupNanos += nanos;
        int repeats = current.poses.observe(model, state);
        if (model.getClass() != PlayerModel.class || !(state instanceof AvatarRenderState)) return;
        group.eligible++;
        if ((repeats & PoseReuseAudit.ADJACENT) != 0) group.adjacent++;
        if ((repeats & PoseReuseAudit.MODEL_LAST) != 0) group.modelLast++;
        if ((repeats & PoseReuseAudit.PAIR_SEEN) != 0) group.seen++;
        if ((repeats & PoseReuseAudit.CAPPED) != 0) group.capped++;
    }

    public static void layerSetup(Model<?> model, Object state, long nanos) {
        if (model.getClass() != PlayerModel.class || !(state instanceof AvatarRenderState)) return;
        playerLayerSetup++;
        playerLayerSetupNanos += nanos;
    }

    public static void part() {
        if (current != null && current.activeGroup >= 0) current.group().parts++;
    }

    public static void transform() {
        if (current != null && current.activeGroup >= 0) current.group().transforms++;
    }

    public static void compile(int cuboids) {
        if (current != null && current.activeGroup >= 0) {
            GroupCounters group = current.group();
            group.compiles++;
            group.cuboidCandidates += cuboids;
        }
    }

    public static void group(long nanos) {
        if (current != null) {
            current.counters.modelGroups++;
            current.counters.modelGroupNanos += nanos;
        }
    }

    public static ItemSample beginItem(ItemFeatureRenderer.Submit submit) {
        if (current == null) return null;
        ItemSample previous = current.activeItem;
        ItemSample sample = previous == null ? current.baseItem : new ItemSample();
        Items items = switch (submit.displayContext()) {
            case FIRST_PERSON_LEFT_HAND, FIRST_PERSON_RIGHT_HAND -> Items.FIRST_PERSON;
            case THIRD_PERSON_LEFT_HAND, THIRD_PERSON_RIGHT_HAND -> Items.THIRD_PERSON;
            case GROUND -> Items.GROUND;
            default -> Items.OTHER;
        };
        sample.counters = current.counters.items[items.ordinal()];
        sample.lastWriter = null;
        sample.singleMaterial = null;
        sample.rejection = null;
        sample.ordinaryWrites = 0;
        sample.potential = items == Items.THIRD_PERSON && current.counters == COUNTERS[Pass.WORLD.ordinal()];
        if (sample.potential && submit.foilType() != FoilType.NONE) sample.rejection = ItemReject.FOIL;
        sample.counters.submits++;
        int quadCount = submit.quads().size();
        sample.counters.inputQuads += quadCount;
        int domain = switch (submit.foilType()) {
            case NONE -> submit.displayContext().ordinal() * 2;
            case STANDARD -> submit.displayContext().ordinal() * 2 + 1;
            case SPECIAL -> -1;
        };
        switch (current.itemLists.observe(submit.quads(), domain)) {
            case FIRST_USE -> sample.counters.identityEligible++;
            case REPEAT -> {
                sample.counters.identityEligible++;
                sample.counters.identityRepeats++;
                sample.counters.repeatedInputQuads += quadCount;
            }
            case CAPPED -> sample.counters.identityCapped++;
            case EXCLUDED -> { }
        }
        current.activeItem = sample;
        return previous;
    }

    public static void itemWriter(RenderType renderType) {
        if (current == null || current.activeItem == null) return;
        ItemSample sample = current.activeItem;
        sample.counters.writerLookups++;
        if (sample.lastWriter != renderType || !renderType.canConsolidateConsecutiveGeometry()) sample.counters.writerRuns++;
        sample.lastWriter = renderType;
    }

    public static void ordinaryItemWrite(BakedQuad quad, boolean white) {
        if (current == null || current.activeItem == null) return;
        ItemSample sample = current.activeItem;
        sample.ordinaryWrites++;
        if (!sample.potential || sample.rejection != null) return;
        var material = quad.materialInfo();
        RenderType actual = sample.lastWriter;
        if (sample.singleMaterial == null) sample.singleMaterial = actual;
        if (actual == null || actual != material.itemRenderType()) sample.rejection = ItemReject.WRITER;
        else if (sample.singleMaterial != actual) sample.rejection = ItemReject.MATERIAL_CHANGE;
        else if (actual.hasBlending()) sample.rejection = ItemReject.BLENDING;
        else if (actual.sortOnUpload()) sample.rejection = ItemReject.SORTING;
        else if (!white) sample.rejection = ItemReject.TINT;
        else if (material.lightEmission() != 0) sample.rejection = ItemReject.EMISSION;
        else if (material.sprite().isAnimated()) sample.rejection = ItemReject.ANIMATED;
    }

    public static void endItem(ItemSample previous, long nanos) {
        if (current == null) return;
        ItemSample item = current.activeItem;
        item.counters.nanos += nanos;
        item.counters.ordinaryWrites += item.ordinaryWrites;
        if (item.rejection != null) {
            item.counters.rejections[item.rejection.ordinal()]++;
        } else if (item.potential && item.ordinaryWrites != 0) {
            item.counters.candidateSubmits++;
            item.counters.candidateWrites += item.ordinaryWrites;
            item.counters.candidateNanos += nanos;
        }
        item.lastWriter = null;
        item.singleMaterial = null;
        current.activeItem = previous;
    }

    public static void stagedVertices(int vertices) {
        if (current != null) current.counters.stagedVertices += vertices;
    }

    public static void stagedUpload(int vertexBytes, int indexBytes) {
        if (current == null) return;
        PassCounters pass = current.counters;
        pass.uploads++;
        pass.vertexBytes += vertexBytes;
        pass.indexBytes += indexBytes;
    }

    public static String reportAndReset() {
        if (!Boolean.getBoolean("fellesoptimizations.profile.modelAudit")) return "";
        StringBuilder text = new StringBuilder("""
            Humanoid render audit. Times are instrumented CPU wall time and nested. Residual time includes audit overhead.
            Identity counts describe upper bounds for same-preparation reuse. They do not prove state or output equality.
            """);
        text.append(String.format(Locale.ROOT, "LivingEntityRenderer player setup before submitting layers: %d calls, %.2f ms%n",
            playerLayerSetup, ms(playerLayerSetupNanos)));
        playerLayerSetup = playerLayerSetupNanos = 0;
        for (Pass pass : Pass.values()) {
            PassCounters counter = COUNTERS[pass.ordinal()];
            if (counter.preparations == 0) continue;
            long modelNanos = Arrays.stream(counter.groups).mapToLong(group -> group.prepareNanos).sum();
            text.append(String.format(Locale.ROOT,
                "%s preparations=%d prepare_ms=%.2f model_groups=%d model_group_ms=%.2f model_group_residual_ms=%.2f%n",
                pass, counter.preparations, ms(counter.preparationNanos), counter.modelGroups, ms(counter.modelGroupNanos),
                ms(counter.modelGroupNanos - modelNanos)));
            text.append(String.format(Locale.ROOT, "  Shared staged buffer: vertices=%d uploads=%d vertex_bytes=%d index_bytes=%d%n",
                counter.stagedVertices, counter.uploads, counter.vertexBytes, counter.indexBytes));
            for (Items items : Items.values()) {
                ItemCounters c = counter.items[items.ordinal()];
                if (c.submits == 0) continue;
                text.append(String.format(Locale.ROOT,
                    "  ITEMS_%s main_submits=%d main_ms=%.2f input_quads=%d writer_lookups=%d writer_runs_within_submits=%d immutable_identity_eligible=%d identity_repeats=%d repeated_input_quads=%d identity_capped=%d ordinary_writes=%d potential_single_material_submits=%d potential_single_material_writes=%d potential_single_material_main_ms=%.2f%n",
                    items, c.submits, ms(c.nanos), c.inputQuads, c.writerLookups, c.writerRuns, c.identityEligible,
                    c.identityRepeats, c.repeatedInputQuads, c.identityCapped, c.ordinaryWrites,
                    c.candidateSubmits, c.candidateWrites, ms(c.candidateNanos)));
                for (ItemReject reason : ItemReject.values()) {
                    if (c.rejections[reason.ordinal()] != 0) {
                        text.append(String.format(Locale.ROOT, "    FIRST_REJECTION_%s=%d%n",
                            reason, c.rejections[reason.ordinal()]));
                    }
                }
            }
            for (Group group : Group.values()) {
                GroupCounters c = counter.groups[group.ordinal()];
                if (c.submits == 0) continue;
                text.append(String.format(Locale.ROOT,
                    "  %s submits=%d prepare_model_ms=%.2f prepare_model_excluding_setup_ms=%.2f setup=%d setup_ms=%.2f parts=%d transforms=%d compiles=%d cuboid_candidates=%d eligible=%d adjacent=%d last_on_same_model=%d pair_seen=%d capped=%d%n",
                    group, c.submits, ms(c.prepareNanos), ms(c.prepareNanos - c.setupNanos), c.setup, ms(c.setupNanos),
                    c.parts, c.transforms, c.compiles, c.cuboidCandidates,
                    c.eligible, c.adjacent, c.modelLast, c.seen, c.capped));
            }
            COUNTERS[pass.ordinal()] = new PassCounters();
        }
        return text.toString();
    }

    private static double ms(long nanos) { return nanos / 1e6; }

    public static final class Frame {
        private final PassCounters counters;
        private final PoseReuseAudit poses = new PoseReuseAudit(4096);
        private final ItemListReuseAudit itemLists = new ItemListReuseAudit(2048);
        private final ItemSample baseItem = new ItemSample();
        private int activeGroup = -1;
        private ItemSample activeItem;

        private Frame(PassCounters counters) { this.counters = counters; }

        private GroupCounters group() { return counters.groups[activeGroup]; }
    }

    public static final class ItemSample {
        private ItemCounters counters;
        private RenderType lastWriter;
        private RenderType singleMaterial;
        private int ordinaryWrites;
        private boolean potential;
        private ItemReject rejection;
    }

    private static final class PassCounters {
        final GroupCounters[] groups = Arrays.stream(Group.values()).map(group -> new GroupCounters()).toArray(GroupCounters[]::new);
        final ItemCounters[] items = Arrays.stream(Items.values()).map(item -> new ItemCounters()).toArray(ItemCounters[]::new);
        long preparations, preparationNanos, modelGroups, modelGroupNanos;
        long stagedVertices, uploads, vertexBytes, indexBytes;
    }

    private static final class ItemCounters {
        long submits, nanos, inputQuads, writerLookups, writerRuns;
        long identityEligible, identityRepeats, repeatedInputQuads, identityCapped;
        long ordinaryWrites, candidateSubmits, candidateWrites, candidateNanos;
        final long[] rejections = new long[ItemReject.values().length];
    }

    private static final class GroupCounters {
        long submits, prepareNanos, setup, setupNanos, parts, transforms, compiles, cuboidCandidates;
        long eligible, adjacent, modelLast, seen, capped;
    }
}
