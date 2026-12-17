package dev.felle.optimizations.render;

import java.util.ArrayList;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.ScreenArea;

/**
 * {@link ArrayList} drop-in for {@code GuiRenderState$Node}'s per-category lists that maintains
 * an exact 4-int union bounding box across inserted elements so disjoint HUD layers reject in O(1).
 */
public final class BoundedAreaList<T extends ScreenArea> extends ArrayList<T> {
    private int minL = Integer.MAX_VALUE;
    private int minT = Integer.MAX_VALUE;
    private int maxR = Integer.MIN_VALUE;
    private int maxB = Integer.MIN_VALUE;

    public BoundedAreaList() {
        super(8);
    }

    @Override
    public boolean add(T element) {
        if (element != null) {
            ScreenRectangle b = element.bounds();
            if (b != null) {
                int l = b.left();
                int t = b.top();
                int r = b.right();
                int bt = b.bottom();
                if (l < this.minL) this.minL = l;
                if (t < this.minT) this.minT = t;
                if (r > this.maxR) this.maxR = r;
                if (bt > this.maxB) this.maxB = bt;
            }
        }
        return super.add(element);
    }

    @Override
    public void clear() {
        this.minL = Integer.MAX_VALUE;
        this.minT = Integer.MAX_VALUE;
        this.maxR = Integer.MIN_VALUE;
        this.maxB = Integer.MIN_VALUE;
        super.clear();
    }

    public boolean mightIntersect(int qL, int qT, int qR, int qB) {
        return this.minL < qR && this.maxR > qL && this.minT < qB && this.maxB > qT;
    }
}
