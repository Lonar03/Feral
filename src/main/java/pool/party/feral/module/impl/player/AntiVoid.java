package pool.party.feral.module.impl.player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.SlabBlock;
import net.minecraft.client.entity.living.player.Input;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.gui.screen.game.inventory.SurvivalInventoryScreen;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.ArmorStandEntity;
import net.minecraft.entity.living.LivingEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ClientStatusC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerUseC2SPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Direction.Axis;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.chunk.WorldChunkSection;
import pool.party.feral.Feral;
import pool.party.feral.event.ClientRotationEvent;
import pool.party.feral.event.DispatchPacketEvent;
import pool.party.feral.event.PlayerMoveEvent;
import pool.party.feral.event.PlayerTeleportEvent;
import pool.party.feral.event.PostMotionEvent;
import pool.party.feral.event.PostPlayerInputEvent;
import pool.party.feral.event.PreAttackEvent;
import pool.party.feral.event.PreMotionEvent;
import pool.party.feral.event.PrePlayerInputEvent;
import pool.party.feral.event.PreSlotScrollEvent;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.event.RightClickMouseEvent;
import pool.party.feral.event.SendPacketEvent;
import pool.party.feral.event.SlotUpdateEvent;
import pool.party.feral.event.UseItemEvent;
import pool.party.feral.helper.LocrawHelper;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.setting.Setting;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.KeySetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.platform.ornithe.ForgeEvents.EventPriority;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.ProjectileTrajectoryRenderer;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.SimulatedPlayer;
import pool.party.feral.utility.Utils;

/** Bed Wars void saves. Frames time the egg freeze; ticks handle item use. */
public final class AntiVoid extends Module {
    private static final long FRAME_NS = 1_000_000_000L / 120;
    private static final int FIREBALL_GRACE = 5;
    private static final int DEATH_Y = 5;

    private enum Phase {
        IDLE,
        SEARCH,
        OPEN,
        CHECK,
        PULL_FIRST,
        PULL_SECOND,
        CLOSE,
        VERIFY,
        THROW,
        FLIGHT,
        WAIT_BRIDGE,
        RELEASE,
        RISE,
        MOVE
    }

    private static final EnumSet<Phase> PREPARING = EnumSet.range(Phase.OPEN, Phase.VERIFY);

    private final GroupSetting autos = add(new GroupSetting("Auto Save"));
    private final ButtonSetting eggSave = add(new ButtonSetting(autos, "Egg Save", true));
    private final SliderSetting slow = add(new SliderSetting(autos, "Slow offset", " blocks", 3, 1, 30, 1));
    private final SliderSetting fast = add(new SliderSetting(autos, "Fast offset", " blocks", 5, 1, 30, 1));
    private final SliderSetting threshold = add(new SliderSetting(autos, "Fast threshold", " b/s", 20, 1, 50, 0.5));
    private final SliderSetting depth = add(new SliderSetting(autos, "Release dist", " blocks", 8, 1, 20, 1));
    private final ButtonSetting water = add(new ButtonSetting(autos, "Water after egg", false));
    private final SliderSetting drop = add(new SliderSetting(autos, "Fallback drop", " blocks", 4, 0, 30, 1));

    private final GroupSetting pearls = add(new GroupSetting("Pearl"));
    private final ButtonSetting pearlBack = add(new ButtonSetting(pearls, "Pearl Back", true));
    private final ButtonSetting pearlSave = add(new ButtonSetting(pearls, "Pearl Catch Save", false));
    private final SliderSetting below = add(new SliderSetting(pearls, "Pearl offset", " blocks", 3, 1, 30, 1));
    private final SliderSetting aimWait = add(new SliderSetting(pearls, "Aim wait", " ticks", 2, 1, 20, 1));
    private final SliderSetting fireDelay = add(new SliderSetting(pearls, "Fireball delay", " ticks", 5, 1, 20, 1));
    private final ButtonSetting after = add(new ButtonSetting(pearls, "Egg After Pearl Catch", true));
    private final SliderSetting guard = add(new SliderSetting(pearls, "Pearl guard delay", " ms", 1500, 0, 2500, 1));

    private final GroupSetting items = add(new GroupSetting("Items"));
    private final ButtonSetting pull = add(new ButtonSetting(items, "Pull from inv", true));
    private final SliderSetting eggSlot = slot("Egg hotbar slot", 3);
    private final SliderSetting waterSlot = slot("Water hotbar slot", 4);
    private final SliderSetting pearlSlot = slot("Pearl slot", 6);
    private final SliderSetting fireSlot = slot("Fireball slot", 3);

    private final GroupSetting keys = add(new GroupSetting("Manual & Timer"));
    private final KeySetting key = add(new KeySetting(keys, "Manual key", 0));
    private final SliderSetting duration = add(new SliderSetting(keys, "Manual freeze", " ticks", 20, 5, 400, 5));
    private final ButtonSetting timer = add(new ButtonSetting(keys, "Timer if no other option", true));
    private final SliderSetting speed = add(new SliderSetting(keys, "Timer speed", "x", 1, 0.05, 5, 0.05));

    private LocalClientPlayerEntity player;
    private Phase phase = Phase.IDLE;
    private SurvivalInventoryScreen inventory;
    private Item first, second, throwing;
    private int firstSlot, secondSlot;
    private boolean waitTick, restoringSlot, protectedFall;
    private ProjectileEntity priorFireball;
    private PlayerUseC2SPacket pendingUse;
    private boolean manual, pendingEgg, abortOnLanding, keyDown, returning, aimed;
    private Vec3d anchor, motion, landing;
    private PearlBack back, arrival;
    private boolean triedBack;
    private long nextFrame, sampleTime, nextScan;
    private double throwLine, rearmY, sampleY, fallSpeed;
    private float yaw, pitch;
    private int originalSlot = -1, ticks;
    private long deadline, guardedUntil, lastKey, lastAction, retryAt;

    public AntiVoid() {
        super("Anti Void", category.player);
    }

    private <T extends Setting> T add(T setting) {
        registerSetting(setting);
        return setting;
    }

    private SliderSetting slot(String name, int preferred) {
        return add(new SliderSetting(items, name, "", "Off", preferred, 0, 9, 1));
    }

    private int minBuild() {
        return LocrawHelper.getRescueMinBuild((int) drop.getInput());
    }

    public void resetFallbackDrop() {
        drop.setValue(4);
    }

    @Override
    public void onDisable() {
        reset();
    }

    @SubscribeEvent
    public void onUnload(ForgeEvents.WorldEvent.Unload event) {
        reset();
    }

    private void reset() {
        finish();
        player = null;
        arrival = null;
        triedBack = false;
        restoringSlot = pendingEgg = keyDown = returning = protectedFall = false;
        guardedUntil = lastKey = lastAction = retryAt = 0;
        rearmY = 0;
        nextFrame = sampleTime = nextScan = 0;
        ModuleManager.timer.releaseSpeed(speed);
    }

    @SubscribeEvent
    public void onTeleport(PlayerTeleportEvent.Applying event) {
        // A repeated correction at the same origin doesn't invalidate a search.
        if (phase == Phase.SEARCH
                && event.packet.getRelativeArgs().isEmpty()
                && anchor.x == event.packet.getX()
                && anchor.y == event.packet.getY()
                && anchor.z == event.packet.getZ()) return;
        arrival = phase == Phase.FLIGHT ? back : null;
        if (anchor != null || ownsInventory()) finish();
        // A correction farther down the same fall must not start another search.
        if (arrival == null && triedBack && event.packet.getY() > minBuild() - below.getInput()) triedBack = false;
        sampleTime = nextScan = 0;
    }

    @SubscribeEvent
    public void onFrame(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.START || !currentPlayer() || mc.isPaused()) return;
        if (phase == Phase.SEARCH) back.continueSearch();
        long ns = System.nanoTime();
        if (ns < nextFrame) return;
        nextFrame = nextFrame == 0 ? ns + FRAME_NS : Math.max(ns, nextFrame + FRAME_NS);
        long now = System.currentTimeMillis();
        boolean pressed = key.isPressed();
        if (pressed && !keyDown && mc.screen == null && mc.focused && now - lastKey > 100)
            manual(now, player.velocityY * 20);
        keyDown = pressed;
        if (phase != Phase.IDLE) {
            if (first == Items.EGG) checkRelease(now);
            pin();
            return;
        }
        if (pendingEgg || !eggSave.isToggled() || !canAct()) return;
        double vy = sampleFall(ns, event.renderTickTime);
        if (player.onGround || player.velocityY >= 0 || vy >= -0.05) return;
        int min = minBuild();
        if (min > 0 && player.y <= min + offset(vy) && eggArmed(min) && !guarded(now) && !supported())
            startEgg(false, now, vy);
    }

    // Match the script's half-weighted render velocity. Ignore stalls and teleports.
    private double sampleFall(long ns, float partial) {
        double y = player.prevY + (player.y - player.prevY) * MathHelper.clamp(partial, 0, 1);
        long dt = ns - sampleTime;
        double speed = (y - sampleY) * 1e9 / dt;
        if (sampleTime == 0 || dt <= 0 || dt > 200_000_000L || Math.abs(speed) > 500) fallSpeed = Double.NaN;
        else fallSpeed = Double.isNaN(fallSpeed) ? speed : (fallSpeed + speed) * 0.5;
        sampleTime = ns;
        sampleY = y;
        return Double.isNaN(fallSpeed) ? player.velocityY * 20 : fallSpeed;
    }

    @SubscribeEvent(priority = EventPriority.LAST)
    public void onMove(PlayerMoveEvent event) {
        if (phase != Phase.IDLE || event.y >= 0 || !currentPlayer()) return;
        boolean search = pearlBack.isToggled() && !triedBack && !pendingEgg;
        if (!search && !pearlSave.isToggled()) return;
        if (player.onGround || !canAct() || Utils.isLocalPlayerSubUpdate()) return;
        int min = minBuild();
        double line = min - below.getInput();
        if (min <= 0 || player.y <= DEATH_Y || player.y > line) return;
        long now = System.currentTimeMillis();
        if (guarded(now)) return;
        if (search && available(Items.ENDER_PEARL, pearlSlot)) {
            if (player.isInWater() || player.isInLava() || player.isClimbing()) return;
            triedBack = true;
            manual = false;
            back = new PearlBack(min, canCatch());
            phase = Phase.SEARCH;
            ticks = 2;
            freeze(now + 2000);
            event.x = event.y = event.z = 0;
            back.continueSearch();
        } else if (pearlSave.isToggled() && now >= retryAt && !startCatch(false, now)) {
            retryAt = now + 250;
        }
    }

    private boolean currentPlayer() {
        return player != null && player == mc.player && LocrawHelper.canPlay();
    }

    private boolean canAct() {
        return mc.screen == null && !player.abilities.flying;
    }

    private boolean eggArmed(int min) {
        return rearmY == 0 && player.y - min >= slow.getInput() - 1;
    }

    boolean saving() {
        return phase != Phase.IDLE && currentPlayer();
    }

    // Let the restored slot survive the rest of this update, even if a builder runs later.
    public boolean usingItems() {
        return (anchor != null || ownsInventory() || restoringSlot) && currentPlayer();
    }

    boolean allowsFireball(ProjectileEntity target) {
        return phase == Phase.WAIT_BRIDGE || priorFireball != null && target == priorFireball;
    }

    void onFireballHit(ProjectileEntity target) {
        if (target == priorFireball) priorFireball = null;
    }

    // Reserve the entire descent, including the time before the lower pearl line.
    boolean protectsFall(long now) {
        if (!currentPlayer() || !isEnabled()) return false;
        if (protectedFall) return true;
        if (!canAct() || guarded(now)) return false;
        protectedFall = pearlBack.isToggled() && !triedBack && available(Items.ENDER_PEARL, pearlSlot)
                || (pendingEgg || eggSave.isToggled() && eggArmed(minBuild())) && available(Items.EGG, eggSlot)
                || canCatch();
        return protectedFall;
    }

    private boolean guarded(long now) {
        return isPearl(player.getItemInHand()) || guard.getInput() > 0 && now < guardedUntil;
    }

    private static boolean isPearl(ItemStack stack) {
        return stack != null && stack.getItem() == Items.ENDER_PEARL;
    }

    private void manual(long now, double vy) {
        lastKey = now;
        if (ModuleManager.timer.isEnabled()) {
            ModuleManager.timer.disable();
            return;
        }
        if (phase != Phase.IDLE) return;
        if (now - lastAction > 200) {
            int min = minBuild();
            boolean above = min <= 0 || player.y > min + fast.getInput();
            if ((above && !player.onGround && !supported() && startEgg(true, now, vy))
                    || (LocrawHelper.isHypixel() && startCatch(true, now))) {
                lastAction = now;
                return;
            }
        }
        if (timer.isToggled()) ModuleManager.timer.enableWithSpeed(speed);
    }

    private double offset(double vy) {
        return Math.abs(vy) >= threshold.getInput() ? fast.getInput() : slow.getInput();
    }

    private boolean supported() {
        return Utils.hasVoidSupport(MathHelper.floor(player.y) - (int) depth.getInput());
    }

    private boolean startEgg(boolean manual, long now, double vy) {
        if (!available(Items.EGG, eggSlot)) return false;
        this.manual = manual;
        int max = LocrawHelper.getRescueMaxBuild();
        pendingEgg = max > 0 && player.y > max;
        if (pendingEgg) return true;
        boolean useWater = !manual && water.isToggled() && available(Items.WATER_BUCKET, waterSlot);
        prepare(Items.EGG, eggSlot, useWater ? Items.WATER_BUCKET : null, waterSlot);
        throwLine = minBuild() + offset(vy);
        int budget = manual ? (int) duration.getInput() : 20;
        AntiFireball af = ModuleManager.antiFireball;
        priorFireball = af == null ? null : af.aimedFireball();
        ticks = FIREBALL_GRACE;
        freeze(now + (budget + (vy < -32 ? 5 : 0)) * 50L);
        return true;
    }

    private boolean hasCatchItems() {
        return available(Items.ENDER_PEARL, pearlSlot) && available(Items.FIRE_CHARGE, fireSlot);
    }

    private boolean canCatch() {
        return pearlSave.isToggled() && hasCatchItems();
    }

    private boolean startCatch(boolean manual, long now) {
        if (!hasCatchItems()) return false;
        pendingEgg = false;
        protectedFall = true;
        this.manual = manual;
        prepare(Items.ENDER_PEARL, pearlSlot, Items.FIRE_CHARGE, fireSlot);
        deadline = now + 5000;
        return true;
    }

    private void checkRelease(long now) {
        if (now > deadline) finish();
        else if (phase == Phase.WAIT_BRIDGE && (player.onGround || now >= nextScan)) {
            nextScan = now + 75;
            if (!player.onGround && !supported()) return;
            if (second != null && water.isToggled()) queueThrow(second, 1);
            else finish();
        }
    }

    @SubscribeEvent(priority = EventPriority.FIRST)
    public void onArrival(PreUpdateEvent event) {
        if (arrival != null) {
            if (currentPlayer()) arrival.arrived();
            arrival = null;
            restoringSlot = returning = false;
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onTick(PreUpdateEvent event) {
        LocalClientPlayerEntity current = LocrawHelper.canPlay() ? mc.player : null;
        if (player != current) {
            reset();
            player = current;
            keyDown = key.isPressed();
        }
        if (player == null) return;
        if (triedBack && (player.onGround || player.velocityY > 0 && player.y > minBuild() - below.getInput()))
            triedBack = false;
        if (player.onGround || LocrawHelper.isRising()) protectedFall = false;
        if (player.onGround || player.y > rearmY) rearmY = 0;
        if (player.onGround) pendingEgg = false;
        if (pendingEgg && canAct() && (manual || !guarded(System.currentTimeMillis()))) {
            int max = LocrawHelper.getRescueMaxBuild();
            if (max > 0 && player.y > max - 2) return;
            pendingEgg = false;
            startEgg(manual, System.currentTimeMillis(), player.velocityY * 20);
        }
        if (phase == Phase.IDLE) return;
        long now = System.currentTimeMillis();
        checkRelease(now);
        if (phase == Phase.IDLE) return;
        if (!manual && !(back != null ? pearlBack : first == Items.EGG ? eggSave : pearlSave).isToggled()) {
            finish();
            return;
        }
        if (priorFireball != null) {
            AntiFireball af = ModuleManager.antiFireball;
            if (ticks-- > 0 && af != null && af.aimedFireball() == priorFireball) return;
            priorFireball = null;
        }
        if (phase == Phase.SEARCH) {
            if (!canAct() || player.onGround) finish();
            else if (--ticks > 0) back.continueSearch();
            else if (back.select(canCatch())) {
                prepare(Items.ENDER_PEARL, pearlSlot, null, pearlSlot);
                prepareTick(now);
            } else fallback(now);
        } else if (phase == Phase.FLIGHT) {
            restoreSlot();
            if (player.onGround || player.y <= DEATH_Y) finish();
        } else if (ownsInventory()) prepareTick(now);
        else if (landing != null) waitForCatch(now);
        else if (mc.screen != null || phase == Phase.RELEASE) finish();
        else if (phase == Phase.THROW && back == null) throwTick(now);
    }

    private void fallback(long now) {
        back = null;
        aimed = false;
        if (!canAct() || !pearlSave.isToggled() || !startCatch(false, now)) finish();
        else prepareTick(now);
    }

    private void queueThrow(Item item, int delay) {
        throwing = item;
        ticks = delay;
        phase = Phase.THROW;
    }

    // Pearl Back dispatches after this update's look. Delayed throws use the next update.
    private void throwTick(long now) {
        if (back == null) aim();
        if (ticks > 0) {
            if (--ticks != 0) return;
            int slot = find(throwing, false);
            if (slot < 0) finish();
            else Utils.switchSlot(slot, true);
        } else if (back != null && !back.verified && !back.valid(canCatch())) {
            fallback(now);
        } else if (!dispatch()) {
            finish();
        } else if (back != null) {
            phase = Phase.FLIGHT;
            returning = true;
            aimed = false;
            // An accepted teleport ends the freeze. Bound it in case the throw is lost.
            deadline = now + (back.ticks + 10) * 50L;
        } else if (throwing == Items.EGG) {
            rearmY = throwLine + 2;
            aimed = false;
            phase = Phase.WAIT_BRIDGE;
        } else if (throwing == Items.ENDER_PEARL) {
            queueThrow(second, (int) fireDelay.getInput());
        } else if (throwing == Items.FIRE_CHARGE) {
            landing = anchor;
            unfreeze();
            deadline = now + 5000;
            phase = Phase.RISE;
        } else {
            phase = Phase.RELEASE;
        }
    }

    private void waitForCatch(long now) {
        if (player.onGround || player.y < 0) {
            finish();
        } else if (phase == Phase.RISE && player.y >= landing.y + 3) {
            if (manual || !after.isToggled()) {
                finish();
                return;
            }
            landing = new Vec3d(player.x, player.y, player.z);
            phase = Phase.MOVE;
            deadline = now + 5000;
        } else if (phase == Phase.MOVE && player.squaredDistanceTo(landing.x, landing.y, landing.z) >= 1) {
            finish();
            startEgg(true, now, player.velocityY * 20);
        }
    }

    private void freeze(long until) {
        originalSlot = player.inventory.selectedSlot;
        anchor = new Vec3d(player.x, player.y, player.z);
        motion = new Vec3d(player.velocityX, player.velocityY, player.velocityZ);
        deadline = until;
        protectedFall = true;
        returning = false;
        pin();
    }

    private boolean frozen() {
        return anchor != null && currentPlayer();
    }

    private void pin() {
        if (!frozen()) return;
        if (player.x != anchor.x || player.y != anchor.y || player.z != anchor.z)
            player.setPosition(anchor.x, anchor.y, anchor.z);
        player.velocityX = player.velocityY = player.velocityZ = 0;
        player.input.movementForward = player.input.movementSideways = 0;
        player.input.jumping = player.input.sneaking = false;
        if (player.isSprinting()) player.setSprinting(false);
    }

    private void unfreeze() {
        if (anchor == null) return;
        sampleTime = nextScan = 0;
        if (arrival == null && currentPlayer()) {
            player.velocityX = motion.x;
            player.velocityY = motion.y;
            player.velocityZ = motion.z;
        }
        restoreSlot();
        anchor = motion = null;
        if (aimed) returning = true;
        aimed = false;
    }

    // The slot is free one tick after use even while waiting for the teleport.
    private void restoreSlot() {
        if (originalSlot < 0) return;
        if (currentPlayer()) {
            Utils.switchSlot(originalSlot, phase == Phase.FLIGHT);
            restoringSlot = true;
        }
        originalSlot = -1;
    }

    private void finish() {
        priorFireball = null;
        closeInventory();
        first = second = throwing = null;
        back = null;
        unfreeze();
        phase = Phase.IDLE;
        landing = null;
    }

    private void aim() {
        // Frozen momentum is constant; calculate the throw once, then keep the same ray.
        if (!aimed) {
            yaw = player.yaw;
            pitch = throwing == Items.WATER_BUCKET ? 90 : -90;
            if (back != null) {
                yaw = back.yaw;
                pitch = back.pitch;
            } else if (throwing == Items.EGG) {
                double h = Math.hypot(motion.x, motion.z);
                if (h > 0.05) yaw = (float) Math.toDegrees(Math.atan2(-motion.x, motion.z));
                double ratio = 2 * h / (2 * h + Math.pow(Math.abs(motion.y), 0.75) + 0.0001);
                double angle = motion.y >= 0 ? 90 - ratio * 3.5 * 45 : 45 + (1 - ratio) * 0.75 * 45;
                pitch = (float) MathHelper.clamp(angle, 45, 90);
            }
            aimed = true;
        }
        RotationHelper.get().setRotations(yaw, pitch);
    }

    @SubscribeEvent(priority = EventPriority.LAST)
    public void onRotation(ClientRotationEvent event) {
        if (!currentPlayer()) return;
        if (returning) {
            if (event.yaw != null || event.pitch != null || event.scriptRotations) {
                returning = false;
                return;
            }
            float[] step = RotationUtils.stepRotation(yaw, pitch, player.yaw, player.pitch, 80);
            yaw = step[0];
            pitch = step[1];
            returning =
                    Math.abs(MathHelper.wrapDegrees(yaw - player.yaw)) >= 0.5 || Math.abs(pitch - player.pitch) >= 0.5;
        }
        if (aimed || returning) event.claimExactRotations(yaw, pitch, false);
    }

    // ---- hotbar preparation ------------------------------------------------

    public boolean ownsInventory() {
        return PREPARING.contains(phase);
    }

    private void prepare(Item first, SliderSetting firstSlot, Item second, SliderSetting secondSlot) {
        abortOnLanding = first == Items.ENDER_PEARL && !player.onGround;
        this.first = first;
        this.second = second;
        this.firstSlot = (int) firstSlot.getInput() - 1;
        this.secondSlot = (int) secondSlot.getInput() - 1;
        waitTick = false;
        phase = Phase.OPEN;
    }

    private void prepareTick(long now) {
        if (abortOnLanding && player.onGround
                || mc.screen != inventory
                || player.menu != player.playerMenu
                || player.inventory.getCursorItem() != null) {
            finish();
        } else if (waitTick) {
            waitTick = false;
        } else if (phase == Phase.CHECK) {
            phase = find(first, false) >= 0 ? Phase.PULL_SECOND : Phase.PULL_FIRST;
        } else if (phase == Phase.PULL_FIRST) {
            if (moveItem(first, firstSlot, second)) phase = Phase.PULL_SECOND;
            else finish();
        } else if (phase == Phase.PULL_SECOND) {
            if (second == null || moveItem(second, secondSlot, first)) phase = Phase.CLOSE;
            else finish();
        } else if (phase == Phase.CLOSE) {
            closeInventory();
            phase = Phase.VERIFY;
        } else checkHotbar(now);
    }

    private void checkHotbar(long now) {
        int slot = find(first, false);
        if (slot < 0 || second != null && find(second, false) < 0) {
            if (phase == Phase.VERIFY || !pull.isToggled()) {
                finish();
                return;
            }
            if (back != null) back.verified = false;
            inventory = new SurvivalInventoryScreen(player);
            player.networkHandler.sendPacket(
                    new ClientStatusC2SPacket(ClientStatusC2SPacket.Status.OPEN_INVENTORY_ACHIEVEMENT));
            mc.openScreen(inventory);
            waitTick = true;
            phase = Phase.CHECK;
        } else if (first == Items.EGG || back != null) {
            queueThrow(first, 0);
            aim();
            Utils.switchSlot(slot, true);
        } else {
            // Inventory time isn't part of the pearl catch hold.
            if (anchor == null) freeze(now + 2000);
            else deadline = now + 2000;
            queueThrow(first, (int) aimWait.getInput());
        }
    }

    private void closeInventory() {
        if (inventory != null && player == mc.player && mc.screen == inventory) player.closeMenu();
        inventory = null;
    }

    private boolean moveItem(Item item, int target, Item keep) {
        int source = find(item, pull.isToggled() && target >= 0 && target < 9);
        if (source < 9) return source >= 0;
        // Never evict the other half of the save when both prefer the same slot.
        if (keep != null && matches(player.inventory.getItem(target), keep)) {
            target = Utils.findHotbarSlot(stack -> stack == null);
            if (target < 0) target = Utils.findHotbarSlot(stack -> !matches(stack, keep));
            if (target < 0) return false;
        }
        mc.interactionManager.clickSlot(player.playerMenu.networkId, source, target, 2, player);
        waitTick = true;
        return true;
    }

    private boolean available(Item item, SliderSetting slot) {
        return find(item, pull.isToggled() && slot.getInput() > 0) >= 0;
    }

    private int find(Item item, boolean includeInventory) {
        int end = includeInventory ? 36 : 9;
        for (int slot = 0; slot < end; slot++) {
            if (matches(player.inventory.getItem(slot), item)) return slot;
        }
        return -1;
    }

    private static boolean matches(ItemStack stack, Item item) {
        return stack != null && stack.size > 0 && stack.getItem() == item;
    }

    private boolean dispatch() {
        ItemStack stack = player.getItemInHand();
        if (!matches(stack, throwing) || ForgeEvents.MinecraftForge.EVENT_BUS.post(new UseItemEvent(stack)))
            return false;
        // A queued throw could be replayed after the rescue has already given up its slot.
        if (Feral.lagHandler != null && Feral.lagHandler.isBufferingOutbound()
                || player.getItemInHand() != stack
                || !Feral.packetsHandler.matches(player.inventory.selectedSlot, yaw, pitch)) return false;
        pendingUse = new PlayerUseC2SPacket(stack);
        try {
            player.networkHandler.sendPacket(pendingUse);
            return pendingUse == null;
        } finally {
            pendingUse = null;
        }
    }

    // ---- movement and input -----------------------------------------------

    @SubscribeEvent(priority = EventPriority.LAST)
    public void onMotion(PreMotionEvent event) {
        if (!frozen()) return;
        event.setPosX(anchor.x);
        event.setPosY(anchor.y);
        event.setPosZ(anchor.z);
        event.setSprinting(false);
        event.setSneaking(false);
        if (aimed) event.setRotations(yaw, pitch);
    }

    @SubscribeEvent(priority = EventPriority.LAST)
    public void onInput(PrePlayerInputEvent event) {
        if (!frozen()) return;
        event.setForward(0);
        event.setStrafe(0);
        event.setJump(false);
        event.setSneak(false);
        pin();
    }

    @SubscribeEvent(priority = EventPriority.LAST)
    public void onPostInput(PostPlayerInputEvent event) {
        pin();
    }

    @SubscribeEvent(priority = EventPriority.LAST)
    public void onPostMotion(PostMotionEvent event) {
        restoringSlot = false;
        pin();
        // Use both search intervals. The normal movement packet now carries the winning look.
        if (phase == Phase.THROW && back != null && frozen()) throwTick(System.currentTimeMillis());
    }

    @SubscribeEvent
    public void onSend(SendPacketEvent event) {
        if (!frozen() || !(event.getPacket() instanceof PlayerMoveC2SPacket)) return;
        PlayerMoveC2SPacket move = (PlayerMoveC2SPacket) event.getPacket();
        // A correction can leave the last sent position one fall tick above the search origin.
        if (phase == Phase.SEARCH ? !move.hasPos() : !move.hasAngles()) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.FIRST)
    public void onRightClick(RightClickMouseEvent event) {
        if (usingItems()) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.FIRST)
    public void onAttack(PreAttackEvent event) {
        if (usingItems() && !(event instanceof AntiFireball.Deflection)) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.FIRST)
    public void onScroll(PreSlotScrollEvent event) {
        if (usingItems()) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.FIRST)
    public void onSlot(SlotUpdateEvent event) {
        if (usingItems()) event.setCanceled(true);
    }

    @SubscribeEvent
    public void onDispatch(DispatchPacketEvent event) {
        if (!(event.getPacket() instanceof PlayerUseC2SPacket)) return;
        PlayerUseC2SPacket use = (PlayerUseC2SPacket) event.getPacket();
        if (use == pendingUse) pendingUse = null;
        else if (phase == Phase.IDLE && currentPlayer() && use.getFace() == 255 && isPearl(use.getItemInHand()))
            guardedUntil = System.currentTimeMillis() + (long) guard.getInput();
    }

    // ---- pearl back --------------------------------------------------------

    /** One search per descent. Rank the snapped landing, including launch spread. */
    private static final class PearlBack {
        private enum Route {
            FLOOR,
            LEDGE,
            CLUTCH,
            UNSUPPORTED
        }

        private static final int MAX = 20, RADIUS = MAX * 3 / 2 + 3, WIDTH = 2 * RADIUS + 1;
        private static final double SIDE = .16F, SPREAD = .0075 * 3.5;
        private static final double[] NOISE = {0, SPREAD, SPREAD / Math.sqrt(2), SPREAD / Math.sqrt(3)};
        private static final double[] RANGE = new double[MAX + 1], DROP = new double[MAX + 1];
        private static final Direction[] SIDES = {Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};

        static {
            double speed = 1.5, gravity = 0;
            for (int t = 1; t <= MAX; t++) {
                RANGE[t] = RANGE[t - 1] + speed;
                DROP[t] = DROP[t - 1] + gravity;
                speed *= .99;
                gravity = gravity * .99 + .03;
            }
        }

        private final int min, free;
        private final Clutch clutch = (Clutch) ModuleManager.getModule(Clutch.class);
        private final List<Box> obstacles = new ArrayList<>();
        private final List<Entity> enemies = new ArrayList<>();
        private final double eye = mc.player.y + mc.player.getEyeHeight() - .1;
        private final int baseX = MathHelper.floor(mc.player.x), baseZ = MathHelper.floor(mc.player.z);
        private final int low = Math.max(0, MathHelper.floor(mc.player.y) - 2);
        private final long[] occupied = new long[WIDTH * WIDTH];
        private final WorldChunkSection[][] chunks = new WorldChunkSection[64][];
        private final BlockPos.Mutable pos = new BlockPos.Mutable();
        private final int[] tiles = new int[2048];
        private final Route[] ratings = new Route[tiles.length];
        private ItemStack blocks;
        private boolean canCatch, done, checking, verified, lastResort, sawTarget;
        private int limit, ring, cursor, clearTicks;
        private int flight, latest, changes, misses, ticks, worst, bestChanges, bestMisses;
        private double clearance, bestClearance;
        private Route trial, route;
        private Vec3d impact, landing;
        private float yaw, pitch;

        PearlBack(int min, boolean canCatch) {
            this.min = min;
            this.canCatch = canCatch;
            // Count only the unfrozen updates before Y5.
            SimulatedPlayer fall = SimulatedPlayer.forMovementPreview(new Input());
            while (limit < MAX) {
                fall.tick();
                if (fall.getPos().y <= DEATH_Y) break;
                limit++;
            }
            free = limit;
            refresh();
        }

        private void refresh() {
            int slot = clutch == null ? -1 : clutch.pickBlockSlot();
            blocks = slot < 0 ? null : mc.player.inventory.getItem(slot);
            obstacles.clear();
            enemies.clear();
            double range = RANGE[MAX] + 18;
            Box bounds = mc.player.getShape().grown(range, 256, range);
            for (Entity e : mc.world.entities) {
                if (e == mc.player
                        || !(e instanceof LivingEntity)
                        || e instanceof ArmorStandEntity
                        || !bounds.intersects(e.getShape())
                        || !e.hasCollision()
                        || !e.isAlive()) continue;
                obstacles.add(e.getShape().grown(.3, .3, .3));
                if (e instanceof PlayerEntity && !Utils.isTeammate(e)) enemies.add(e);
            }
        }

        private double enemyDistanceSq(double x, double y, double z) {
            double nearest = Double.POSITIVE_INFINITY;
            for (int i = 0; i < enemies.size(); i++) {
                Entity e = enemies.get(i);
                double dx = x - e.x, dy = Math.max(0, y - e.y), dz = z - e.z;
                nearest = Math.min(nearest, dx * dx + dy * dy + dz * dz);
            }
            return nearest;
        }

        void continueSearch() {
            if (!done) search(System.nanoTime() + 1_500_000);
        }

        boolean select(boolean catchReady) {
            if (!done) search(Long.MAX_VALUE);
            if (catchReady && (lastResort || limit > free)) return false;
            if (route != null) {
                verified = valid(catchReady);
                if (verified) return true;
            } else {
                // Terrain can arrive during the freeze. Retry an empty view once.
                if (sawTarget && (!canCatch || catchReady)) return false;
                refresh();
                clearTerrain();
            }
            canCatch = catchReady;
            route = null;
            landing = null;
            lastResort = sawTarget = false;
            limit = free;
            ring = cursor = 0;
            search(Long.MAX_VALUE);
            return route != null;
        }

        boolean valid(boolean catchReady) {
            if (catchReady && (lastResort || worst > free)) return false;
            refresh();
            clearTerrain();
            checking = true;
            boolean ok = test(yaw, pitch)
                    && flight == ticks
                    && latest <= worst
                    && trial == route
                    && landing.squaredDistanceTo(impact) < .001;
            checking = false;
            return ok;
        }

        // A fast wall must not prune a slower floor within the deadline.
        private int horizon() {
            return !lastResort && route != null && (route == Route.FLOOR || limit > free) ? worst : limit;
        }

        private void search(long until) {
            do {
                if (limit == 0 || ring > RANGE[horizon()] + 1 + SIDE) {
                    if (route != null || canCatch || lastResort || limit == MAX && !sawTarget) {
                        done = true;
                        return;
                    }
                    // No Catch: extend the safe search before relaxing enemy and spread checks.
                    lastResort = limit == MAX;
                    limit = MAX;
                    Arrays.fill(tiles, 0);
                    ring = cursor = 0;
                }
                if (ring == 0) {
                    column(baseX, baseZ);
                    ring++;
                    continue;
                }
                int offset = (cursor >> 2) - ring, sign = (cursor & 1) == 0 ? 1 : -1;
                int dx = (cursor & 2) == 0 ? offset : ring, dz = (cursor & 2) == 0 ? -ring : offset;
                column(baseX + sign * dx, baseZ + sign * dz);
                if (++cursor == 8 * ring) {
                    ring++;
                    cursor = 0;
                }
            } while (until == Long.MAX_VALUE || (cursor & 7) != 0 || System.nanoTime() < until);
        }

        // Cache only for the current search. A dispatch check always sees fresh terrain.
        private void clearTerrain() {
            Arrays.fill(tiles, 0);
            Arrays.fill(occupied, 0);
            Arrays.fill(chunks, null);
        }

        private WorldChunkSection[] sections(int x, int z) {
            int i = ((x >> 4) & 7) * 8 + ((z >> 4) & 7);
            if (chunks[i] == null)
                chunks[i] = mc.world.getChunkAt(x >> 4, z >> 4).getSections();
            return chunks[i];
        }

        private Block block(int x, int y, int z) {
            WorldChunkSection s = y < 0 || y > 255 ? null : sections(x, z)[y >> 4];
            return s == null
                    ? Blocks.AIR
                    : s.getBlockState(x & 15, y & 15, z & 15).getBlock();
        }

        private int index(int x, int z) {
            return (x - baseX + RADIUS) * WIDTH + z - baseZ + RADIUS;
        }

        private long mask(int x, int z) {
            int i = index(x, z);
            if (occupied[i] != 0) return occupied[i];
            long bits = Long.MIN_VALUE; // Distinguish cached air from an unread column.
            WorldChunkSection[] sections = sections(x, z);
            int top = Math.min(255, (int) (eye + RANGE[MAX] + 3));
            for (int y = low; y <= top; y++) {
                WorldChunkSection s = sections[y >> 4];
                if (s == null || s.isEmpty()) y |= 15;
                else if (s.getBlockState(x & 15, y & 15, z & 15).getBlock() != Blocks.AIR) bits |= 1L << (y - low);
            }
            return occupied[i] = bits;
        }

        private long targets(int x, int y, int z) {
            return mask(x, z) & (-1L << (min - low)) & ((2L << (y - low)) - 1);
        }

        private void column(int x, int z) {
            double dx = mc.player.x - x, dz = mc.player.z - z;
            double nx = MathHelper.clamp(dx, 0, 1), nz = MathHelper.clamp(dz, 0, 1);
            int end = horizon();
            double height = RANGE[end] * RANGE[end] + SIDE * SIDE - (dx - nx) * (dx - nx) - (dz - nz) * (dz - nz);
            if (height < 0) return;
            int top = Math.min(255, (int) (eye + Math.sqrt(height)));
            if (top < min) return;
            long bits = targets(x, top, z);
            if (bits == 0) return;
            sawTarget = true;
            long col = mask(x, z);
            long sideX = dx < 0 || dx > 1 ? ~mask(x + (dx < 0 ? -1 : 1), z) : 0;
            long sideZ = dz < 0 || dz > 1 ? ~mask(x, z + (dz < 0 ? -1 : 1)) : 0;
            bits &= sideX | sideZ | ~(col << 1) | ~(col >>> 1);
            for (; bits != 0; bits &= bits - 1) {
                int y = low + Long.numberOfTrailingZeros(bits);
                long bit = Long.lowestOneBit(bits);
                if (!lastResort && enemyDistanceSq(x + .5, y + 3, z + .5) <= 144) continue;
                if ((bit & sideX) != 0) face(x + nx, y + .5, z + .5, Axis.X);
                if ((bit & sideZ) != 0) face(x + .5, y + .5, z + nz, Axis.Z);
                if (eye + DROP[end] >= y + 1 && (col & bit << 1) == 0) face(x + .5, y + 1, z + .5, Axis.Y);
                if (eye < y && (col & bit >>> 1) == 0) face(x + .5, y, z + .5, Axis.Y);
            }
        }

        private void face(double x, double y, double z, Axis axis) {
            aim(x, y, z);
            boolean near = Math.abs(mc.player.x - x) + Math.abs(mc.player.z - z) < 6;
            for (double u = -.32; u <= .32; u += .64) {
                double px = axis == Axis.X ? x : x + u;
                if (near) {
                    aim(px, y, axis == Axis.X ? z + u : z);
                    aim(x, axis == Axis.Y ? y : y + u, axis == Axis.Y ? z + u : z);
                }
                for (double v = -.32; v <= .32; v += .64)
                    aim(px, axis == Axis.Y ? y : y + v, axis == Axis.Z ? z : z + (axis == Axis.X ? u : v));
            }
        }

        // Invert the hand offset and discrete drag. Reject losing tiles before tracing a ray.
        private void aim(double x, double y, double z) {
            double dx = x - mc.player.x, dz = z - mc.player.z, dy = y - eye;
            double horizontal = dx * dx + dz * dz, h2 = horizontal - SIDE * SIDE;
            int end = horizon();
            if (h2 <= 0 || dy >= 0 && h2 + dy * dy > RANGE[end] * RANGE[end]) return;
            int first = Math.max(1, (int) (Math.sqrt(h2 + (dy > 0 ? dy * dy : 0)) / 1.5));
            for (int t = first; t <= end; t++) {
                double height = dy + DROP[t];
                if (h2 + height * height > RANGE[t] * RANGE[t]) continue;
                double h = Math.sqrt(h2), prev = RANGE[t - 1];
                double part = (Math.sqrt(h2 + height * height) - prev) / (RANGE[t] - prev);
                double rise = dy + DROP[t - 1] + (DROP[t] - DROP[t - 1]) * part;
                double length = Math.sqrt(h2 + rise * rise);
                double sin = (-dx * h - dz * SIDE) / horizontal;
                double cos = (dz * h - dx * SIDE) / horizontal;
                double travel = h * prev / length;
                int px = MathHelper.floor(mc.player.x - cos * SIDE - sin * travel);
                int py = MathHelper.floor(eye + rise * prev / length - DROP[t - 1]) + 1;
                int pz = MathHelper.floor(mc.player.z - sin * SIDE + cos * travel);
                Route predicted = tile(px, py, pz);
                if (predicted == null || !competitive(predicted, t, px + .5, py, pz + .5)) return;
                float a = (float) Math.toDegrees(Math.atan2(sin, cos)),
                        b = (float) -Math.toDegrees(Math.atan2(rise, h));
                if (!test(a, b)) return;
                yaw = a;
                pitch = b;
                route = trial;
                landing = impact;
                ticks = flight;
                worst = latest;
                bestChanges = changes;
                bestMisses = misses;
                bestClearance = clearance;
                return;
            }
        }

        private boolean competitive(Route candidate, int t, double x, double y, double z) {
            if (lastResort) {
                misses = candidate == Route.UNSUPPORTED ? 27 : 0;
                clearance = enemyDistanceSq(x, y, z);
            }
            return checking || better(candidate, t, 0, t);
        }

        private boolean better(Route candidate, int time, int drift, int nominal) {
            if (route == null) return true;
            if (lastResort && misses != bestMisses) return misses < bestMisses;
            if (!lastResort && limit > free && time != worst) return time < worst;
            if (candidate != route) return candidate.ordinal() < route.ordinal();
            if (lastResort && clearance != bestClearance) return clearance > bestClearance;
            if (time != worst) return time < worst;
            return drift == bestChanges ? nominal < ticks : drift < bestChanges;
        }

        private boolean test(float yaw, float pitch) {
            float a = (float) Math.toRadians(yaw), b = (float) Math.toRadians(pitch);
            double sin = MathHelper.sin(a), cos = MathHelper.cos(a);
            Vec3d origin = new Vec3d(mc.player.x - cos * SIDE, eye, mc.player.z - sin * SIDE);
            Vec3d dir = new Vec3d(-sin * MathHelper.cos(b), -MathHelper.sin(b), cos * MathHelper.cos(b)).normalize();
            impact = null;
            clearTicks = changes = misses = 0;
            if (!trace(origin, dir.x, dir.y, dir.z)) return false;
            if (trial == Route.UNSUPPORTED) return true;
            for (int i = -1; i <= 1; i++)
                for (int j = -1; j <= 1; j++)
                    for (int k = -1; k <= 1; k++) {
                        double s = NOISE[i * i + j * j + k * k];
                        if (s == 0 || trace(origin, dir.x + i * s, dir.y + j * s, dir.z + k * s)) continue;
                        if (!lastResort || ++misses > bestMisses && route != null) return false;
                    }
            return checking || better(trial, latest, changes, flight);
        }

        private boolean empty(double x, double y, double z, double ex, double ey, double ez, double margin) {
            int bottom = MathHelper.floor(Math.min(y, ey) - margin) - low;
            int top = MathHelper.floor(Math.max(y, ey) + margin) - low;
            if (bottom < 0 || top >= 63) return false;
            long levels = (-1L << bottom) & ((2L << top) - 1);
            int x1 = MathHelper.floor(Math.max(x, ex) + margin), z1 = MathHelper.floor(Math.max(z, ez) + margin);
            int z0 = MathHelper.floor(Math.min(z, ez) - margin);
            for (int i = MathHelper.floor(Math.min(x, ex) - margin); i <= x1; i++)
                for (int j = z0; j <= z1; j++) if ((mask(i, j) & levels) != 0) return false;
            return true;
        }

        private boolean trace(Vec3d origin, double dx, double dy, double dz) {
            double x = origin.x + dx * RANGE[clearTicks], z = origin.z + dz * RANGE[clearTicks];
            double y = origin.y + (dy * RANGE[clearTicks] - DROP[clearTicks]);
            int end = checking && !lastResort ? worst : horizon();
            for (int t = clearTicks + 1; t <= end; t++) {
                double ex = origin.x + dx * RANGE[t], ez = origin.z + dz * RANGE[t];
                double ey = origin.y + (dy * RANGE[t] - DROP[t]);
                int bx = MathHelper.floor(ex), by = MathHelper.floor(ey), bz = MathHelper.floor(ez);
                if (checking && !mc.world.isChunkLoaded(pos.set(bx, by, bz))) return false;
                // Skip a common prefix only if the entire spread is clear of terrain and entities.
                double margin = impact == null && !checking && clearTicks == t - 1 ? SPREAD * RANGE[t] + 1e-8 : 0;
                Vec3d from = null, to = null;
                for (int i = 0; i < obstacles.size(); i++) {
                    Box box = obstacles.get(i);
                    if (box.minX > Math.max(x, ex) + margin
                            || box.maxX < Math.min(x, ex) - margin
                            || box.minZ > Math.max(z, ez) + margin
                            || box.maxZ < Math.min(z, ez) - margin
                            || box.minY > Math.max(y, ey) + margin
                            || box.maxY < Math.min(y, ey) - margin) continue;
                    margin = 0;
                    if (from == null) {
                        from = new Vec3d(x, y, z);
                        to = new Vec3d(ex, ey, ez);
                    }
                    if (box.clip(from, to) != null) return false;
                }
                if (margin > 0 && empty(x, y, z, ex, ey, ez, margin)) clearTicks = t;
                else if (!empty(x, y, z, ex, ey, ez, 0)) {
                    Block block = block(bx, by, bz);
                    if (BlockUtils.isFluid(block)) return false;
                    boolean hit = block.isCube()
                            && block.isOpaque()
                            && (MathHelper.floor(x) != bx || MathHelper.floor(y) != by || MathHelper.floor(z) != bz);
                    if (!hit) {
                        if (from == null) {
                            from = new Vec3d(x, y, z);
                            to = new Vec3d(ex, ey, ez);
                        }
                        hit = checking
                                ? ProjectileTrajectoryRenderer.getNearestBlockCollision(from, to, false).hit != null
                                : mc.world.rayTrace(from, to, false, false, false) != null;
                    }
                    if (hit) return landed(x, y, z, t);
                }
                x = ex;
                y = ey;
                z = ez;
            }
            return false;
        }

        private boolean landed(double x, double y, double z, int t) {
            int px = MathHelper.floor(x), py = MathHelper.floor(y), pz = MathHelper.floor(z);
            boolean air = !checking && py >= low && (mask(px, pz) & (1L << (py - low))) == 0;
            Vec3d feet = air
                    ? (impact != null && impact.x == px + .5 && impact.y == py + 1 && impact.z == pz + .5
                            ? impact
                            : new Vec3d(px + .5, py + 1, pz + .5))
                    : ProjectileTrajectoryRenderer.pearlTeleport(new Vec3d(x, y, z));
            if (impact == null) {
                trial = tile(px, (int) feet.y, pz);
                if (trial == null || !competitive(trial, t, feet.x, feet.y, feet.z)) return false;
                impact = feet;
                flight = latest = t;
                return true;
            }
            double d = impact.squaredDistanceTo(feet);
            if (d > 2) return false;
            if (d > .001) {
                Route other = tile(px, (int) feet.y, pz);
                if (other == null || other == Route.UNSUPPORTED) return false;
                if (other.ordinal() > trial.ordinal()) trial = other;
                changes++;
            }
            latest = Math.max(latest, t);
            return checking || lastResort || better(trial, latest, changes, flight);
        }

        private static boolean solid(Block block) {
            return BlockUtils.isNormalBlock(block) || block instanceof SlabBlock;
        }

        private boolean supported(int x, int y, int z) {
            for (long bits = targets(x, y, z); bits != 0; bits &= bits - 1)
                if (solid(block(x, low + Long.numberOfTrailingZeros(bits), z))) return true;
            return false;
        }

        // Adjacent samples frequently snap to the same tile. Cache rejected tiles too.
        private Route tile(int x, int y, int z) {
            int key = index(x, z) * 512 + y, i = (key * 0x9E3779B9) >>> 21;
            if (tiles[i] != key) {
                tiles[i] = key;
                ratings[i] = classify(x, y, z);
            }
            return ratings[i];
        }

        private Route classify(int x, int y, int z) {
            if (y <= min) return null;
            long bits = mask(x, z);
            if ((bits & (3L << (y - low))) != 0) return null;
            int ground = low + 63 - Long.numberOfLeadingZeros(bits & ((1L << (y - low)) - 1));
            if (ground >= Math.max(min, y - 4)) {
                if (!solid(block(x, ground, z)) || !lastResort && enemyDistanceSq(x + .5, ground + 1, z + .5) <= 225)
                    return null;
                for (int i = x - 1; i <= x + 1; i++)
                    for (int j = z - 1; j <= z + 1; j++) if (!supported(i, ground, j)) return Route.LEDGE;
                return Route.FLOOR;
            }
            if (!checking && !lastResort && limit == free && (route == Route.FLOOR || route == Route.LEDGE))
                return null;
            // Leave a block of fall for Clutch to turn before placement.
            int max = LocrawHelper.getRescueMaxBuild(), place = y - 2;
            if (blocks != null
                    && place >= min
                    && (max == 0 || place <= max)
                    && (lastResort || enemyDistanceSq(x + .5, place + 1, z + .5) > 225)) {
                for (Direction side : SIDES) {
                    int sx = x + side.getOffsetX(), sz = z + side.getOffsetZ();
                    if ((mask(sx, sz) & (1L << (place - low))) == 0) continue;
                    Block support = block(sx, place, sz);
                    if ((solid(support) || support == Blocks.BARRIER)
                            && BlockUtils.canPlaceBlockOnSide(blocks, new BlockPos(sx, place, sz), side.getOpposite()))
                        return Route.CLUTCH;
                }
            }
            return lastResort ? Route.UNSUPPORTED : null;
        }

        void arrived() {
            if (mc.player.squaredDistanceTo(landing.x, landing.y, landing.z) > 2.01) return;
            mc.player.velocityX = mc.player.velocityY = mc.player.velocityZ = 0;
            if (route == Route.CLUTCH || route == Route.UNSUPPORTED && blocks != null) clutch.requestVoidRescue();
        }
    }
}
