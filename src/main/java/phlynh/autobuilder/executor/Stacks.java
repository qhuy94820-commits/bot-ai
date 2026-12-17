package phlynh.autobuilder.executor;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.SlotActionType;

public final class Stacks {
    private Stacks() {}

    public static int count(ClientPlayerEntity p, Item item) {
        PlayerInventory inv = p.getInventory();
        int c = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getStack(i);
            if (s.isOf(item)) c += s.getCount();
        }
        return c;
    }

    public static ItemStack stackOf(ClientPlayerEntity p, Item item) {
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getStack(i);
            if (s.isOf(item)) return s;
        }
        return ItemStack.EMPTY;
    }

    /** Selects inventory slot invIdx (0..35), swapping it into the builder hotbar slot when it is not in the hotbar. */
    public static void equipSlot(MinecraftClient mc, ClientPlayerEntity p, int invIdx, int builderSlot) {
        PlayerInventory inv = p.getInventory();
        if (invIdx < 9) {
            inv.setSelectedSlot(invIdx);
            return;
        }
        mc.interactionManager.clickSlot(p.playerScreenHandler.syncId, invIdx, builderSlot, SlotActionType.SWAP, p);
        inv.setSelectedSlot(builderSlot);
    }

    /** Puts the item into the selected hotbar slot. Must not be called while a container screen is open. */
    public static boolean equip(MinecraftClient mc, ClientPlayerEntity p, Item item, int builderSlot) {
        PlayerInventory inv = p.getInventory();
        if (inv.getStack(inv.getSelectedSlot()).isOf(item)) return true;
        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).isOf(item)) {
                inv.setSelectedSlot(i);
                return true;
            }
        }
        if (p.isCreative()) {
            mc.interactionManager.clickCreativeStack(new ItemStack(item), 36 + builderSlot);
            inv.setSelectedSlot(builderSlot);
            return true;
        }
        for (int i = 9; i < 36; i++) {
            if (inv.getStack(i).isOf(item)) {
                equipSlot(mc, p, i, builderSlot);
                return true;
            }
        }
        return false;
    }

    /** Selects the inventory stack that mines the given block fastest, if it beats the held one. */
    public static void equipBestTool(MinecraftClient mc, ClientPlayerEntity p, BlockState state, int builderSlot) {
        PlayerInventory inv = p.getInventory();
        float held = inv.getStack(inv.getSelectedSlot()).getMiningSpeedMultiplier(state);
        float best = held;
        int bestIdx = -1;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getStack(i);
            if (s.isEmpty()) continue;
            float sp = s.getMiningSpeedMultiplier(state);
            if (sp > best + 0.5f) {
                best = sp;
                bestIdx = i;
            }
        }
        if (bestIdx >= 0) equipSlot(mc, p, bestIdx, builderSlot);
    }
}
