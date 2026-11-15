package dev.felle.optimizations.culling;

/** Duck interface on {@code EntityRenderState}: the entity is hidden, only its name tag is drawn. */
public interface NameTagOnly {
    boolean fellesopt$nameTagOnly();

    void fellesopt$setNameTagOnly(boolean value);
}
