package com.asyncexplorermaps.map;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persisted metadata attached to villager explorer map offers so that:
 * 1. Purchasing the offer records the matched structure chunk in per-player history.
 * 2. Restocking the villager can re-roll the offer to the next unvisited structure.
 */
public record ExplorerMapMetaComponent(
        List<String> targetSpecs,
        ResourceLocation destinationId,
        ResourceLocation decorationId,
        byte zoom,
        int searchRadius,
        boolean skipKnown,
        String displayNameKey,
        boolean singleStructure,
        boolean useCustomName,
        boolean autoDecoration,
        boolean autoDisplayName,
        Optional<ResourceLocation> matchedStructureId,
        Optional<BlockPos> matchedPos,
        Optional<UUID> lastBuyerUuid
) {
    public ExplorerMapMetaComponent withResolved(ResourceLocation structureId, BlockPos pos) {
        return new ExplorerMapMetaComponent(
                targetSpecs, destinationId, decorationId, zoom, searchRadius, skipKnown,
                displayNameKey, singleStructure, useCustomName, autoDecoration, autoDisplayName,
                Optional.ofNullable(structureId), Optional.ofNullable(pos), lastBuyerUuid
        );
    }

    public ExplorerMapMetaComponent withLastBuyer(UUID buyerUuid) {
        return new ExplorerMapMetaComponent(
                targetSpecs, destinationId, decorationId, zoom, searchRadius, skipKnown,
                displayNameKey, singleStructure, useCustomName, autoDecoration, autoDisplayName,
                matchedStructureId, matchedPos, Optional.ofNullable(buyerUuid)
        );
    }

    public static final Codec<ExplorerMapMetaComponent> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.listOf().optionalFieldOf("target_specs", List.of()).forGetter(ExplorerMapMetaComponent::targetSpecs),
            ResourceLocation.CODEC.fieldOf("destination_id").forGetter(ExplorerMapMetaComponent::destinationId),
            ResourceLocation.CODEC.fieldOf("decoration_id").forGetter(ExplorerMapMetaComponent::decorationId),
            Codec.BYTE.fieldOf("zoom").forGetter(ExplorerMapMetaComponent::zoom),
            Codec.INT.fieldOf("search_radius").forGetter(ExplorerMapMetaComponent::searchRadius),
            Codec.BOOL.optionalFieldOf("skip_known", true).forGetter(ExplorerMapMetaComponent::skipKnown),
            Codec.STRING.optionalFieldOf("display_name_key", "").forGetter(ExplorerMapMetaComponent::displayNameKey),
            Codec.BOOL.optionalFieldOf("single_structure", false).forGetter(ExplorerMapMetaComponent::singleStructure),
            Codec.BOOL.optionalFieldOf("use_custom_name", false).forGetter(ExplorerMapMetaComponent::useCustomName),
            Codec.BOOL.optionalFieldOf("auto_decoration", false).forGetter(ExplorerMapMetaComponent::autoDecoration),
            Codec.BOOL.optionalFieldOf("auto_display_name", false).forGetter(ExplorerMapMetaComponent::autoDisplayName),
            ResourceLocation.CODEC.optionalFieldOf("matched_structure").forGetter(ExplorerMapMetaComponent::matchedStructureId),
            BlockPos.CODEC.optionalFieldOf("matched_pos").forGetter(ExplorerMapMetaComponent::matchedPos),
            UUIDUtil.CODEC.optionalFieldOf("last_buyer").forGetter(ExplorerMapMetaComponent::lastBuyerUuid)
    ).apply(instance, ExplorerMapMetaComponent::new));

    public static final StreamCodec<ByteBuf, ExplorerMapMetaComponent> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public ExplorerMapMetaComponent decode(ByteBuf buf) {
            int count = ByteBufCodecs.VAR_INT.decode(buf);
            List<String> specs = new ArrayList<>(Math.min(count, 256));
            for (int i = 0; i < count; i++) {
                specs.add(ByteBufCodecs.STRING_UTF8.decode(buf));
            }
            ResourceLocation dest = ResourceLocation.STREAM_CODEC.decode(buf);
            ResourceLocation dec = ResourceLocation.STREAM_CODEC.decode(buf);
            byte zoom = buf.readByte();
            int radius = ByteBufCodecs.VAR_INT.decode(buf);
            boolean skipKnown = buf.readBoolean();
            String nameKey = ByteBufCodecs.STRING_UTF8.decode(buf);
            boolean single = buf.readBoolean();
            boolean useCustomName = buf.readBoolean();
            boolean autoDec = buf.readBoolean();
            boolean autoName = buf.readBoolean();
            Optional<ResourceLocation> matchedStruct = buf.readBoolean()
                    ? Optional.of(ResourceLocation.STREAM_CODEC.decode(buf))
                    : Optional.empty();
            Optional<BlockPos> matchedPos = buf.readBoolean()
                    ? Optional.of(BlockPos.STREAM_CODEC.decode(buf))
                    : Optional.empty();
            Optional<UUID> lastBuyer = buf.readBoolean()
                    ? Optional.of(UUIDUtil.STREAM_CODEC.decode(buf))
                    : Optional.empty();
            return new ExplorerMapMetaComponent(
                    List.copyOf(specs), dest, dec, zoom, radius, skipKnown, nameKey,
                    single, useCustomName, autoDec, autoName, matchedStruct, matchedPos, lastBuyer
            );
        }

        @Override
        public void encode(ByteBuf buf, ExplorerMapMetaComponent val) {
            List<String> specs = val.targetSpecs == null ? List.of() : val.targetSpecs;
            ByteBufCodecs.VAR_INT.encode(buf, specs.size());
            for (String s : specs) {
                ByteBufCodecs.STRING_UTF8.encode(buf, s == null ? "" : s);
            }
            ResourceLocation.STREAM_CODEC.encode(buf, val.destinationId);
            ResourceLocation.STREAM_CODEC.encode(buf, val.decorationId);
            buf.writeByte(val.zoom);
            ByteBufCodecs.VAR_INT.encode(buf, val.searchRadius);
            buf.writeBoolean(val.skipKnown);
            ByteBufCodecs.STRING_UTF8.encode(buf, val.displayNameKey == null ? "" : val.displayNameKey);
            buf.writeBoolean(val.singleStructure);
            buf.writeBoolean(val.useCustomName);
            buf.writeBoolean(val.autoDecoration);
            buf.writeBoolean(val.autoDisplayName);
            if (val.matchedStructureId.isPresent()) {
                buf.writeBoolean(true);
                ResourceLocation.STREAM_CODEC.encode(buf, val.matchedStructureId.get());
            } else {
                buf.writeBoolean(false);
            }
            if (val.matchedPos.isPresent()) {
                buf.writeBoolean(true);
                BlockPos.STREAM_CODEC.encode(buf, val.matchedPos.get());
            } else {
                buf.writeBoolean(false);
            }
            if (val.lastBuyerUuid.isPresent()) {
                buf.writeBoolean(true);
                UUIDUtil.STREAM_CODEC.encode(buf, val.lastBuyerUuid.get());
            } else {
                buf.writeBoolean(false);
            }
        }
    };
}
