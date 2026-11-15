package dev.felle.optimizations.compat;

import dev.felle.optimizations.FellesOptimizationsClient;
import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.core.Feature;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Tier;
import java.util.ArrayList;
import java.util.List;
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import net.caffeinemc.mods.sodium.api.config.option.OptionFlag;
import net.caffeinemc.mods.sodium.api.config.option.OptionImpact;
import net.caffeinemc.mods.sodium.api.config.structure.BooleanOptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionGroupBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionPageBuilder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * Options page inside Sodium's video settings. Registered through Sodium's {@code sodium:config_api_user} entrypoint,
 * so this class is only loaded when Sodium is installed.
 */
public final class SodiumOptionsPage implements ConfigEntryPoint {
    @Override
    public void registerConfigLate(ConfigBuilder builder) {
        OptionPageBuilder page = builder.createOptionPage().setName(Component.literal("Features"));
        int groups = 0;
        for (Tier tier : Tier.values()) {
            List<Feature> features = new ArrayList<>();
            for (Feature f : Features.ALL) if (!f.internal && f.tier == tier) features.add(f);
            if (features.isEmpty()) continue;
            OptionGroupBuilder group = builder.createOptionGroup().setName(Component.literal(groupName(tier)));
            for (Feature f : features) group.addOption(option(builder, f));
            page.addOptionGroup(group);
            groups++;
        }
        if (groups == 0) return;
        builder.registerOwnModOptions().setName("FellesOptimizations").addPage(page);
        FellesOptimizationsClient.LOG.info("FellesOptimizations: options page registered in Sodium's settings");
    }

    private static String groupName(Tier tier) {
        return switch (tier) {
            case SAFE -> "Safe (looks exactly like vanilla)";
            case VISUAL -> "Visual (changes the look slightly)";
            case AGGRESSIVE -> "Aggressive (changes behaviour)";
        };
    }

    private static BooleanOptionBuilder option(ConfigBuilder builder, Feature f) {
        BooleanOptionBuilder b = builder.createBooleanOption(Identifier.fromNamespaceAndPath(FellesOptimizationsClient.MOD_ID, f.id))
            .setName(Component.literal(displayName(f.id)))
            .setTooltip(value -> Component.literal(f.description + "\n\nTier: " + f.tier + ". Status: " + f.status()
                + (f.runtimeSwitchable ? "" : "\nNeeds a restart to change.")))
            .setDefaultValue(f.tier.defaultOn)
            .setImpact(OptionImpact.VARIES)
            .setEnabled(f.conflictMod() == null && f.failure() == null && !f.safeModeBlocked())
            .setStorageHandler(() -> { })
            .setBinding(on -> {
                Boot.persist(f, on);
                f.setRuntimeEnabled(on);
            }, () -> f.runtimeSwitchable ? f.runtimeEnabled() : Boot.configured(f));
        if (!f.runtimeSwitchable) b.setFlags(OptionFlag.REQUIRES_GAME_RESTART);
        return b;
    }

    private static String displayName(String id) {
        String[] words = id.split("_");
        StringBuilder sb = new StringBuilder();
        for (String w : words) {
            if (w.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }
}
