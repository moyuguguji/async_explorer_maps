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
 * Persisted DataComponent attached to an Explorer Map while its structure destination
 * and biome coastline preview are being resolved asynchronously in the background.
 * Supports TagKey<Structure>, single ResourceKey<Structure>, and multi-target specs
 * (Numismatic Overhaul refactored SellMapAdapter).
 */
public record PendingExplorerMapComponent(
        UUID requestId,
        ResourceLocation destinationId,
        ResourceLocation decorationId,
        byte zoom,
        int searchRadius,
        BlockPos originPos,
        boolean skipKnown,
        String displayNameKey,
        boolean singleStructure,
        boolean useCustomName,
        List<String> targetSpecs,
        boolean autoDecoration,
        boolean autoDisplayName,
        Optional<UUID> excludeForPlayer
) {
    public PendingExplorerMapComponent(
            UUID requestId,
            ResourceLocation destinationId,
            ResourceLocation decorationId,
            byte zoom,
            int searchRadius,
            BlockPos originPos,
            boolean skipKnown,
            String displayNameKey,
            boolean singleStructure,
            boolean useCustomName,
            List<String> targetSpecs,
            boolean autoDecoration,
            boolean autoDisplayName
    ) {
        this(requestId, destinationId, decorationId, zoom, searchRadius, originPos, skipKnown,
                displayNameKey, singleStructure, useCustomName, targetSpecs, autoDecoration, autoDisplayName,
                Optional.empty());
    }

    public List<String> effectiveTargetSpecs() {
        if (targetSpecs != null && !targetSpecs.isEmpty()) {
            return targetSpecs;
        }
        String spec = singleStructure ? destinationId.toString() : ("#" + destinationId);
        return List.of(spec);
    }

    public static final Codec<PendingExplorerMapComponent> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            UUIDUtil.CODEC.fieldOf("request_id").forGetter(PendingExplorerMapComponent::requestId),
            ResourceLocation.CODEC.fieldOf("destination_tag").forGetter(PendingExplorerMapComponent::destinationId),
            ResourceLocation.CODEC.fieldOf("decoration_id").forGetter(PendingExplorerMapComponent::decorationId),
            Codec.BYTE.fieldOf("zoom").forGetter(PendingExplorerMapComponent::zoom),
            Codec.INT.fieldOf("search_radius").forGetter(PendingExplorerMapComponent::searchRadius),
            BlockPos.CODEC.fieldOf("origin_pos").forGetter(PendingExplorerMapComponent::originPos),
            Codec.BOOL.optionalFieldOf("skip_known", true).forGetter(PendingExplorerMapComponent::skipKnown),
            Codec.STRING.optionalFieldOf("display_name_key", "").forGetter(PendingExplorerMapComponent::displayNameKey),
            Codec.BOOL.optionalFieldOf("single_structure", false).forGetter(PendingExplorerMapComponent::singleStructure),
            Codec.BOOL.optionalFieldOf("use_custom_name", false).forGetter(PendingExplorerMapComponent::useCustomName),
            Codec.STRING.listOf().optionalFieldOf("target_specs", List.of()).forGetter(PendingExplorerMapComponent::targetSpecs),
            Codec.BOOL.optionalFieldOf("auto_decoration", false).forGetter(PendingExplorerMapComponent::autoDecoration),
            Codec.BOOL.optionalFieldOf("auto_display_name", false).forGetter(PendingExplorerMapComponent::autoDisplayName),
            UUIDUtil.CODEC.optionalFieldOf("exclude_for_player").forGetter(PendingExplorerMapComponent::excludeForPlayer)
    ).apply(instance, PendingExplorerMapComponent::new));

    public static final StreamCodec<ByteBuf, PendingExplorerMapComponent> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public PendingExplorerMapComponent decode(ByteBuf buf) {
            UUID id = UUIDUtil.STREAM_CODEC.decode(buf);
            ResourceLocation dest = ResourceLocation.STREAM_CODEC.decode(buf);
            ResourceLocation dec = ResourceLocation.STREAM_CODEC.decode(buf);
            byte zoom = buf.readByte();
            int radius = ByteBufCodecs.VAR_INT.decode(buf);
            BlockPos origin = BlockPos.STREAM_CODEC.decode(buf);
            boolean skipKnown = buf.readBoolean();
            String nameKey = ByteBufCodecs.STRING_UTF8.decode(buf);
            boolean singleStructure = buf.readBoolean();
            boolean useCustomName = buf.readBoolean();
            int specCount = ByteBufCodecs.VAR_INT.decode(buf);
            List<String> specs = new ArrayList<>(Math.min(specCount, 256));
            for (int i = 0; i < specCount; i++) {
                specs.add(ByteBufCodecs.STRING_UTF8.decode(buf));
            }
            boolean autoDec = buf.readBoolean();
            boolean autoName = buf.readBoolean();
            Optional<UUID> excludePlayer = buf.readBoolean()
                    ? Optional.of(UUIDUtil.STREAM_CODEC.decode(buf))
                    : Optional.empty();
            return new PendingExplorerMapComponent(
                    id, dest, dec, zoom, radius, origin, skipKnown, nameKey,
                    singleStructure, useCustomName, List.copyOf(specs), autoDec, autoName, excludePlayer
            );
        }

        @Override
        public void encode(ByteBuf buf, PendingExplorerMapComponent val) {
            UUIDUtil.STREAM_CODEC.encode(buf, val.requestId);
            ResourceLocation.STREAM_CODEC.encode(buf, val.destinationId);
            ResourceLocation.STREAM_CODEC.encode(buf, val.decorationId);
            buf.writeByte(val.zoom);
            ByteBufCodecs.VAR_INT.encode(buf, val.searchRadius);
            BlockPos.STREAM_CODEC.encode(buf, val.originPos);
            buf.writeBoolean(val.skipKnown);
            ByteBufCodecs.STRING_UTF8.encode(buf, val.displayNameKey == null ? "" : val.displayNameKey);
            buf.writeBoolean(val.singleStructure);
            buf.writeBoolean(val.useCustomName);
            List<String> specs = val.targetSpecs == null ? List.of() : val.targetSpecs;
            ByteBufCodecs.VAR_INT.encode(buf, specs.size());
            for (String s : specs) {
                ByteBufCodecs.STRING_UTF8.encode(buf, s == null ? "" : s);
            }
            buf.writeBoolean(val.autoDecoration);
            buf.writeBoolean(val.autoDisplayName);
            if (val.excludeForPlayer.isPresent()) {
                buf.writeBoolean(true);
                UUIDUtil.STREAM_CODEC.encode(buf, val.excludeForPlayer.get());
            } else {
                buf.writeBoolean(false);
            }
        }
    };
}
