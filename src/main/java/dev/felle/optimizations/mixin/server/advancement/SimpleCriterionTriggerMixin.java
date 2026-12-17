package dev.felle.optimizations.mixin.server.advancement;

import dev.felle.optimizations.sim.AdvancementTriggerIndex;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.advancements.predicates.entity.EntityPredicate;
import net.minecraft.advancements.triggers.CriterionTrigger;
import net.minecraft.advancements.triggers.SimpleCriterionTrigger;
import net.minecraft.core.Holder;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

/**
 * Defers {@link EntityPredicate#createContext} in {@link SimpleCriterionTrigger#trigger} until a listener
 * actually matches {@code testTrigger} and specifies a non-empty {@code player()} condition.
 */
@Mixin(SimpleCriterionTrigger.class)
public abstract class SimpleCriterionTriggerMixin<T extends SimpleCriterionTrigger.SimpleInstance> {
    /**
     * @author FellesOptimizations
     * @reason Lazily allocate LootContext only when a matching listener actually checks player().
     */
    @Overwrite
    protected void trigger(ServerPlayer player, Predicate<T> testTrigger) {
        PlayerAdvancements advancements = player.getAdvancements();
        @SuppressWarnings("unchecked")
        Map<PlayerAdvancements.TriggerInstanceKey, T> map =
                advancements.getTriggerMapForType((CriterionTrigger<T>) (Object) this);
        if (map == null || map.isEmpty()) {
            return;
        }
        LootContext lootContext = null;
        List<PlayerAdvancements.TriggerInstanceKey> awarded = null;
        for (Map.Entry<PlayerAdvancements.TriggerInstanceKey, T> entry : map.entrySet()) {
            T instance = entry.getValue();
            if (!testTrigger.test(instance)) {
                continue;
            }
            Optional<Holder<LootItemCondition>> playerPred = instance.player();
            if (playerPred.isPresent()) {
                if (lootContext == null) {
                    lootContext = EntityPredicate.createContext(player, player);
                }
                if (!playerPred.get().value().test(lootContext)) {
                    continue;
                }
            }
            if (awarded == null) {
                awarded = new ArrayList<>();
            }
            awarded.add(entry.getKey());
        }
        if (lootContext == null) {
            AdvancementTriggerIndex.recordLazyContextSkip();
        }
        if (awarded != null) {
            for (int i = 0, n = awarded.size(); i < n; i++) {
                PlayerAdvancements.TriggerInstanceKey key = awarded.get(i);
                advancements.award(key.advancement(), key.criterion());
            }
        }
    }
}
