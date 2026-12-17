package phlynh.autobuilder.planner;

import net.minecraft.block.BlockState;
import net.minecraft.block.FluidBlock;
import net.minecraft.block.enums.BedPart;
import net.minecraft.block.enums.ChestType;
import net.minecraft.block.enums.DoubleBlockHalf;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Properties;
import net.minecraft.state.property.Property;

import java.util.Set;

public final class BlockClassifier {
    public enum Phase { BASE, LOGISTICS, REDSTONE, LIQUID }

    public enum Kind { NORMAL, DEPENDENT, MANUAL }

    private BlockClassifier() {}

    public static String path(BlockState s) {
        return Registries.BLOCK.getId(s.getBlock()).getPath();
    }

    public static Phase phase(BlockState s) {
        if (s.getBlock() instanceof FluidBlock) return Phase.LIQUID;
        String p = path(s);
        if (p.equals("hopper") || p.endsWith("chest") || p.equals("barrel") || p.equals("dropper")
                || p.equals("dispenser") || p.equals("crafter") || p.endsWith("shulker_box") || p.endsWith("rail")) {
            return Phase.LOGISTICS;
        }
        if (p.equals("observer") || p.endsWith("piston") || p.equals("repeater") || p.equals("comparator")
                || p.equals("redstone_wire") || (p.startsWith("redstone_") && p.endsWith("torch"))
                || p.equals("lever") || p.endsWith("_button") || p.endsWith("_pressure_plate")
                || p.equals("tripwire_hook") || p.equals("daylight_detector")) {
            return Phase.REDSTONE;
        }
        return Phase.BASE;
    }

    /** MANUAL blocks are never placed by the block loop; liquid sources are picked up by the extras pass. */
    public static Kind kind(BlockState s, Item item) {
        if (s.getBlock() instanceof FluidBlock) return Kind.MANUAL;
        String p = path(s);
        if (p.equals("piston_head") || p.equals("moving_piston")) return Kind.MANUAL;
        if (item == Items.AIR) return Kind.MANUAL;
        if (s.contains(Properties.DOUBLE_BLOCK_HALF) && s.get(Properties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) return Kind.DEPENDENT;
        if (s.contains(Properties.BED_PART) && s.get(Properties.BED_PART) == BedPart.HEAD) return Kind.DEPENDENT;
        return Kind.NORMAL;
    }

    public static boolean isContainer(BlockState s) {
        String p = path(s);
        boolean chest = p.endsWith("chest") && !p.equals("ender_chest");
        if (!chest && !p.equals("barrel") && !p.endsWith("shulker_box")) return false;
        if (chest && s.contains(Properties.CHEST_TYPE) && s.get(Properties.CHEST_TYPE) == ChestType.RIGHT) return false;
        return true;
    }

    public static boolean same(BlockState a, BlockState b, Set<String> ignored) {
        if (a == b) return true;
        if (a.getBlock() != b.getBlock()) return false;
        boolean chest = path(a).endsWith("chest");
        for (Property<?> prop : a.getBlock().getStateManager().getProperties()) {
            String name = prop.getName();
            if (ignored.contains(name) || (chest && name.equals("type"))) continue;
            if (!a.get(prop).equals(b.get(prop))) return false;
        }
        return true;
    }
}
