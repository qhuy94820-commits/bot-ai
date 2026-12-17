package phlynh.autobuilder.planner;

import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;

/**
 * Things that are not plain block placements: container contents, entities, liquid sources.
 * Task.id: FILL = tile entity id path (hopper), LIQUID = block id path (water/lava), others = full entity id.
 */
public final class Extras {
    public enum Kind { FILL, MINECART, ARMOR_STAND, LIQUID, BOAT }

    public record StackSpec(int slot, String id, int count) {}

    public record Task(Kind kind, long pos, double x, double y, double z, String id, float yaw, List<StackSpec> items) {
        public BlockPos blockPos() {
            return BlockPos.fromLong(pos);
        }

        Task moved(int dx, int dy, int dz) {
            return new Task(kind, BlockPos.asLong(BlockPos.unpackLongX(pos) + dx, BlockPos.unpackLongY(pos) + dy,
                    BlockPos.unpackLongZ(pos) + dz), x + dx, y + dy, z + dz, id, yaw, items);
        }
    }

    public static final Extras EMPTY = new Extras(List.of(), 0);

    public final List<Task> tasks;
    public final int ignoredEntities;

    public Extras(List<Task> tasks, int ignoredEntities) {
        this.tasks = tasks;
        this.ignoredEntities = ignoredEntities;
    }

    public Extras translated(int dx, int dy, int dz) {
        List<Task> out = new ArrayList<>(tasks.size());
        for (Task t : tasks) out.add(t.moved(dx, dy, dz));
        return new Extras(out, ignoredEntities);
    }

    public Extras cloned(int dx, int dy, int dz, int count) {
        List<Task> out = new ArrayList<>(tasks.size() * count);
        for (int k = 0; k < count; k++) {
            for (Task t : tasks) out.add(t.moved(dx * k, dy * k, dz * k));
        }
        return new Extras(out, ignoredEntities * count);
    }
}
