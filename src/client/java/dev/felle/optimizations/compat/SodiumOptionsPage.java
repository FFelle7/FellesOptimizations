package dev.felle.optimizations.compat;

import dev.felle.optimizations.FellesOptimizationsClient;
import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.core.Feature;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Tier;
import dev.felle.optimizations.core.EffectSetting;
import dev.felle.optimizations.core.Setting;
import dev.felle.optimizations.diag.PerformancePreset;
import java.util.ArrayList;
import java.util.List;
import java.util.Comparator;
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import net.caffeinemc.mods.sodium.api.config.option.OptionFlag;
import net.caffeinemc.mods.sodium.api.config.option.OptionImpact;
import net.caffeinemc.mods.sodium.api.config.structure.BooleanOptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionGroupBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionPageBuilder;
import net.caffeinemc.mods.sodium.client.config.ConfigManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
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
        builder.registerOwnModOptions().setName("FellesOptimizations")
            .addPage(performancePage(builder)).addPage(particlePage(builder)).addPage(page).addPage(tuningPage(builder));
        FellesOptimizationsClient.LOG.info("FellesOptimizations: options page registered in Sodium's settings");
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(FellesOptimizationsClient.MOD_ID, path);
    }

    private static OptionPageBuilder performancePage(ConfigBuilder builder) {
        var ladder = builder.createOptionGroup().setName(Component.literal("Graphics presets (set every video, Sodium and Felles setting)"));
        for (var tier : dev.felle.optimizations.core.GraphicsTier.values()) {
            ladder.addOption(builder.createExternalButtonOption(id("tier_" + tier.name().toLowerCase(java.util.Locale.ROOT)))
                .setName(Component.literal(tier.label))
                .setTooltip(Component.literal(tier.description + "\nYour previous settings are saved for Undo."))
                .setScreenConsumer(screen -> runTier(screen, tier)));
        }
        var group = builder.createOptionGroup().setName(Component.literal("Automatic performance settings"));
        group.addOption(builder.createExternalButtonOption(id("optimize"))
            .setName(Component.literal("Optimize"))
            .setTooltip(Component.literal("Apply Lossless while keeping Minecraft and Sodium graphics settings. Restores Felles particle eligibility. Previous settings are saved for Undo."))
            .setScreenConsumer(screen -> runPreset(screen, false)));
        addProfileButton(builder, group, "near_identical", "Near-identical",
            "Enables sampled occlusion. Small visible differences are possible.", PerformancePreset.Profile.NEAR_IDENTICAL);
        addProfileButton(builder, group, "competitive", "Competitive",
            "Reduces particles, clouds and distant detail.", PerformancePreset.Profile.COMPETITIVE);
        addProfileButton(builder, group, "emergency", "Emergency",
            "Applies the hardware heuristic and reduces graphics and simulation load.", PerformancePreset.Profile.EMERGENCY);
        group.addOption(builder.createExternalButtonOption(id("undo_optimization"))
            .setName(Component.literal("Undo optimization"))
            .setTooltip(Component.literal("Restore the settings saved before the first Optimize click, including after a game restart."))
            .setScreenConsumer(screen -> runPreset(screen, true)));
        return builder.createOptionPage().setName(Component.literal("Performance")).addOptionGroup(ladder).addOptionGroup(group);
    }

    private static void runTier(Screen screen, dev.felle.optimizations.core.GraphicsTier tier) {
        ConfigManager.CONFIG.applyAllOptions();
        List<String> result = PerformancePreset.applyTier(tier);
        ConfigManager.CONFIG.resetAllOptionsFromBindings();
        var mc = Minecraft.getInstance();
        mc.gui.setScreen(new AlertScreen(() -> mc.gui.setScreen(screen),
            Component.literal(tier.label + " graphics"), Component.literal(String.join("\n\n", result))));
    }

    private static void addProfileButton(ConfigBuilder builder, OptionGroupBuilder group, String key, String name,
                                         String description, PerformancePreset.Profile profile) {
        group.addOption(builder.createExternalButtonOption(id(key))
            .setName(Component.literal(name))
            .setTooltip(Component.literal(description))
            .setScreenConsumer(screen -> runPreset(screen, false, profile)));
    }

    /** Public so the smoke client exercises exactly the button action, including pending edits and UI refresh. */
    public static void runPreset(Screen screen, boolean undo) {
        runPreset(screen, undo, PerformancePreset.Profile.LOSSLESS);
    }

    private static void runPreset(Screen screen, boolean undo, PerformancePreset.Profile profile) {
        ConfigManager.CONFIG.applyAllOptions();
        List<String> result = undo ? PerformancePreset.undo() : PerformancePreset.apply(profile);
        ConfigManager.CONFIG.resetAllOptionsFromBindings();
        var mc = Minecraft.getInstance();
        mc.gui.setScreen(new AlertScreen(() -> mc.gui.setScreen(screen),
            Component.literal(undo ? "Restore settings" : "Optimize settings"), Component.literal(String.join("\n\n", result))));
    }

    private static OptionPageBuilder tuningPage(ConfigBuilder builder) {
        var group = builder.createOptionGroup().setName(Component.literal("Distances and budgets"));
        for (Setting setting : Setting.ALL) {
            group.addOption(builder.createIntegerOption(id("tuning/" + setting.key))
                .setName(Component.literal(displayName(setting.key)))
                .setTooltip(Component.literal(setting.description + "\nRequires its corresponding feature to be enabled."))
                .setDefaultValue(setting.defaultValue).setRange(setting.min, setting.max, 1)
                .setValueFormatter(value -> Component.literal(Integer.toString(value)))
                .setImpact(OptionImpact.VARIES).setStorageHandler(() -> { })
                .setBinding(value -> saved(Boot.tryPersistSetting(setting, value)), setting::get));
        }
        return builder.createOptionPage().setName(Component.literal("Tuning")).addOptionGroup(group);
    }

    private static OptionPageBuilder particlePage(ConfigBuilder builder) {
        var page = builder.createOptionPage().setName(Component.literal("Particles"));
        var general = builder.createOptionGroup().setName(Component.literal("Particle effects"));
        for (EffectSetting setting : EffectSetting.ALL) {
            var option = builder.createBooleanOption(id("effects/" + setting.key))
                .setName(Component.literal(setting.title)).setTooltip(Component.literal(setting.description))
                .setDefaultValue(true).setImpact(OptionImpact.VARIES).setStorageHandler(() -> { })
                .setEnabled(Features.PARTICLE_SETTINGS.active())
                .setBinding(on -> {
                    if (saved(Boot.tryPersistEffect(setting, on))) Minecraft.getInstance().particleEngine.clearParticles();
                }, setting::get);
            if (setting != EffectSetting.PARTICLES) option.setEnabledProvider(
                state -> Features.PARTICLE_SETTINGS.active() && state.readBooleanOption(id("effects/particles")), id("effects/particles"));
            general.addOption(option);
        }
        page.addOptionGroup(general);
        var types = builder.createOptionGroup().setName(Component.literal("Individual particle types"));
        BuiltInRegistries.PARTICLE_TYPE.keySet().stream().sorted(Comparator.comparing(Identifier::toString)).forEach(type -> {
            String name = displayName(type.getPath()) + (type.getNamespace().equals("minecraft") ? "" : " (" + type.getNamespace() + ")");
            types.addOption(builder.createBooleanOption(id("particle/" + type.getNamespace() + "/" + type.getPath()))
                .setName(Component.literal(name))
                .setTooltip(Component.literal("Enable " + type + ". Disabled types are stopped before their particle provider runs. The master Particles switch must also be on."))
                .setDefaultValue(true).setImpact(OptionImpact.VARIES).setStorageHandler(() -> { })
                .setEnabledProvider(state -> Features.PARTICLE_SETTINGS.active() && state.readBooleanOption(id("effects/particles")), id("effects/particles"))
                .setBinding(on -> {
                    if (saved(Boot.tryPersistParticle(type.toString(), on))) Minecraft.getInstance().particleEngine.clearParticles();
                }, () -> Boot.particleEnabled(type.toString())));
        });
        return page.addOptionGroup(types);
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
            .setDefaultValue(dev.felle.optimizations.core.FeatureConfig.losslessDefault(f))
            .setImpact(OptionImpact.VARIES)
            .setEnabled(f.conflictMod() == null && f.failure() == null && !f.safeModeBlocked())
            .setStorageHandler(() -> { })
            .setBinding(on -> {
                if (saved(Boot.tryPersist(f, on))) f.setRuntimeEnabled(on);
            }, () -> Boot.configured(f));
        if (!f.runtimeSwitchable) b.setFlags(OptionFlag.REQUIRES_GAME_RESTART);
        return b;
    }

    private static boolean showedWriteError;

    private static boolean saved(boolean written) {
        if (!written && !showedWriteError) {
            showedWriteError = true;
            // Let Sodium finish applying the option batch before refreshing its controls.
            Minecraft mc = Minecraft.getInstance();
            Screen original = mc.gui.screen();
            mc.schedule(() -> {
                showedWriteError = false;
                Screen parent = mc.gui.screen();
                if (parent == original) ConfigManager.CONFIG.resetAllOptionsFromBindings();
                mc.gui.setScreen(new AlertScreen(() -> mc.gui.setScreen(parent),
                    Component.literal("Performance settings not saved"), Component.literal(Boot.settingsProblem())));
            });
        }
        return written;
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
