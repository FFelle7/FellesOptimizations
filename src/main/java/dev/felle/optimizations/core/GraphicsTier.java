package dev.felle.optimizations.core;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A rung of the graphics ladder, from Low (as light as it gets, most of the look taken out) to Ultra (as good looking
 * as possible with every optimization that does not change the picture). Each rung is one value per setting for
 * Minecraft's own video options and Sodium's; the feature switches follow the named profile of the same name's spirit
 * (see {@link #featureProfile()}). Values are the text the settings parse, so this class needs no game types.
 */
public enum GraphicsTier {
    LOW("Low", "As light as it gets: short view distance, no clouds, minimal particles, plain lighting, and every optimization on.", "EMERGENCY"),
    MEDIUM("Medium", "Balanced: moderate distances, fast clouds, fewer particles, and the optimizations that barely show.", "COMPETITIVE"),
    HIGH("High", "Good looking and smooth: long view distance, fancy clouds, smooth lighting, and the optimizations that look the same.", "NEAR_IDENTICAL"),
    ULTRA("Ultra", "As good as it can look: the longest distances, every detail on, and only optimizations that change nothing you see.", "LOSSLESS");

    public final String label, description;
    private final String featureProfile;

    GraphicsTier(String label, String description, String featureProfile) {
        this.label = label;
        this.description = description;
        this.featureProfile = featureProfile;
    }

    /** Which of the existing profiles decides the feature switches (and particle effects) at this rung. */
    public String featureProfile() { return featureProfile; }

    public static GraphicsTier fromName(String name) {
        if (name == null) return null;
        for (GraphicsTier tier : values()) if (tier.label.equalsIgnoreCase(name.strip())) return tier;
        return null;
    }

    /** Setting key to target value, in the order they are applied. */
    public Map<String, String> settings() {
        Map<String, String> out = new LinkedHashMap<>();
        for (String[] row : TABLE) out.put(row[0], row[1 + ordinal()]);
        return out;
    }

    //                    key                           LOW       MEDIUM       HIGH         ULTRA
    private static final String[][] TABLE = {
        {"renderDistance",             "6",     "10",        "16",        "24"},
        {"simulationDistance",         "5",     "8",         "12",        "16"},
        {"entityDistanceScaling",      "0.5",   "0.75",      "1.0",       "1.5"},
        {"entityShadows",              "false", "false",     "true",      "true"},
        {"biomeBlendRadius",           "0",     "1",         "3",         "5"},
        {"ambientOcclusion",           "false", "true",      "true",      "true"},
        {"cloudStatus",                "OFF",   "FAST",      "FANCY",     "FANCY"},
        {"cloudRange",                 "2",     "6",         "10",        "16"},
        {"weatherRadius",              "3",     "5",         "8",         "10"},
        {"cutoutLeaves",               "false", "true",      "true",      "true"},
        {"vignette",                   "false", "false",     "true",      "true"},
        {"improvedTransparency",       "false", "false",     "false",     "true"},
        {"chunkSectionFadeInTime",     "0.0",   "0.0",       "0.2",       "0.4"},
        {"particles",                  "MINIMAL", "DECREASED", "ALL",     "ALL"},
        {"mipmapLevels",               "2",     "3",         "4",         "4"},
        {"textureFiltering",           "NONE",  "NONE",      "ANISOTROPIC", "ANISOTROPIC"},
        {"maxAnisotropyBit",           "1",     "1",         "3",         "4"},
        {"sodium.animateOnlyVisibleTextures", "true",  "true",  "true",    "true"},
        {"sodium.useEntityCulling",    "true",  "true",      "true",      "true"},
        {"sodium.useFogOcclusion",     "true",  "true",      "true",      "true"},
        {"sodium.useBlockFaceCulling", "true",  "true",      "true",      "true"},
        {"sodium.hiddenFluidCulling",  "true",  "true",      "true",      "true"},
        {"sodium.quadSplittingMode",   "OFF",   "OFF",       "OFF",       "OFF"},
        {"sodium.improvedFluidShaping", "false", "false",    "true",      "true"},
    };
}
