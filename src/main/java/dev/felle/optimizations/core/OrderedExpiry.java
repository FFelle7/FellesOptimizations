package dev.felle.optimizations.core;

import java.util.Collection;
import java.util.function.Predicate;

/** Only for ascending expiry order and a pure expiry predicate. No state outlives the source map. */
public final class OrderedExpiry {
    private OrderedExpiry() {}

    public static <T> int drain(Collection<T> ordered, Predicate<? super T> expired) {
        int count = 0;
        var it = ordered.iterator();
        while (it.hasNext() && expired.test(it.next())) {
            it.remove();
            count++;
        }
        return count;
    }

    // The host compares time > lastUsed + 5 seconds using signed arithmetic.
    public static boolean safe(long now) {
        return now >= 0 && now < Long.MAX_VALUE - 5_000_000_000L;
    }
}
