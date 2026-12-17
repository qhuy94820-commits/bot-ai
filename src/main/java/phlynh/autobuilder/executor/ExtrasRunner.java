package phlynh.autobuilder.executor;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import phlynh.autobuilder.config.BuilderConfig;
import phlynh.autobuilder.placement.Aim;
import phlynh.autobuilder.planner.Extras;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs after all blocks: container contents, minecarts, armor stands, liquid sources, boats (in that order).
 * Rotation is applied one tick before the click so the server has seen it.
 */
public final class ExtrasRunner {
    public enum Status { RUNNING, FINISHED }

    private enum Step { NEXT, APPROACH, AIM, USE, VERIFY, OPEN, WAIT, FILL, SETTLE, CLOSE }

    private final ArrayDeque<Extras.Task> queue = new ArrayDeque<>();
    private final List<String> failed = new ArrayList<>();
    private final ArrayDeque<int[]> ops = new ArrayDeque<>();
    private int total, ok;
    private Extras.Task cur;
    private Step step = Step.NEXT;
    private int wait, tries, elapsed;
    private Item heldItem = Items.AIR;
    private Vec3d aimTarget;
    private boolean yawOnly;
    private float aimYaw, aimPitch;
    private BlockPos clickPos;
    private Direction clickSide;
    private Vec3d clickHit;
    private String fillBad = "";
    private boolean running;

    public void start(List<Extras.Task> tasks) {
        queue.clear();
        queue.addAll(tasks);
        failed.clear();
        ops.clear();
        total = tasks.size();
        ok = 0;
        cur = null;
        step = Step.NEXT;
        running = true;
    }

    public int total() {
        return total;
    }

    public int ok() {
        return ok;
    }

    public List<String> failures() {
        return failed;
    }

    private void fail(String reason) {
        failed.add(cur.kind() + " " + cur.blockPos().toShortString() + " " + reason);
        step = Step.NEXT;
    }

    private static Item itemFor(String entityId) {
        Identifier id = Identifier.tryParse(entityId);
        return id == null ? Items.AIR : Registries.ITEM.get(id);
    }

    private Vec3d focus() {
        return switch (cur.kind()) {
            case FILL, LIQUID -> Vec3d.ofCenter(cur.blockPos());
            default -> new Vec3d(cur.x(), cur.y(), cur.z());
        };
    }

    public Status tick(MinecraftClient mc, ClientPlayerEntity p, ClientWorld w, Mover mover, BuilderConfig cfg) {
        if (!running) return Status.FINISHED;
        double reach = p.getBlockInteractionRange() - cfg.reachMargin;
        switch (step) {
            case NEXT: {
                cur = queue.poll();
                if (cur == null) {
                    running = false;
                    return Status.FINISHED;
                }
                tries = 0;
                elapsed = 0;
                step = Step.APPROACH;
                return Status.RUNNING;
            }
            case APPROACH: {
                Vec3d focus = focus();
                if (Geo.eye(p).squaredDistanceTo(focus) <= reach * reach) {
                    if (mover.goal() != null) mover.cancel(p);
                    prepare(mc, p, w, reach);
                    return Status.RUNNING;
                }
                if (mover.goal() == null) {
                    if (!mover.enabled()) {
                        fail("out_of_reach_no_mover");
                        return Status.RUNNING;
                    }
                    BlockPos stand = Mover.findStand(w, focus, reach, cfg.standSearchRadius, l -> false, Geo.pos(p), false);
                    if (stand == null) {
                        fail("no_stand");
                        return Status.RUNNING;
                    }
                    mover.goTo(p, stand);
                    return Status.RUNNING;
                }
                Mover.Status st = mover.tick(p);
                if (st == Mover.Status.TIMEOUT) fail("move_timeout");
                return Status.RUNNING;
            }
            case AIM: {
                if (yawOnly) {
                    p.setYaw(aimYaw);
                } else {
                    Vec3d eye = Geo.eye(p);
                    float[] a = Aim.yawPitch(aimTarget.x - eye.x, aimTarget.y - eye.y, aimTarget.z - eye.z);
                    aimYaw = a[0];
                    aimPitch = a[1];
                    p.setYaw(aimYaw);
                    p.setPitch(aimPitch);
                }
                step = Step.USE;
                return Status.RUNNING;
            }
            case USE: {
                if (!Stacks.equip(mc, p, heldItem, cfg.builderHotbarSlot)) {
                    fail("no_item");
                    return Status.RUNNING;
                }
                boolean aimed = aimTarget == null && !yawOnly
                        || (Math.abs(MathHelper.wrapDegrees(p.getYaw() - aimYaw)) < 3f && (yawOnly || Math.abs(p.getPitch() - aimPitch) < 3f));
                if (!aimed) {
                    if (++tries > 3) fail("aim_not_applied");
                    else step = Step.AIM;
                    return Status.RUNNING;
                }
                if (cur.kind() == Extras.Kind.LIQUID || cur.kind() == Extras.Kind.BOAT) {
                    mc.interactionManager.interactItem(p, Hand.MAIN_HAND);
                } else {
                    mc.interactionManager.interactBlock(p, Hand.MAIN_HAND, new BlockHitResult(clickHit, clickSide, clickPos, false));
                }
                wait = 8;
                step = Step.VERIFY;
                return Status.RUNNING;
            }
            case VERIFY: {
                if (--wait > 0) return Status.RUNNING;
                if (verified(w)) {
                    ok++;
                    step = Step.NEXT;
                } else if (++tries < 3) {
                    step = Step.APPROACH;
                } else {
                    fail("not_confirmed");
                }
                return Status.RUNNING;
            }
            case OPEN: {
                if (p.isSneaking() && ++elapsed < 20) return Status.RUNNING;
                mc.interactionManager.interactBlock(p, Hand.MAIN_HAND,
                        new BlockHitResult(Vec3d.ofCenter(cur.blockPos()), Direction.UP, cur.blockPos(), false));
                wait = cfg.containerOpenWaitTicks;
                elapsed = 0;
                step = Step.WAIT;
                return Status.RUNNING;
            }
            case WAIT: {
                if (p.currentScreenHandler != p.playerScreenHandler) {
                    if (--wait <= 0) {
                        ScreenHandler h = p.currentScreenHandler;
                        fillBad = buildOps(h, h.slots.size() - 36, cur.items());
                        step = Step.FILL;
                    }
                } else if (++elapsed > 40) {
                    fail("open_timeout");
                }
                return Status.RUNNING;
            }
            case FILL: {
                ScreenHandler h = p.currentScreenHandler;
                if (h == p.playerScreenHandler) {
                    fail("screen_closed");
                    return Status.RUNNING;
                }
                int[] op = ops.poll();
                if (op != null) {
                    mc.interactionManager.clickSlot(h.syncId, op[0], op[1], SlotActionType.PICKUP, p);
                    return Status.RUNNING;
                }
                wait = 4;
                step = Step.SETTLE;
                return Status.RUNNING;
            }
            case SETTLE: {
                if (--wait > 0) return Status.RUNNING;
                ScreenHandler h = p.currentScreenHandler;
                StringBuilder bad = new StringBuilder(fillBad);
                int cont = h.slots.size() - 36;
                for (Extras.StackSpec s : cur.items()) {
                    Identifier id = Identifier.tryParse(s.id());
                    if (id == null || s.slot() < 0 || s.slot() >= cont || fillBad.contains(s.id())) continue;
                    ItemStack st = h.getSlot(s.slot()).getStack();
                    if (!st.isOf(Registries.ITEM.get(id)) || st.getCount() < s.count()) bad.append(s.id()).append("@mismatch ");
                }
                if (bad.length() == 0) ok++;
                else failed.add(cur.kind() + " " + cur.blockPos().toShortString() + " " + bad.toString().trim());
                step = Step.CLOSE;
                return Status.RUNNING;
            }
            case CLOSE: {
                p.closeHandledScreen();
                step = Step.NEXT;
                return Status.RUNNING;
            }
            default:
                running = false;
                return Status.FINISHED;
        }
    }

    private void prepare(MinecraftClient mc, ClientPlayerEntity p, ClientWorld w, double reach) {
        Vec3d eye = Geo.eye(p);
        Extras.Task t = cur;
        aimTarget = null;
        yawOnly = false;
        switch (t.kind()) {
            case FILL:
                step = Step.OPEN;
                return;
            case LIQUID: {
                BlockPos pos = t.blockPos();
                BlockState now = w.getBlockState(pos);
                if (Registries.BLOCK.getId(now.getBlock()).getPath().equals(t.id()) && now.getFluidState().isStill()) {
                    ok++;
                    step = Step.NEXT;
                    return;
                }
                heldItem = t.id().equals("lava") ? Items.LAVA_BUCKET : Items.WATER_BUCKET;
                if (!p.isCreative() && Stacks.count(p, heldItem) == 0) {
                    fail("no_" + Registries.ITEM.getId(heldItem).getPath());
                    return;
                }
                if (!findFace(w, p, pos, eye, reach)) {
                    fail("no_clear_face");
                    return;
                }
                aimTarget = clickHit;
                step = Step.AIM;
                return;
            }
            case BOAT: {
                heldItem = itemFor(t.id());
                if (heldItem == Items.AIR || (!p.isCreative() && Stacks.count(p, heldItem) == 0)) {
                    fail("no_item_" + t.id());
                    return;
                }
                Vec3d at = new Vec3d(t.x(), t.y(), t.z());
                if (eye.squaredDistanceTo(at) > reach * reach) {
                    fail("out_of_reach");
                    return;
                }
                aimTarget = at;
                step = Step.AIM;
                return;
            }
            case MINECART: {
                heldItem = itemFor(t.id());
                if (heldItem == Items.AIR || (!p.isCreative() && Stacks.count(p, heldItem) == 0)) {
                    fail("no_item_" + t.id());
                    return;
                }
                BlockPos pos = t.blockPos();
                if (!Registries.BLOCK.getId(w.getBlockState(pos).getBlock()).getPath().endsWith("rail")) {
                    fail("no_rail");
                    return;
                }
                clickPos = pos;
                clickSide = Direction.UP;
                clickHit = Vec3d.ofCenter(pos);
                step = Step.USE;
                return;
            }
            case ARMOR_STAND: {
                heldItem = itemFor(t.id());
                if (heldItem == Items.AIR || (!p.isCreative() && Stacks.count(p, heldItem) == 0)) {
                    fail("no_item_" + t.id());
                    return;
                }
                BlockPos floor = BlockPos.ofFloored(t.x(), t.y(), t.z()).down();
                clickPos = floor;
                clickSide = Direction.UP;
                clickHit = new Vec3d(t.x(), floor.getY() + 1, t.z());
                aimYaw = MathHelper.wrapDegrees(t.yaw() + 180f);
                yawOnly = true;
                step = Step.AIM;
                return;
            }
            default:
                fail("unsupported");
        }
    }

    private boolean findFace(ClientWorld w, ClientPlayerEntity p, BlockPos pos, Vec3d eye, double reach) {
        for (Direction d : Direction.values()) {
            BlockPos sup = pos.offset(d);
            BlockState ss = w.getBlockState(sup);
            if (ss.isAir() || ss.isReplaceable() || !ss.getFluidState().isEmpty()) continue;
            Direction side = d.getOpposite();
            Vec3d hit = Vec3d.ofCenter(sup).add(side.getOffsetX() * 0.5, side.getOffsetY() * 0.5, side.getOffsetZ() * 0.5);
            if (eye.squaredDistanceTo(hit) > reach * reach) continue;
            BlockHitResult hr = w.raycast(new RaycastContext(eye, hit, RaycastContext.ShapeType.COLLIDER,
                    RaycastContext.FluidHandling.NONE, p));
            if (hr.getType() == HitResult.Type.BLOCK && !hr.getBlockPos().equals(sup)) continue;
            clickPos = sup;
            clickSide = side;
            clickHit = hit;
            return true;
        }
        return false;
    }

    private boolean verified(ClientWorld w) {
        Extras.Task t = cur;
        switch (t.kind()) {
            case LIQUID: {
                BlockState s = w.getBlockState(t.blockPos());
                return Registries.BLOCK.getId(s.getBlock()).getPath().equals(t.id()) && s.getFluidState().isStill();
            }
            case MINECART:
            case ARMOR_STAND:
            case BOAT: {
                Identifier id = Identifier.tryParse(t.id());
                if (id == null) return false;
                double r = t.kind() == Extras.Kind.BOAT ? 3.0 : 1.5;
                Box box = new Box(t.x() - r, t.y() - r, t.z() - r, t.x() + r, t.y() + r, t.z() + r);
                return w.getOtherEntities(null, box).stream().anyMatch(e -> Registries.ENTITY_TYPE.getId(e.getType()).equals(id));
            }
            default:
                return false;
        }
    }

    /** Plans the slot clicks that move wanted stacks from the player inventory into the container slots. */
    private String buildOps(ScreenHandler h, int cont, List<Extras.StackSpec> specs) {
        ops.clear();
        Map<Integer, Integer> sim = new HashMap<>();
        StringBuilder bad = new StringBuilder();
        for (Extras.StackSpec s : specs) {
            Identifier id = Identifier.tryParse(s.id());
            Item item = id == null ? Items.AIR : Registries.ITEM.get(id);
            if (item == Items.AIR || s.count() <= 0 || s.slot() < 0 || s.slot() >= cont) {
                bad.append(s.id()).append("@bad_spec ");
                continue;
            }
            if (!h.getSlot(s.slot()).getStack().isEmpty()) {
                bad.append(s.id()).append("@occupied ");
                continue;
            }
            int src = -1;
            for (int i = cont; i < h.slots.size(); i++) {
                ItemStack st = h.getSlot(i).getStack();
                if (st.isOf(item) && sim.getOrDefault(i, st.getCount()) >= s.count()) {
                    src = i;
                    break;
                }
            }
            if (src < 0) {
                bad.append(s.id()).append("@missing ");
                continue;
            }
            int have = sim.getOrDefault(src, h.getSlot(src).getStack().getCount());
            ops.add(new int[]{src, 0});
            if (s.count() == have) {
                ops.add(new int[]{s.slot(), 0});
                sim.put(src, 0);
            } else {
                for (int k = 0; k < s.count(); k++) ops.add(new int[]{s.slot(), 1});
                ops.add(new int[]{src, 0});
                sim.put(src, have - s.count());
            }
        }
        return bad.toString();
    }
}
