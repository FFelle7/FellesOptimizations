package dev.felle.optimizations.sim;

import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.advancements.predicates.entity.EntityPredicate;
import net.minecraft.advancements.predicates.ItemPredicate;
import net.minecraft.advancements.triggers.InventoryChangeTrigger;
import net.minecraft.advancements.triggers.RecipeUnlockedTrigger;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;

/**
 * Exact, lossless per-player listener indexes for vanilla's two highest-fanout advancement triggers
 * ({@link RecipeUnlockedTrigger} and {@link InventoryChangeTrigger}), which otherwise scan ~1,200 registered
 * recipe/item listeners linearly on every single recipe unlock or inventory slot change.
 *
 * <p>Every listener is partitioned into either its exact matching key(s) or a small fallback list, and every
 * lookup verifies {@code expectedSize == activeMap.size()} before using the index so even external mutations
 * to {@link PlayerAdvancements#getTriggerMapForType} cannot desynchronize results.
 */
public final class AdvancementTriggerIndex {
    private static final int MAX_RECIPE_KEYS_PER_LISTENER = 8;
    private static final int MAX_ITEMS_PER_LISTENER = 64;

    private static final LongAdder RECIPE_INDEXED_CALLS = new LongAdder();
    private static final LongAdder INVENTORY_INDEXED_CALLS = new LongAdder();
    private static final LongAdder LAZY_CONTEXT_SKIPS = new LongAdder();
    private static final LongAdder INDEX_REBUILDS = new LongAdder();

    private AdvancementTriggerIndex() {}

    public static void recordLazyContextSkip() {
        LAZY_CONTEXT_SKIPS.increment();
    }

    public static long recipeIndexedCalls() {
        return RECIPE_INDEXED_CALLS.sum();
    }

    public static long inventoryIndexedCalls() {
        return INVENTORY_INDEXED_CALLS.sum();
    }

    public static long lazyContextSkips() {
        return LAZY_CONTEXT_SKIPS.sum();
    }

    public static Map<String, Object> health() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("recipeIndexedCalls", RECIPE_INDEXED_CALLS.sum());
        out.put("inventoryIndexedCalls", INVENTORY_INDEXED_CALLS.sum());
        out.put("lazyContextSkips", LAZY_CONTEXT_SKIPS.sum());
        out.put("indexRebuilds", INDEX_REBUILDS.sum());
        return out;
    }

    public interface Indexed {
        void fellesopt$triggerRecipeUnlocked(ServerPlayer player, RecipeHolder<?> recipe);
        void fellesopt$triggerInventoryChanged(ServerPlayer player, Inventory inventory, ItemStack stack);
    }

    public record Entry<T>(PlayerAdvancements.TriggerInstanceKey key, T instance) {}

    public static final class RecipeIndex {
        private final Object2ObjectOpenHashMap<ResourceKey<Recipe<?>>, Object> byKey;
        private final ArrayList<Entry<RecipeUnlockedTrigger.TriggerInstance>> fallback = new ArrayList<>(4);
        public int expectedSize;

        private RecipeIndex(int initialCapacity) {
            this.byKey = new Object2ObjectOpenHashMap<>(Math.max(16, initialCapacity));
        }

        public static RecipeIndex build(
                Map<PlayerAdvancements.TriggerInstanceKey, RecipeUnlockedTrigger.TriggerInstance> activeMap) {
            INDEX_REBUILDS.increment();
            RecipeIndex index = new RecipeIndex(activeMap.size());
            index.expectedSize = activeMap.size();
            for (Map.Entry<PlayerAdvancements.TriggerInstanceKey, RecipeUnlockedTrigger.TriggerInstance> e : activeMap.entrySet()) {
                index.addEntry(e.getKey(), e.getValue());
            }
            return index;
        }

        private void addEntry(PlayerAdvancements.TriggerInstanceKey key, RecipeUnlockedTrigger.TriggerInstance inst) {
            Entry<RecipeUnlockedTrigger.TriggerInstance> entry = new Entry<>(key, inst);
            HolderSet<Recipe<?>> recipes = inst.recipes();
            if (!recipes.isBound()) {
                this.fallback.add(entry);
                return;
            }
            int size = recipes.size();
            if (size == 0) {
                return; // Empty HolderSet can never match any recipe.
            }
            if (size > MAX_RECIPE_KEYS_PER_LISTENER) {
                this.fallback.add(entry);
                return;
            }
            for (int i = 0; i < size; i++) {
                if (recipes.get(i).unwrapKey().isEmpty()) {
                    this.fallback.add(entry);
                    return;
                }
            }
            for (int i = 0; i < size; i++) {
                ResourceKey<Recipe<?>> rKey = recipes.get(i).unwrapKey().get();
                putBucket(this.byKey, rKey, entry);
            }
        }

        public void remove(PlayerAdvancements.TriggerInstanceKey key, RecipeUnlockedTrigger.TriggerInstance inst) {
            HolderSet<Recipe<?>> recipes = inst.recipes();
            if (!recipes.isBound()) {
                removeFromList(this.fallback, key);
                this.expectedSize--;
                return;
            }
            int size = recipes.size();
            if (size == 0) {
                this.expectedSize--;
                return;
            }
            if (size > MAX_RECIPE_KEYS_PER_LISTENER) {
                removeFromList(this.fallback, key);
                this.expectedSize--;
                return;
            }
            boolean allKeyed = true;
            for (int i = 0; i < size; i++) {
                if (recipes.get(i).unwrapKey().isEmpty()) {
                    allKeyed = false;
                    break;
                }
            }
            if (!allKeyed) {
                removeFromList(this.fallback, key);
            } else {
                for (int i = 0; i < size; i++) {
                    removeBucket(this.byKey, recipes.get(i).unwrapKey().get(), key);
                }
            }
            this.expectedSize--;
        }

        public void dispatch(PlayerAdvancements advancements, ServerPlayer player, RecipeHolder<?> recipe) {
            RECIPE_INDEXED_CALLS.increment();
            Object bucket = this.byKey.get(recipe.id());
            boolean hasFallback = !this.fallback.isEmpty();
            if (bucket == null && !hasFallback) {
                LAZY_CONTEXT_SKIPS.increment();
                return;
            }
            LootContext lootContext = null;
            ArrayList<PlayerAdvancements.TriggerInstanceKey> awarded = null;
            if (bucket instanceof Entry<?> singleRaw) {
                @SuppressWarnings("unchecked")
                Entry<RecipeUnlockedTrigger.TriggerInstance> entry = (Entry<RecipeUnlockedTrigger.TriggerInstance>) singleRaw;
                if (entry.instance.matches(recipe)) {
                    Optional<Holder<LootItemCondition>> cond = entry.instance.player();
                    boolean pass = true;
                    if (cond.isPresent()) {
                        lootContext = EntityPredicate.createContext(player, player);
                        pass = cond.get().value().test(lootContext);
                    }
                    if (pass) {
                        awarded = new ArrayList<>(2);
                        awarded.add(entry.key);
                    }
                }
            } else if (bucket instanceof ArrayList<?> list) {
                for (int i = 0, n = list.size(); i < n; i++) {
                    @SuppressWarnings("unchecked")
                    Entry<RecipeUnlockedTrigger.TriggerInstance> entry = (Entry<RecipeUnlockedTrigger.TriggerInstance>) list.get(i);
                    if (!entry.instance.matches(recipe)) continue;
                    Optional<Holder<LootItemCondition>> cond = entry.instance.player();
                    if (cond.isPresent()) {
                        if (lootContext == null) lootContext = EntityPredicate.createContext(player, player);
                        if (!cond.get().value().test(lootContext)) continue;
                    }
                    if (awarded == null) awarded = new ArrayList<>(4);
                    awarded.add(entry.key);
                }
            }
            if (hasFallback) {
                for (int i = 0, n = this.fallback.size(); i < n; i++) {
                    Entry<RecipeUnlockedTrigger.TriggerInstance> entry = this.fallback.get(i);
                    if (!entry.instance.matches(recipe)) continue;
                    Optional<Holder<LootItemCondition>> cond = entry.instance.player();
                    if (cond.isPresent()) {
                        if (lootContext == null) lootContext = EntityPredicate.createContext(player, player);
                        if (!cond.get().value().test(lootContext)) continue;
                    }
                    if (awarded == null) awarded = new ArrayList<>(4);
                    awarded.add(entry.key);
                }
            }
            if (lootContext == null) {
                LAZY_CONTEXT_SKIPS.increment();
            }
            if (awarded != null) {
                for (int i = 0, n = awarded.size(); i < n; i++) {
                    PlayerAdvancements.TriggerInstanceKey key = awarded.get(i);
                    advancements.award(key.advancement(), key.criterion());
                }
            }
        }
    }

    public static final class InventoryIndex {
        private final Reference2ObjectOpenHashMap<Item, Object> byItem;
        private final ArrayList<Entry<InventoryChangeTrigger.TriggerInstance>> fallback = new ArrayList<>(8);
        public int expectedSize;

        private InventoryIndex(int initialCapacity) {
            this.byItem = new Reference2ObjectOpenHashMap<>(Math.max(16, initialCapacity));
        }

        public static InventoryIndex build(
                Map<PlayerAdvancements.TriggerInstanceKey, InventoryChangeTrigger.TriggerInstance> activeMap) {
            INDEX_REBUILDS.increment();
            InventoryIndex index = new InventoryIndex(activeMap.size());
            index.expectedSize = activeMap.size();
            for (Map.Entry<PlayerAdvancements.TriggerInstanceKey, InventoryChangeTrigger.TriggerInstance> e : activeMap.entrySet()) {
                index.addEntry(e.getKey(), e.getValue());
            }
            return index;
        }

        private void addEntry(PlayerAdvancements.TriggerInstanceKey key, InventoryChangeTrigger.TriggerInstance inst) {
            Entry<InventoryChangeTrigger.TriggerInstance> entry = new Entry<>(key, inst);
            List<ItemPredicate> items = inst.items();
            if (items.size() != 1) {
                this.fallback.add(entry);
                return;
            }
            Optional<HolderSet<Item>> optSet = items.get(0).items();
            if (optSet.isEmpty()) {
                this.fallback.add(entry);
                return;
            }
            HolderSet<Item> set = optSet.get();
            if (!set.isBound()) {
                this.fallback.add(entry);
                return;
            }
            int size = set.size();
            if (size == 0) {
                return; // Empty HolderSet can never match any ItemStack.
            }
            if (size > MAX_ITEMS_PER_LISTENER) {
                this.fallback.add(entry);
                return;
            }
            for (int i = 0; i < size; i++) {
                putBucket(this.byItem, set.get(i).value(), entry);
            }
        }

        public void remove(PlayerAdvancements.TriggerInstanceKey key, InventoryChangeTrigger.TriggerInstance inst) {
            List<ItemPredicate> items = inst.items();
            if (items.size() == 1) {
                Optional<HolderSet<Item>> optSet = items.get(0).items();
                if (optSet.isPresent()) {
                    HolderSet<Item> set = optSet.get();
                    if (set.isBound()) {
                        int size = set.size();
                        if (size == 0) {
                            this.expectedSize--;
                            return;
                        }
                        if (size <= MAX_ITEMS_PER_LISTENER) {
                            for (int i = 0; i < size; i++) {
                                removeBucket(this.byItem, set.get(i).value(), key);
                            }
                            this.expectedSize--;
                            return;
                        }
                    }
                }
            }
            removeFromList(this.fallback, key);
            this.expectedSize--;
        }

        public void dispatch(PlayerAdvancements advancements, ServerPlayer player, Inventory inventory, ItemStack changedStack) {
            INVENTORY_INDEXED_CALLS.increment();
            Object bucket = changedStack.isEmpty() ? null : this.byItem.get(changedStack.getItem());
            boolean hasFallback = !this.fallback.isEmpty();
            if (bucket == null && !hasFallback) {
                LAZY_CONTEXT_SKIPS.increment();
                return;
            }
            int full = 0;
            int empty = 0;
            int occupied = 0;
            for (int i = 0, sz = inventory.getContainerSize(); i < sz; i++) {
                ItemStack slotStack = inventory.getItem(i);
                if (slotStack.isEmpty()) {
                    empty++;
                } else {
                    occupied++;
                    if (slotStack.getCount() >= slotStack.getMaxStackSize()) {
                        full++;
                    }
                }
            }

            LootContext lootContext = null;
            ArrayList<PlayerAdvancements.TriggerInstanceKey> awarded = null;
            if (bucket instanceof Entry<?> singleRaw) {
                @SuppressWarnings("unchecked")
                Entry<InventoryChangeTrigger.TriggerInstance> entry = (Entry<InventoryChangeTrigger.TriggerInstance>) singleRaw;
                if (entry.instance.matches(inventory, changedStack, full, empty, occupied)) {
                    Optional<Holder<LootItemCondition>> cond = entry.instance.player();
                    boolean pass = true;
                    if (cond.isPresent()) {
                        lootContext = EntityPredicate.createContext(player, player);
                        pass = cond.get().value().test(lootContext);
                    }
                    if (pass) {
                        awarded = new ArrayList<>(2);
                        awarded.add(entry.key);
                    }
                }
            } else if (bucket instanceof ArrayList<?> list) {
                for (int i = 0, n = list.size(); i < n; i++) {
                    @SuppressWarnings("unchecked")
                    Entry<InventoryChangeTrigger.TriggerInstance> entry = (Entry<InventoryChangeTrigger.TriggerInstance>) list.get(i);
                    if (!entry.instance.matches(inventory, changedStack, full, empty, occupied)) continue;
                    Optional<Holder<LootItemCondition>> cond = entry.instance.player();
                    if (cond.isPresent()) {
                        if (lootContext == null) lootContext = EntityPredicate.createContext(player, player);
                        if (!cond.get().value().test(lootContext)) continue;
                    }
                    if (awarded == null) awarded = new ArrayList<>(4);
                    awarded.add(entry.key);
                }
            }
            if (hasFallback) {
                for (int i = 0, n = this.fallback.size(); i < n; i++) {
                    Entry<InventoryChangeTrigger.TriggerInstance> entry = this.fallback.get(i);
                    if (!entry.instance.matches(inventory, changedStack, full, empty, occupied)) continue;
                    Optional<Holder<LootItemCondition>> cond = entry.instance.player();
                    if (cond.isPresent()) {
                        if (lootContext == null) lootContext = EntityPredicate.createContext(player, player);
                        if (!cond.get().value().test(lootContext)) continue;
                    }
                    if (awarded == null) awarded = new ArrayList<>(4);
                    awarded.add(entry.key);
                }
            }
            if (lootContext == null) {
                LAZY_CONTEXT_SKIPS.increment();
            }
            if (awarded != null) {
                for (int i = 0, n = awarded.size(); i < n; i++) {
                    PlayerAdvancements.TriggerInstanceKey key = awarded.get(i);
                    advancements.award(key.advancement(), key.criterion());
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <K, T> void putBucket(Map<K, Object> map, K key, Entry<T> entry) {
        Object existing = map.get(key);
        if (existing == null) {
            map.put(key, entry);
            return;
        }
        if (existing instanceof Entry<?> single) {
            if (single.key.equals(entry.key)) return;
            ArrayList<Entry<T>> list = new ArrayList<>(2);
            list.add((Entry<T>) single);
            list.add(entry);
            map.put(key, list);
            return;
        }
        ArrayList<Entry<T>> list = (ArrayList<Entry<T>>) existing;
        for (int i = 0, n = list.size(); i < n; i++) {
            if (list.get(i).key.equals(entry.key)) return;
        }
        list.add(entry);
    }

    @SuppressWarnings("unchecked")
    private static <K, T> void removeBucket(Map<K, Object> map, K key, PlayerAdvancements.TriggerInstanceKey targetKey) {
        Object existing = map.get(key);
        if (existing == null) return;
        if (existing instanceof Entry<?> single) {
            if (single.key.equals(targetKey)) {
                map.remove(key);
            }
            return;
        }
        ArrayList<Entry<T>> list = (ArrayList<Entry<T>>) existing;
        removeFromList(list, targetKey);
        if (list.isEmpty()) {
            map.remove(key);
        } else if (list.size() == 1) {
            map.put(key, list.get(0));
        }
    }

    private static <T> void removeFromList(ArrayList<Entry<T>> list, PlayerAdvancements.TriggerInstanceKey targetKey) {
        for (int i = 0, n = list.size(); i < n; i++) {
            if (list.get(i).key.equals(targetKey)) {
                int last = n - 1;
                if (i != last) {
                    list.set(i, list.get(last));
                }
                list.remove(last);
                return;
            }
        }
    }
}
