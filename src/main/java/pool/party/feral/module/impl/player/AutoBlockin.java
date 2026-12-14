package pool.party.feral.module.impl.player;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.block.BedBlock;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.client.entity.living.player.Input;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.render.Window;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import pool.party.feral.event.ClientRotationEvent;
import pool.party.feral.event.GameTickEvent;
import pool.party.feral.event.PostPlayerInputEvent;
import pool.party.feral.event.PrePlayerInteractEvent;
import pool.party.feral.helper.KeyInputTracker;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorKeyBinding;
import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.ItemListSetting;
import pool.party.feral.module.setting.impl.KeySetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.BuilderPlacer;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.Utils;

public class AutoBlockin extends Module {
    private static final Direction[] SIDES = {Direction.SOUTH, Direction.WEST, Direction.NORTH, Direction.EAST};
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final int MAX_EXTENSIONS = 5;

    private final SliderSetting speed = new SliderSetting("Aim speed", "%", 50, 0, 100, 1);
    private final ButtonSetting requireGround = new ButtonSetting("On ground", false);
    private final ButtonSetting disableInCreative = new ButtonSetting("Disable in creative", true);
    private final ButtonSetting skipNearBed = new ButtonSetting("Skip near bed", true);
    private final KeySetting activationKey = new KeySetting("Activation key", 0);
    private final ButtonSetting hold = new ButtonSetting("Hold to use", true);
    private final SliderSetting showProgress =
            new SliderSetting("Show progress", true, 0, new String[] {"Circle", "Percentage"});
    private final ButtonSetting ignoreBlocksToggle = new ButtonSetting("Ignore blocks", false);
    private final ItemListSetting ignoredBlocks = new ItemListSetting("Items");

    private final Set<BlockPos> attempted = new HashSet<>();
    private LocalClientPlayerEntity player;
    private LocalClientPlayerEntity returning;
    private double lastY;
    private int facing;
    private int previousSlot = -1;
    private int equippedSlot = -1;
    private boolean keyDown;
    private boolean wheelPressed;
    private boolean suppressing;
    private Float centerYaw;
    private float progress;
    private float[] rotation;

    // Each discovered support points back toward the wall or roof it extends.
    private final ArrayDeque<BlockPos> frontier = new ArrayDeque<>();
    private final Map<BlockPos, BlockPos> next = new HashMap<>();
    private BlockPos origin, target;
    private int roofRetry;
    private Vec3d eye;
    private Direction face;
    private float[] aim;
    private double bestCost;

    public AutoBlockin() {
        super("AutoBlockin", Module.category.player);
        this.liteModule = true;
        this.closetModule = true;
        this.registerSetting(this.activationKey);
        this.registerSetting(this.hold);
        this.registerSetting(this.speed);
        this.registerSetting(this.requireGround);
        this.registerSetting(this.disableInCreative);
        this.registerSetting(this.skipNearBed);
        this.registerSetting(this.showProgress);
        this.registerSetting(this.ignoreBlocksToggle);
        this.registerSetting(this.ignoredBlocks);
    }

    @Override
    public void guiUpdate() {
        this.ignoredBlocks.setVisible(this.ignoreBlocksToggle.isToggled(), this);
    }

    @Override
    public void onDisable() {
        this.reset();
        this.keyDown = this.wheelPressed = false;
        // Module.disable unregisters us before this callback. Finish just the turn home.
        if (this.returning != null) ForgeEvents.MinecraftForge.EVENT_BUS.register(this);
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldUnload(ForgeEvents.WorldEvent.Unload event) {
        this.reset();
        this.endReturn();
        this.keyDown = this.wheelPressed = false;
    }

    public boolean isBuilding() {
        return this.player != null && this.player == mc.player;
    }

    private boolean canBuild() {
        return Utils.nullCheck()
                && mc.interactionManager != null
                && Utils.tabbedIn()
                && mc.getCamera() == mc.player
                && mc.player.vehicle == null
                && !mc.player.isSpectator()
                && !mc.player.hasItemInUse()
                && (!this.disableInCreative.isToggled() || !mc.player.abilities.creativeMode)
                && (!this.requireGround.isToggled() || mc.player.onGround);
    }

    @ForgeEvents.SubscribeEvent
    public void onWheel(ForgeEvents.MouseEvent event) {
        int key = this.activationKey.getKey();
        if (this.isEnabled()
                && Utils.tabbedIn()
                && (key == 1069 && event.dwheel > 0 || key == 1070 && event.dwheel < 0)) {
            this.wheelPressed = true;
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onTick(GameTickEvent event) {
        if (!this.isEnabled()) return;
        int key = this.activationKey.getKey();
        boolean wheel = key == 1069 || key == 1070;
        boolean down = !wheel && this.activationKey.isPressed();
        boolean pressed = wheel ? this.wheelPressed : down && !this.keyDown;
        this.keyDown = down;
        this.wheelPressed = false;
        if (this.player != null) {
            boolean stop = !wheel && this.hold.isToggled() ? !down : pressed;
            if (key == 0 || stop || !this.isBuilding() || !this.canBuild()) this.reset();
        } else if (pressed && this.canBuild()) {
            this.returning = null;
            this.player = mc.player;
            float quadrant = this.player.yaw / 90.0F;
            this.facing = Math.round(Math.abs(quadrant)) * (quadrant < 0.0F ? -1 : 1);
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOWEST)
    public void onClientRotation(ClientRotationEvent event) {
        if (this.player == null && this.returning == null) return;
        if (event.yaw != null || event.pitch != null || event.scriptRotations) {
            this.reset();
            this.endReturn();
            return;
        }
        if (this.isBuilding() && this.canBuild() && this.build(event)) return;
        if (this.player != null) this.reset();
        if (this.returning == null) return;
        if (this.returning != mc.player
                || !Utils.tabbedIn()
                || mc.getCamera() != mc.player
                || mc.player.vehicle != null
                || turnCost(mc.player.yaw, mc.player.pitch) < 1.0) {
            this.endReturn();
            return;
        }
        float[] next = this.turn(mc.player.yaw, mc.player.pitch);
        event.claimExactRotations(next[0], next[1], false);
        RotationHelper.get().forceMovementFix = true;
    }

    private void endReturn() {
        this.returning = null;
        if (!this.isEnabled()) ForgeEvents.MinecraftForge.EVENT_BUS.unregister(this);
    }

    private boolean build(ClientRotationEvent event) {
        BlockPos feet = new BlockPos(this.player);
        int roofSlot = Utils.bestHotbarSlot(this::usable, AutoBlockin::strength);
        if (roofSlot < 0) return false;
        if (Math.abs(this.player.y - this.lastY) > 0.01) this.attempted.clear();
        this.lastY = this.player.y;
        this.updateProgress(feet);
        double x = this.player.x - feet.getX();
        double z = this.player.z - feet.getZ();
        this.centerYaw = x < 0.31 || x > 0.69 || z < 0.31 || z > 0.69
                ? RotationUtils.angle(feet.getX() + 0.5, feet.getZ() + 0.5)
                : null;

        this.findTarget(feet);
        if (this.target == null) {
            if (this.player.onGround && this.centerYaw == null) return false;
            // Movement is remapped separately; centering alone never needs a head turn.
            this.rotation = RotationUtils.serverRotations;
        } else {
            // Select before the controller tick so vanilla syncs the slot while we aim.
            int selected = this.player.inventory.selectedSlot;
            if (selected != this.equippedSlot) this.previousSlot = selected;
            this.equippedSlot = this.pickSlot(feet.up(2), roofSlot);
            this.player.inventory.selectedSlot = this.equippedSlot;
            this.rotation = this.turn(this.aim[0], this.aim[1]);
        }
        event.claimExactRotations(this.rotation[0], this.rotation[1], true);
        return true;
    }

    private static double turnCost(float yaw, float pitch) {
        float[] from = RotationUtils.serverRotations;
        double dy = MathHelper.wrapDegrees(yaw - from[0]), dp = pitch - from[1];
        return dy * dy + dp * dp;
    }

    private float[] turn(float yaw, float pitch) {
        float[] from = RotationUtils.serverRotations;
        double speed = this.speed.getInput() / 100.0;
        double distance = Math.sqrt(turnCost(yaw, pitch));
        // Cap the whole arc, then ease into the face without stalling on a mouse step.
        double limit = Math.max(3 + 15 * speed, 180 * speed * speed);
        double step = Math.min(limit, Math.max(3, distance * (0.5 + 0.5 * speed)));
        float[] next = BuilderPlacer.stepTowards(from, yaw, pitch, step);
        return RotationUtils.fixRotation(next[0], next[1], from[0], from[1]);
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOWEST)
    public void onMovementInput(PostPlayerInputEvent event) {
        if (this.ownsRotation() && this.canBuild()) {
            Input input = this.player.input;
            input.movementForward = this.centerYaw == null ? 0.0F : (input.sneaking ? 0.3F : 1.0F);
            input.movementSideways = 0.0F;
            if (this.centerYaw != null) RotationHelper.remapMovement(input, this.centerYaw, this.rotation[0]);
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LAST)
    public void onInteract(PrePlayerInteractEvent event) {
        if (!this.ownsRotation() || !this.canBuild()) return;
        IAccessorKeyBinding attack = (IAccessorKeyBinding) mc.options.attackKey;
        IAccessorKeyBinding use = (IAccessorKeyBinding) mc.options.useKey;
        attack.setPressed(false);
        use.setPressed(false);
        attack.setPressTime(0);
        use.setPressTime(0);
        this.suppressing = true;
        HitResult hit = mc.crosshairTarget;
        if (this.target == null || this.player.inventory.selectedSlot != this.equippedSlot) return;
        ItemStack held = this.player.getDisplayItemInHand();
        if (!BuilderPlacer.isPlacementHit(hit, this.target)
                || hit.face != this.face
                || !this.canFill(this.target)
                || !this.usable(held)
                || BlockUtils.isInteractable(hit)
                || !BlockUtils.canPlaceBlockOnSide(held, hit.getPos(), hit.face)) return;
        // Let Minecraft drain one click, use the picked face and swing.
        this.attempted.add(this.target);
        use.setPressTime(1);
    }

    private boolean ownsRotation() {
        RotationHelper helper = RotationHelper.get();
        return this.isBuilding()
                && this.rotation != null
                && helper.ownsServerRelativeMovement()
                && Float.valueOf(this.rotation[0]).equals(helper.getServerYaw())
                && Float.valueOf(this.rotation[1]).equals(helper.getServerPitch());
    }

    // Placement order: finish the current chain, then roof, then walls in facing order.
    private void findTarget(BlockPos feet) {
        Vec3d previous = this.eye;
        this.eye = this.player.getEyePosition(1);
        if (!feet.equals(this.origin)) {
            this.origin = feet;
            this.roofRetry = 0;
        } else if (this.target != null) {
            boolean placed = !isOpen(this.target);
            BlockPos pos = placed ? this.next.get(this.target) : this.target;
            if (pos != null && this.validRoute(pos)) {
                if (!placed && this.eye.squaredDistanceTo(previous) < 1.0E-6) {
                    BlockPos support = pos.offset(this.face.getOpposite());
                    if (this.canClick(support) && this.visible(support, this.face, this.aim)) return;
                }
                if (this.aimAt(pos)) return;
            }
        }

        this.target = null;
        this.next.clear();
        BlockPos roof = feet.up(2);
        boolean needsRoof = this.canFill(roof);
        if (needsRoof && this.aimAt(roof)) return;
        // Space out failed roof searches while placing walls, but retry before finishing.
        boolean retry = needsRoof && this.roofRetry-- > 0;
        if (needsRoof && !retry) {
            this.frontier.add(roof);
            if (this.extend()) return;
            this.roofRetry = 3;
        }
        for (int i = 0; i < 8; i++) {
            BlockPos pos = feet.offset(SIDES[(this.facing + i / 2) & 3]).up(i & 1);
            if (!this.canFill(pos)) continue;
            if (this.aimAt(pos)) {
                this.frontier.clear();
                return;
            }
            this.frontier.add(pos);
        }
        if (!this.extend() && retry) {
            this.frontier.add(roof);
            this.extend();
        }
    }

    // Breadth first: fewest extra blocks, then smallest turn within that layer.
    private boolean extend() {
        if (this.frontier.isEmpty()) return false;
        double reach = mc.interactionManager.getReach();
        this.next.clear();
        for (BlockPos goal : this.frontier) this.next.put(goal, null);
        this.bestCost = Double.POSITIVE_INFINITY;
        for (int depth = 0; depth <= MAX_EXTENSIONS && !this.frontier.isEmpty(); depth++) {
            for (int n = this.frontier.size(); n > 0 && this.bestCost > 0; n--) {
                BlockPos goal = this.frontier.remove();
                for (Direction side : DIRECTIONS) {
                    BlockPos pos = goal.offset(side);
                    if (pos.getY() < 0
                            || pos.getY() >= 256
                            || this.next.containsKey(pos)
                            || BlockUtils.dist2PointAABB(this.eye, pos) > reach * reach) continue;
                    Direction face = side.getOpposite();
                    if (!isOpen(pos)) {
                        if (depth > 0) this.consider(goal, pos, face);
                    } else if (this.target == null
                            && depth < MAX_EXTENSIONS
                            && this.facesEye(BuilderPlacer.blockBox(pos), face)) {
                        this.next.put(pos, goal);
                        this.frontier.add(pos);
                    }
                }
            }
            if (this.target != null) break;
        }
        this.frontier.clear();
        if (this.target == null) this.next.clear();
        return this.target != null;
    }

    private boolean validRoute(BlockPos pos) {
        for (; pos != null; pos = this.next.get(pos)) {
            if (!this.canFill(pos)) return false;
        }
        return true;
    }

    private boolean canFill(BlockPos pos) {
        return isOpen(pos)
                && !this.attempted.contains(pos)
                && !this.nearBed(pos)
                && mc.world.isUnobstructed(BuilderPlacer.blockBox(pos), null);
    }

    private boolean nearBed(BlockPos pos) {
        return this.skipNearBed.isToggled()
                && (BlockUtils.getBlock(pos) instanceof BedBlock || BlockUtils.isAdjacentToBed(pos));
    }

    private static boolean isOpen(BlockPos pos) {
        Block block = BlockUtils.getBlock(pos);
        return block == Blocks.AIR
                || block == Blocks.WATER
                || block == Blocks.FLOWING_WATER
                || block == Blocks.TALLGRASS;
    }

    // Aim on the actual support face, keeping an already aligned ray.
    private boolean aimAt(BlockPos pos) {
        this.bestCost = Double.POSITIVE_INFINITY;
        for (Direction side : DIRECTIONS) {
            this.consider(pos, pos.offset(side), side.getOpposite());
            if (this.bestCost == 0) break;
        }
        return this.bestCost < Double.POSITIVE_INFINITY;
    }

    private boolean canClick(BlockPos pos) {
        Block block = BlockUtils.getBlock(pos);
        return !block.canBeReplaced(mc.world, pos) && (this.player.isSneaking() || !BlockUtils.isInteractable(block));
    }

    private boolean facesEye(Box box, Direction face) {
        int x = face.getOffsetX(), y = face.getOffsetY(), z = face.getOffsetZ();
        if (x != 0) return x > 0 ? this.eye.x > box.maxX : this.eye.x < box.minX;
        if (y != 0) return y > 0 ? this.eye.y > box.maxY : this.eye.y < box.minY;
        return z > 0 ? this.eye.z > box.maxZ : this.eye.z < box.minZ;
    }

    private void consider(BlockPos pos, BlockPos support, Direction face) {
        if (this.bestCost == 0 || !this.canClick(support)) return;
        Box box = BlockUtils.getBlockSelectionBox(support);
        if (!this.facesEye(box, face) || this.next.get(pos) != null && !this.validRoute(pos)) return;
        double limit = this.bestCost;
        if (this.visible(support, face, RotationUtils.serverRotations)) {
            this.aim = RotationUtils.serverRotations;
            this.bestCost = 0;
        } else {
            this.closestPoint(support, face, box);
        }
        if (this.bestCost < limit) {
            this.target = pos;
            this.face = face;
        }
    }

    // Refine in face coordinates before tracing. Only probe edges if the best point is blocked.
    private void closestPoint(BlockPos support, Direction face, Box box) {
        double u = 0, v = 0, score = Double.POSITIVE_INFINITY;
        float[] candidate = null;
        for (double radius = 1; radius >= 1.0 / 32; radius *= .5) {
            double baseU = u, baseV = v;
            for (int i = 0; i < 9; i++) {
                double a = baseU + (i % 3 - 1) * radius, b = baseV + (i / 3 - 1) * radius;
                if (Math.abs(a) > 1 || Math.abs(b) > 1 || i == 4 && radius < 1) continue;
                float[] look = this.angles(box, face, a, b);
                double cost = turnCost(look[0], look[1]);
                if (cost >= score) continue;
                score = cost;
                candidate = look;
                u = a;
                v = b;
            }
        }
        if (score >= this.bestCost || this.tryAim(support, face, candidate)) return;
        for (int i = 0; i < 9; i++) {
            this.tryAim(support, face, this.angles(box, face, i % 3 - 1, i / 3 - 1));
        }
    }

    private float[] angles(Box box, Direction face, double u, double v) {
        int dx = face.getOffsetX();
        double x = coordinate(box.minX, box.maxX, dx, u);
        double y = coordinate(box.minY, box.maxY, face.getOffsetY(), dx != 0 ? u : v);
        double z = coordinate(box.minZ, box.maxZ, face.getOffsetZ(), v);
        float[] look = RotationUtils.getRotationsFromEye(this.eye, x, y, z);
        if (x == this.eye.x && z == this.eye.z) look[0] = RotationUtils.serverRotations[0];
        return look;
    }

    private static double coordinate(double min, double max, int normal, double fraction) {
        return normal == 0 ? min + (max - min) * (.5 + .48 * fraction) : normal > 0 ? max : min;
    }

    private boolean tryAim(BlockPos support, Direction face, float[] look) {
        float[] from = RotationUtils.serverRotations;
        float[] fixed = RotationUtils.fixRotation(look[0], look[1], from[0], from[1]);
        double cost = turnCost(fixed[0], fixed[1]);
        if (cost >= this.bestCost || !this.visible(support, face, fixed)) return false;
        this.aim = fixed;
        this.bestCost = cost;
        return true;
    }

    private boolean visible(BlockPos support, Direction face, float[] look) {
        HitResult hit = BuilderPlacer.rayTrace(this.eye, look[0], look[1]);
        return BuilderPlacer.hitsFace(hit, support, face)
                && !RotationUtils.isPathBlockedByEntity(this.eye, hit.facePos, this.player);
    }

    // Hotbar selection
    private boolean usable(ItemStack stack) {
        return BuilderPlacer.isFullBlock(stack)
                && (!this.ignoreBlocksToggle.isToggled() || !this.ignoredBlocks.matches(stack));
    }

    private static float strength(ItemStack stack) {
        return BlockUtils.getFistBreakTicks(((BlockItem) stack.getItem()).getBlock());
    }

    private int pickSlot(BlockPos roof, int roofSlot) {
        if (this.target.equals(roof)) return roofSlot;
        ItemStack strongest = this.player.inventory.items[roofSlot];
        boolean reserve = strongest.size == 1 && this.canFill(roof);
        return Utils.bestHotbarSlot(this::usable, stack -> {
            if (reserve && stack == strongest) return -1;
            return blockPreference(((BlockItem) stack.getItem()).getBlock());
        });
    }

    private static int blockPreference(Block block) {
        if (block == Blocks.OBSIDIAN) return 4;
        if (block == Blocks.COBBLESTONE
                || block == Blocks.PLANKS
                || block == Blocks.LOG
                || block == Blocks.LOG2
                || block == Blocks.END_STONE) return 3;
        if (block == Blocks.STONE
                || block == Blocks.GRASS
                || block == Blocks.DIRT
                || block == Blocks.GLASS
                || block == Blocks.SANDSTONE
                || block == Blocks.BRICKS
                || block == Blocks.NETHERRACK
                || block == Blocks.STAINED_HARDENED_CLAY) return 2;
        return block == Blocks.WOOL ? 1 : 0;
    }

    private void updateProgress(BlockPos feet) {
        if (this.showProgress.getInput() < 0) return;
        int total = 0, filled = 0;
        for (int i = 0; i < 9; i++) {
            BlockPos pos = i == 8 ? feet.up(2) : feet.offset(SIDES[i / 2]).up(i & 1);
            if (this.nearBed(pos)) continue;
            total++;
            if (!isOpen(pos)) filled++;
        }
        this.progress = total == 0 ? 0 : (float) filled / total;
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderTick(ForgeEvents.TickEvent.RenderTickEvent event) {
        if (event.phase != ForgeEvents.TickEvent.Phase.END
                || !this.isBuilding()
                || !Utils.tabbedIn()
                || this.showProgress.getInput() < 0
                || this.progress <= 0) return;
        Window window = new Window(mc);
        float x = window.getWidth() / 2.0F;
        float y = window.getHeight() / 2.0F;
        if (this.showProgress.getInput() == 1) {
            String text = Math.round(this.progress * 100) + "%";
            mc.textRenderer.drawWithShadow(text, x - mc.textRenderer.getWidth(text) / 2.0F, y + 12, 0xFFFFFFFF);
        } else {
            int green = Math.round(255 * this.progress);
            int color = 0xFF000000 | (255 - green) << 16 | green << 8;
            RenderUtils.draw2DCircle(x, y, 10, 100, 3, 0, 0, 0, 0.5F);
            RenderUtils.draw2DCircleArc(x, y, 10, 90, 90 + 360 * this.progress, 3, color);
        }
    }

    private void reset() {
        if (this.suppressing && Utils.tabbedIn()) {
            ((IAccessorKeyBinding) mc.options.attackKey)
                    .setPressed(KeyInputTracker.isPhysicallyDown(mc.options.attackKey.getKeyCode()));
            ((IAccessorKeyBinding) mc.options.useKey)
                    .setPressed(KeyInputTracker.isPhysicallyDown(mc.options.useKey.getKeyCode()));
        }
        this.suppressing = false;
        if (this.player != null && this.previousSlot >= 0 && this.player.inventory.selectedSlot == this.equippedSlot) {
            this.player.inventory.selectedSlot = this.previousSlot;
        }
        if (this.rotation != null) this.returning = this.player;
        this.player = null;
        this.origin = this.target = null;
        this.next.clear();
        this.frontier.clear();
        this.attempted.clear();
        this.previousSlot = this.equippedSlot = -1;
        this.rotation = this.aim = null;
        this.progress = 0;
    }
}
