package com.asyncexplorermaps.mixin;

import net.neoforged.fml.loading.FMLLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Conditionally enables optional mod compatibility mixins (such as Numismatic Overhaul)
 * only when the matching target mod version is installed.
 */
public final class AsyncExplorerMapsMixinPlugin implements IMixinConfigPlugin {
    private static final String NUMISMATIC_MIXIN = "com.asyncexplorermaps.mixin.NumismaticSellMapFactoryMixin";
    private static final String NUMISMATIC_MOD_ID = "numismaticoverhaul";
    private static final String NUMISMATIC_FACTORY = "notsosig/numismaticoverhaul/villagers/json/adapters/SellMapAdapter$Factory.class";
    private static final String NUMISMATIC_STRUCTURE_TARGET = "notsosig/numismaticoverhaul/villagers/json/adapters/SellMapAdapter$StructureTarget.class";

    private boolean numismaticCompatiblePresent;

    @Override
    public void onLoad(String mixinPackage) {
        this.numismaticCompatiblePresent = detectCompatibleNumismaticOverhaul();
    }

    private static boolean detectCompatibleNumismaticOverhaul() {
        ClassLoader cl = AsyncExplorerMapsMixinPlugin.class.getClassLoader();
        boolean hasNewFactory = cl != null
                && cl.getResource(NUMISMATIC_FACTORY) != null
                && cl.getResource(NUMISMATIC_STRUCTURE_TARGET) != null;
        if (hasNewFactory) {
            return true;
        }
        try {
            if (FMLLoader.getLoadingModList() != null
                    && FMLLoader.getLoadingModList().getModFileById(NUMISMATIC_MOD_ID) != null) {
                // Verify refactored SellMapAdapter$StructureTarget class exists in the loaded mod file
                var modFile = FMLLoader.getLoadingModList().getModFileById(NUMISMATIC_MOD_ID).getFile();
                var targetPath = modFile.findResource(
                        "notsosig", "numismaticoverhaul", "villagers", "json", "adapters", "SellMapAdapter$StructureTarget.class"
                );
                return targetPath != null && java.nio.file.Files.exists(targetPath);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (NUMISMATIC_MIXIN.equals(mixinClassName)) {
            return this.numismaticCompatiblePresent;
        }
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
