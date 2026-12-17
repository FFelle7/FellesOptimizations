package dev.felle.optimizations.mixin.server.worldgen;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.sim.worldgen.FastClimateParameterList;
import dev.felle.optimizations.sim.worldgen.FastClimateTree;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import java.lang.reflect.Field;
import net.minecraft.world.level.biome.Climate;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Replaces the standard 1-arg {@link Climate.ParameterList#findValueIndex(Climate.TargetPoint)} lookup with
 * {@link FastClimateTree} (WG-8), eliminating per-query {@code long[7]} allocations and 7-way {@code Parameter}
 * pointer chasing while preserving 100% bit-exact biome selection.
 */
@Mixin(Climate.ParameterList.class)
public abstract class FastClimateParameterListMixin<T> implements FastClimateParameterList<T> {
    @Unique private volatile FastClimateTree<T> fellesopt$fastTree;
    @Unique private volatile boolean fellesopt$initAttempted;

    @Unique private static volatile Field fellesopt$indexField;
    @Unique private static volatile Field fellesopt$rootField;
    @Unique private static volatile Field fellesopt$paramSpaceField;
    @Unique private static volatile Field fellesopt$childrenField;
    @Unique private static volatile Field fellesopt$leafValueField;
    @Unique private static volatile Class<?> fellesopt$subTreeClass;
    @Unique private static volatile boolean fellesopt$reflectInit;

    @Unique
    private static void fellesopt$initReflect() {
        if (fellesopt$reflectInit) return;
        synchronized (FastClimateParameterListMixin.class) {
            if (fellesopt$reflectInit) return;
            try {
                Field idx = Climate.ParameterList.class.getDeclaredField("index");
                idx.setAccessible(true);
                Class<?> rtreeClass = Class.forName("net.minecraft.world.level.biome.Climate$RTree");
                Field root = rtreeClass.getDeclaredField("root");
                root.setAccessible(true);
                Class<?> nodeClass = Class.forName("net.minecraft.world.level.biome.Climate$RTree$Node");
                Field ps = nodeClass.getDeclaredField("parameterSpace");
                ps.setAccessible(true);
                Class<?> subClass = Class.forName("net.minecraft.world.level.biome.Climate$RTree$SubTree");
                Field kids = subClass.getDeclaredField("children");
                kids.setAccessible(true);
                Class<?> leafClass = Class.forName("net.minecraft.world.level.biome.Climate$RTree$Leaf");
                Field val = leafClass.getDeclaredField("value");
                val.setAccessible(true);
                fellesopt$indexField = idx;
                fellesopt$rootField = root;
                fellesopt$paramSpaceField = ps;
                fellesopt$childrenField = kids;
                fellesopt$leafValueField = val;
                fellesopt$subTreeClass = subClass;
            } catch (Throwable ignored) {
                fellesopt$rootField = null;
            }
            fellesopt$reflectInit = true;
        }
    }

    @Override
    public FastClimateTree<T> fellesopt$getFastTree() {
        return fellesopt$getOrBuildTree();
    }

    @Unique
    @SuppressWarnings("unchecked")
    private FastClimateTree<T> fellesopt$getOrBuildTree() {
        FastClimateTree<T> tree = this.fellesopt$fastTree;
        if (tree != null) return tree;
        // Publication can finish between these two volatile reads. Completion
        // makes the published tree visible only to a subsequent read.
        if (this.fellesopt$initAttempted) return this.fellesopt$fastTree;
        synchronized (this) {
            if (this.fellesopt$initAttempted) return this.fellesopt$fastTree;
            fellesopt$initReflect();
            if (fellesopt$rootField == null || fellesopt$indexField == null) {
                this.fellesopt$initAttempted = true;
                return null;
            }
            try {
                Object indexObj = fellesopt$indexField.get(this);
                if (indexObj == null) {
                    this.fellesopt$initAttempted = true;
                    return null;
                }
                Object root = fellesopt$rootField.get(indexObj);
                tree = FastClimateTree.build(root, new FastClimateTree.NodeReader<Object, T>() {
                    @Override
                    public Climate.Parameter[] parameterSpace(Object node) {
                        try {
                            return (Climate.Parameter[]) fellesopt$paramSpaceField.get(node);
                        } catch (IllegalAccessException e) {
                            return null;
                        }
                    }

                    @Override
                    public Object[] childrenOrNull(Object node) {
                        if (!fellesopt$subTreeClass.isInstance(node)) return null;
                        try {
                            return (Object[]) fellesopt$childrenField.get(node);
                        } catch (IllegalAccessException e) {
                            return null;
                        }
                    }

                    @Override
                    public T leafValue(Object node) {
                        try {
                            return (T) fellesopt$leafValueField.get(node);
                        } catch (IllegalAccessException e) {
                            return null;
                        }
                    }
                });
                this.fellesopt$fastTree = tree;
            } catch (Throwable ignored) {
                this.fellesopt$fastTree = null;
            }
            this.fellesopt$initAttempted = true;
            return this.fellesopt$fastTree;
        }
    }

    @WrapMethod(method = "findValueIndex(Lnet/minecraft/world/level/biome/Climate$TargetPoint;)Ljava/lang/Object;")
    private T fellesopt$fastFindValueIndex(Climate.TargetPoint target, Operation<T> original) {
        if (!WorldgenOptimizations.isRuntimeEnabled()) {
            return original.call(target);
        }
        FastClimateTree<T> tree = fellesopt$getOrBuildTree();
        if (tree == null) {
            return original.call(target);
        }
        return tree.search(target);
    }
}
