package dev.felle.optimizations.culling;

import static dev.felle.optimizations.TestSupport.check;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.felle.optimizations.TestSupport;
import java.util.Arrays;
import java.util.Random;

/** Pure logic behind sign text culling and the entity budget. */
public final class CullingLogicTests {
    public static void main(String[] args) {
        TestSupport t = new TestSupport("CullingLogic");

        t.test("name-only submit restores the parent pose after nested renderer failures", () -> {
            PoseStack poses = new PoseStack();
            poses.pushPose();
            poses.translate(4, 5, 6);
            PoseStack.Pose parent = poses.last();
            var failure = new IllegalStateException("name display failed");
            int[] calls = {0};
            for (int depth : new int[]{-1, 0, 1, 2}) {
                try {
                    EntityCulling.submitNameOnly((state, stack, collector, camera) -> {
                        calls[0]++;
                        check(stack == poses && stack.last() != parent, "isolated name pose");
                        check(stack.last().pose().m30() == 5 && stack.last().pose().m31() == 7
                                && stack.last().pose().m32() == 9, "translated pose");
                        for (int i = 0; i < depth; i++) stack.pushPose();
                        if (depth >= 0) throw failure;
                    }, null, poses, null, null, 1, 2, 3);
                    check(depth < 0, "renderer failure swallowed");
                } catch (IllegalStateException thrown) {
                    check(thrown == failure && depth >= 0, "preserve failure for dispatcher");
                }
                check(poses.last() == parent && parent.pose().m30() == 4 && parent.pose().m31() == 5
                        && parent.pose().m32() == 6, "restore parent before fallback");
            }
            check(calls[0] == 4, "one renderer call per submit");
            poses.popPose();
            check(poses.isEmpty(), "preserve caller depth");
        });

        t.test("sign sides agree with vanilla's front/back rule wherever a side is dropped", () -> {
            Random random = new Random(26_3L);
            int dropped = 0;
            for (int i = 0; i < 200_000; i++) {
                float yRot = random.nextInt(16) * 22.5f;
                double dx = (random.nextDouble() - 0.5) * 40, dy = (random.nextDouble() - 0.5) * 40, dz = (random.nextDouble() - 0.5) * 40;
                int side = SignSides.hiddenSide(dx, dy, dz, yRot);
                if (side == SignSides.NONE) continue;
                dropped++;
                boolean vanillaFront = vanillaFacingFront(dx, dz, yRot);
                // Camera on the front side -> the back text is the hidden one, and the other way round.
                check(side == (vanillaFront ? SignSides.BACK : SignSides.FRONT),
                    "disagrees with vanilla at " + dx + "," + dy + "," + dz + " rot " + yRot);
            }
            check(dropped > 50_000, "most positions should drop a side: " + dropped);
        });

        t.test("sign sides: close to the board plane or at a grazing angle nothing is dropped", () -> {
            check(SignSides.hiddenSide(0, 0, 0.2, 0) == SignSides.NONE, "too close to the plane");
            check(SignSides.hiddenSide(5, 0, 0.5, 0) == SignSides.NONE, "grazing angle");
            check(SignSides.hiddenSide(0, 20, 1, 0) == SignSides.NONE, "far above, steep angle");
            check(SignSides.hiddenSide(0, 0, 5, 0) == SignSides.BACK, "straight in front: back hidden");
            check(SignSides.hiddenSide(0, 0, -5, 0) == SignSides.FRONT, "straight behind: front hidden");
            check(SignSides.hiddenSide(-5, 0, 0, 90) == SignSides.BACK, "rotation 90 faces west");
            check(SignSides.hiddenSide(0, 0, -5, 180) == SignSides.BACK, "rotation 180 faces north");
        });

        t.test("sign sides: inside the cone the line to the far text crosses the board", () -> {
            // Board: half thickness 1/24, text 0.0467 off centre, text within +-0.47 of the centre laterally.
            Random random = new Random(7);
            for (int i = 0; i < 100_000; i++) {
                double along = 0.3 + random.nextDouble() * 60, lateral = (random.nextDouble() * 2 - 1) * along * 1.8;
                double vertical = (random.nextDouble() * 2 - 1) * along * 1.8;
                if (SignSides.hiddenSide(lateral, vertical, along, 0) != SignSides.BACK) continue;
                double textDepth = -0.0467, backFace = -1.0 / 24;
                double tx = (random.nextDouble() * 2 - 1) * 0.47, ty = (random.nextDouble() * 2 - 1) * 0.2;
                double f = (backFace - textDepth) / (along - textDepth);
                double crossX = tx + (lateral - tx) * f, crossY = ty + (vertical - ty) * f;
                check(Math.abs(crossX) <= 0.5 && Math.abs(crossY) <= 0.25 + 1e-9,
                    "line of sight leaves the board at " + crossX + "," + crossY + " for camera " + lateral + "," + vertical + "," + along);
            }
        });

        t.test("budget: k-th smallest matches sorting", () -> {
            Random random = new Random(42);
            for (int round = 0; round < 2000; round++) {
                int n = 1 + random.nextInt(300);
                double[] values = new double[n];
                for (int i = 0; i < n; i++) values[i] = random.nextInt(50) + random.nextDouble();
                double[] sorted = values.clone();
                Arrays.sort(sorted);
                int k = 1 + random.nextInt(n + 5);
                double got = BudgetSelect.kthSmallest(values, n, k);
                double want = k >= n ? Double.POSITIVE_INFINITY : sorted[k - 1];
                check(got == want, "n=" + n + " k=" + k + " got " + got + " want " + want);
            }
        });

        t.test("budget: everything fits when there are no more candidates than the budget", () -> {
            check(BudgetSelect.kthSmallest(new double[] {3, 1, 2}, 3, 3) == Double.POSITIVE_INFINITY, "exactly the budget");
            check(BudgetSelect.kthSmallest(new double[0], 0, 5) == Double.POSITIVE_INFINITY, "empty");
            check(BudgetSelect.kthSmallest(new double[] {5, 5, 5, 5}, 4, 2) == 5, "ties");
        });

        t.test("entities with no box of their own are never judged by where that box is", () -> {
            check(EntityCulling.degenerateBox(new net.minecraft.world.phys.AABB(3, 4, 5, 3, 4, 5)), "a point has no box");
            check(EntityCulling.degenerateBox(new net.minecraft.world.phys.AABB(0, 0, 0, 0.0005, 0.0005, 0.0005)), "a speck has none either");
            check(!EntityCulling.degenerateBox(new net.minecraft.world.phys.AABB(0, 0, 0, 0.25, 0.25, 0.25)), "an item-sized box is a box");
            check(!EntityCulling.degenerateBox(new net.minecraft.world.phys.AABB(0, 0, 0, 0.5, 0, 0.5)), "a flat one is still a box");
        });
        t.finish();
    }

    /** Vanilla 26.3 {@code SignBlockEntity.getSlotPlayerIsFacing}, with the camera instead of the player. */
    private static boolean vanillaFacingFront(double xd, double zd, float signYRot) {
        float playerYRot = (float) (Math.atan2(zd, xd) * 180.0F / (float) Math.PI) - 90.0F;
        float diff = Math.abs(wrapDegrees(signYRot - playerYRot));
        return diff <= 90.0F;
    }

    private static float wrapDegrees(float degrees) {
        float f = degrees % 360.0F;
        if (f >= 180.0F) f -= 360.0F;
        if (f < -180.0F) f += 360.0F;
        return f;
    }
}
