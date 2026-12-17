package phlynh.autobuilder.logistics;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import phlynh.autobuilder.config.BuilderConfig;
import phlynh.autobuilder.executor.Breaker;
import phlynh.autobuilder.executor.Geo;
import phlynh.autobuilder.executor.Mover;
import phlynh.autobuilder.executor.Stacks;
import phlynh.autobuilder.planner.BlockClassifier;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongPredicate;

public final class Logistics {
    public enum Status { RUNNING, FINISHED }

    private enum Step { NEXT, GOTO, OPEN, WAIT, TAKE, CLOSE, SH_PLACE, SH_NEXT, SH_BREAK, SH_PICKUP }

    private final BuilderConfig cfg;
    private final Mover mover;
    private final Breaker brk = new Breaker();
    private final Map<Long, Map<Item, Integer>> known = new HashMap<>();
    private final ArrayDeque<BlockPos> queue = new ArrayDeque<>();
    private final List<Integer> shSlots = new ArrayList<>();
    private final List<BlockPos> shPlaced = new ArrayList<>();
    private final ArrayDeque<BlockPos> shOpen = new ArrayDeque<>();
    private final ArrayDeque<BlockPos> shBreak = new ArrayDeque<>();
    private Map<Item, Integer> want;
    private Step step = Step.NEXT;
    private BlockPos current;
    private int wait, elapsed, taken, shWait;
    private boolean running, shDone, fromShulker;
    private LongPredicate avoid = l -> false;

    public Logistics(BuilderConfig cfg, Mover mover) {
        this.cfg = cfg;
        this.mover = mover;
    }

    /** Cells for which this returns true are never used to place temporary shulker boxes. */
    public void setAvoid(LongPredicate avoid) {
        this.avoid = avoid;
    }

    public boolean hasIndex() {
        return !known.isEmpty();
    }

    public int taken() {
        return taken;
    }

    public int knownCount(Item item) {
        int c = 0;
        for (Map<Item, Integer> m : known.values()) c += m.getOrDefault(item, 0);
        return c;
    }

    private static boolean isShulker(ItemStack s) {
        return !s.isEmpty() && Registries.ITEM.getId(s.getItem()).getPath().endsWith("shulker_box");
    }

    private static List<Integer> shulkerSlots(ClientPlayerEntity p) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < 36; i++) {
            if (isShulker(p.getInventory().getStack(i))) out.add(i);
        }
        return out;
    }

    /** Opens every container around center once and records what it holds. Takes nothing. */
    public void startIndex(ClientWorld w, BlockPos center) {
        known.clear();
        queue.clear();
        queue.addAll(scan(w, center, cfg.chestScanRadius));
        want = null;
        begin();
        shDone = true;
    }

    /** Visits indexed containers that hold a wanted item, then unpacks inventory shulker boxes if still short. */
    public boolean startRestock(ClientPlayerEntity p, BlockPos from, Map<Item, Integer> shortage) {
        queue.clear();
        List<BlockPos> hits = new ArrayList<>();
        for (Map.Entry<Long, Map<Item, Integer>> e : known.entrySet()) {
            for (Item it : shortage.keySet()) {
                if (e.getValue().getOrDefault(it, 0) > 0) {
                    hits.add(BlockPos.fromLong(e.getKey()));
                    break;
                }
            }
        }
        boolean shulkers = cfg.shulkerUnpack && !shulkerSlots(p).isEmpty();
        if (hits.isEmpty() && !shulkers) return false;
        hits.sort(Comparator.comparingDouble(b -> b.getSquaredDistance(from)));
        queue.addAll(hits);
        want = new HashMap<>(shortage);
        begin();
        shDone = !shulkers;
        return true;
    }

    private void begin() {
        step = Step.NEXT;
        current = null;
        taken = 0;
        elapsed = 0;
        running = true;
        fromShulker = false;
        shSlots.clear();
        shPlaced.clear();
        shOpen.clear();
        shBreak.clear();
    }

    private Status stop() {
        running = false;
        current = null;
        return Status.FINISHED;
    }

    private Step back() {
        return fromShulker ? Step.SH_NEXT : Step.NEXT;
    }

    public Status tick(MinecraftClient mc, ClientPlayerEntity p, ClientWorld w) {
        if (!running) return Status.FINISHED;
        double reach = p.getBlockInteractionRange() - cfg.reachMargin;
        switch (step) {
            case NEXT: {
                if (want != null && want.isEmpty()) return stop();
                current = queue.poll();
                if (current == null) {
                    if (want != null && !want.isEmpty() && !shDone && cfg.shulkerUnpack) {
                        shDone = true;
                        shSlots.clear();
                        for (int idx : shulkerSlots(p)) {
                            if (shSlots.size() < cfg.shulkerMaxPerRestock) shSlots.add(idx);
                        }
                        step = Step.SH_PLACE;
                        return Status.RUNNING;
                    }
                    return stop();
                }
                Vec3d focus = Vec3d.ofCenter(current);
                if (Geo.eye(p).squaredDistanceTo(focus) <= reach * reach) {
                    step = Step.OPEN;
                    elapsed = 0;
                    return Status.RUNNING;
                }
                if (!mover.enabled()) return Status.RUNNING;
                BlockPos stand = Mover.findStand(w, focus, reach, cfg.standSearchRadius, l -> false, Geo.pos(p), false);
                if (stand == null) return Status.RUNNING;
                mover.goTo(p, stand);
                step = Step.GOTO;
                return Status.RUNNING;
            }
            case GOTO: {
                Mover.Status st = mover.tick(p);
                if (st == Mover.Status.ARRIVED || st == Mover.Status.IDLE) {
                    step = Step.OPEN;
                    elapsed = 0;
                } else if (st == Mover.Status.TIMEOUT) {
                    step = Step.NEXT;
                }
                return Status.RUNNING;
            }
            case OPEN: {
                if (p.isSneaking() && ++elapsed < 20) return Status.RUNNING;
                if (Geo.eye(p).squaredDistanceTo(Vec3d.ofCenter(current)) > reach * reach) {
                    step = back();
                    return Status.RUNNING;
                }
                mc.interactionManager.interactBlock(p, Hand.MAIN_HAND,
                        new BlockHitResult(Vec3d.ofCenter(current), Direction.UP, current, false));
                wait = cfg.containerOpenWaitTicks;
                elapsed = 0;
                step = Step.WAIT;
                return Status.RUNNING;
            }
            case WAIT: {
                boolean open = p.currentScreenHandler != p.playerScreenHandler;
                if (open) {
                    if (--wait <= 0) step = Step.TAKE;
                } else if (++elapsed > 40) {
                    step = back();
                }
                return Status.RUNNING;
            }
            case TAKE: {
                ScreenHandler h = p.currentScreenHandler;
                if (h == p.playerScreenHandler) {
                    step = back();
                    return Status.RUNNING;
                }
                int cont = h.slots.size() - 36;
                Map<Item, Integer> contents = new HashMap<>();
                for (int i = 0; i < cont; i++) {
                    ItemStack s = h.getSlot(i).getStack();
                    if (s.isEmpty()) continue;
                    Item it = s.getItem();
                    int c = s.getCount();
                    Integer need = want == null ? null : want.get(it);
                    if (need != null && need > 0 && p.getInventory().getEmptySlot() >= 0) {
                        mc.interactionManager.clickSlot(h.syncId, i, 0, SlotActionType.QUICK_MOVE, p);
                        taken += c;
                        if (need - c <= 0) want.remove(it);
                        else want.put(it, need - c);
                        continue;
                    }
                    contents.merge(it, c, Integer::sum);
                }
                if (!fromShulker && cont > 0) known.put(current.asLong(), contents);
                step = Step.CLOSE;
                return Status.RUNNING;
            }
            case CLOSE: {
                p.closeHandledScreen();
                step = back();
                return Status.RUNNING;
            }
            case SH_PLACE: {
                if (shSlots.isEmpty()) {
                    if (shPlaced.isEmpty()) return stop();
                    shOpen.addAll(shPlaced);
                    shBreak.addAll(shPlaced);
                    step = Step.SH_NEXT;
                    return Status.RUNNING;
                }
                int idx = shSlots.remove(0);
                if (!isShulker(p.getInventory().getStack(idx))) return Status.RUNNING;
                BlockPos cell = pickCell(w, p);
                if (cell == null) {
                    shSlots.clear();
                    return Status.RUNNING;
                }
                Stacks.equipSlot(mc, p, idx, cfg.builderHotbarSlot);
                ActionResult r = mc.interactionManager.interactBlock(p, Hand.MAIN_HAND,
                        new BlockHitResult(new Vec3d(cell.getX() + 0.5, cell.getY(), cell.getZ() + 0.5), Direction.UP, cell.down(), false));
                if (r.isAccepted()) shPlaced.add(cell);
                return Status.RUNNING;
            }
            case SH_NEXT: {
                if (want != null && want.isEmpty()) shOpen.clear();
                current = shOpen.poll();
                if (current == null) {
                    step = Step.SH_BREAK;
                    return Status.RUNNING;
                }
                if (!BlockClassifier.isContainer(w.getBlockState(current))) return Status.RUNNING;
                fromShulker = true;
                step = Step.OPEN;
                elapsed = 0;
                return Status.RUNNING;
            }
            case SH_BREAK: {
                if (brk.busy() && brk.tick(mc, reach) == Breaker.Result.BUSY) return Status.RUNNING;
                BlockPos next = shBreak.poll();
                if (next == null) {
                    step = Step.SH_PICKUP;
                    shWait = 30;
                    return Status.RUNNING;
                }
                if (!w.getBlockState(next).isAir()) brk.start(next, cfg.autoTool, cfg.builderHotbarSlot);
                return Status.RUNNING;
            }
            case SH_PICKUP: {
                if (--shWait <= 0) return stop();
                return Status.RUNNING;
            }
            default:
                return stop();
        }
    }

    /** A free cell next to the player (3x3 ring at feet height) with open space above and a plain solid floor. */
    private BlockPos pickCell(ClientWorld w, ClientPlayerEntity p) {
        BlockPos feet = p.getBlockPos();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                BlockPos cell = feet.add(dx, 0, dz);
                if (shPlaced.contains(cell) || avoid.test(cell.asLong()) || avoid.test(cell.up().asLong())) continue;
                if (!w.getBlockState(cell).isAir() || !w.getBlockState(cell.up()).isAir()) continue;
                BlockState floor = w.getBlockState(cell.down());
                if (!floor.isSideSolidFullSquare(w, cell.down(), Direction.UP) || BlockClassifier.isContainer(floor)) continue;
                return cell;
            }
        }
        return null;
    }

    private static List<BlockPos> scan(ClientWorld w, BlockPos c, int r) {
        List<BlockPos> out = new ArrayList<>();
        BlockPos.Mutable m = new BlockPos.Mutable();
        int vr = Math.min(r, 16);
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -vr; dy <= vr; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    m.set(c.getX() + dx, c.getY() + dy, c.getZ() + dz);
                    if (!w.getChunkManager().isChunkLoaded(m.getX() >> 4, m.getZ() >> 4)) continue;
                    if (BlockClassifier.isContainer(w.getBlockState(m))) out.add(m.toImmutable());
                }
            }
        }
        out.sort(Comparator.comparingDouble(b -> b.getSquaredDistance(c)));
        return out;
    }
}
