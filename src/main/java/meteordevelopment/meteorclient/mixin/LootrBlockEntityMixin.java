/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.mixin;

import meteordevelopment.meteorclient.mixininterface.ILootrBlockEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.zestyblaze.lootr.api.blockentity.ILootBlockEntity;
import net.zestyblaze.lootr.block.entities.LootrBarrelBlockEntity;
import net.zestyblaze.lootr.block.entities.LootrChestBlockEntity;
import net.zestyblaze.lootr.block.entities.LootrShulkerBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.UUID;

// Trapped chests and custom inventories inherit the chest's NBT reader.
@Pseudo
@Mixin({LootrChestBlockEntity.class, LootrBarrelBlockEntity.class, LootrShulkerBlockEntity.class})
public abstract class LootrBlockEntityMixin implements ILootrBlockEntity {
    @Unique private boolean meteor$openersSynced;

    @Inject(method = "readNbt", at = @At("TAIL"))
    private void onReadNbt(NbtCompound nbt, CallbackInfo info) {
        // Lootr constructs an empty set before the server has sent any opener data.
        meteor$openersSynced = nbt.get("LootrOpeners") instanceof NbtList list
            && (list.isEmpty() || list.getHeldType() == NbtElement.INT_ARRAY_TYPE);
    }

    @Override
    public boolean meteor$isUnopenedBy(UUID player) {
        return meteor$openersSynced && !((ILootBlockEntity) (Object) this).getOpeners().contains(player);
    }
}
