package dev.felle.optimizations.culling;

/** Pure helper for the entity budget: the k-th smallest value of an array prefix. No Minecraft classes. */
public final class BudgetSelect {
    private BudgetSelect() {}

    /**
     * Returns the {@code k}-th smallest (1-based) of {@code values[0..n)}, reordering that prefix; or
     * {@code Double.POSITIVE_INFINITY} when there are at most {@code k} values (everything fits in the budget).
     */
    public static double kthSmallest(double[] values, int n, int k) {
        if (k <= 0) return Double.NEGATIVE_INFINITY;
        if (n <= k) return Double.POSITIVE_INFINITY;
        int lo = 0, hi = n - 1, target = k - 1;
        while (lo < hi) {
            double pivot = values[(lo + hi) >>> 1];
            int i = lo, j = hi;
            while (i <= j) {
                while (values[i] < pivot) i++;
                while (values[j] > pivot) j--;
                if (i <= j) {
                    double tmp = values[i];
                    values[i] = values[j];
                    values[j] = tmp;
                    i++;
                    j--;
                }
            }
            if (target <= j) hi = j;
            else if (target >= i) lo = i;
            else return values[target];
        }
        return values[target];
    }
}
