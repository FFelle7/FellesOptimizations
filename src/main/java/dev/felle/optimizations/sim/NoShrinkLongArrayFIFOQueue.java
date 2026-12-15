package dev.felle.optimizations.sim;

import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import java.util.NoSuchElementException;

/**
 * Bounded non-shrinking {@link LongArrayFIFOQueue} for {@code LightEngine}'s {@code decreaseQueue} and
 * {@code increaseQueue}.
 *
 * <p>JFR profiling of Cycle 7 worldgen revealed that fastutil's default {@code LongArrayFIFOQueue} allocated
 * 2,367 MiB (3.96% of all JVM allocations) in 34 seconds by repeatedly expanding from 4 -> 16,384 longs and
 * immediately shrinking back to 4 longs via {@code reduce()} on every single light-engine drain.
 *
 * <p>This subclass preserves exact FIFO semantics and growth behavior while suppressing mid-drain shrinking.
 * Retained memory is strictly bounded: if an extreme spike expands past {@link #MAX_RETAINED_CAPACITY} (32,768 longs
 * = 256 KiB), the backing array is reset to {@link #MAX_RETAINED_CAPACITY} once the queue drains completely.
 */
public final class NoShrinkLongArrayFIFOQueue extends LongArrayFIFOQueue {
    public static final int DEFAULT_INITIAL_CAPACITY = 2048;
    public static final int MAX_RETAINED_CAPACITY = 32_768;

    public NoShrinkLongArrayFIFOQueue() {
        super(DEFAULT_INITIAL_CAPACITY);
    }

    public NoShrinkLongArrayFIFOQueue(int initialCapacity) {
        super(Math.max(4, initialCapacity));
    }

    @Override
    public long dequeueLong() {
        if (start == end) {
            throw new NoSuchElementException();
        }
        final long t = array[start];
        if (++start == length) {
            start = 0;
        }
        releaseOversizedBufferOnDrain();
        return t;
    }

    @Override
    public long dequeueLastLong() {
        if (start == end) {
            throw new NoSuchElementException();
        }
        if (end == 0) {
            end = length;
        }
        final long t = array[--end];
        releaseOversizedBufferOnDrain();
        return t;
    }

    @Override
    public void clear() {
        super.clear();
        releaseOversizedBufferOnDrain();
    }

    private void releaseOversizedBufferOnDrain() {
        if (start == end && length > MAX_RETAINED_CAPACITY) {
            array = new long[MAX_RETAINED_CAPACITY];
            length = MAX_RETAINED_CAPACITY;
            start = 0;
            end = 0;
        }
    }
}
