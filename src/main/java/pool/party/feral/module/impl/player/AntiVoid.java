package pool.party.feral.module.impl.player;

import java.util.EnumSet;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.gui.screen.game.inventory.SurvivalInventoryScreen;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ClientStatusC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerUseC2SPacket;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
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
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.Utils;

/** Bed Wars bridge egg and pearl catch. Frames time the egg freeze; ticks handle item use. */
public final class AntiVoid extends Module {
    private static final long FRAME_NS = 1_000_000_000L / 120;
    private static final int FIREBALL_GRACE = 5;

    private enum Phase {
        IDLE,
        OPEN,
        CHECK,
        PULL_FIRST,
        PULL_SECOND,
        CLOSE,
        VERIFY,
        THROW,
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
    private long nextFrame, sampleTime, nextScan;
    private double throwLine, rearmY, sampleY, fallSpeed;
    private float yaw, pitch;
    private int originalSlot, ticks;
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
        int min = LocrawHelper.getMinBuild();
        return min > 0 ? min : Math.max(0, LocrawHelper.getSpawnY() - (int) drop.getInput());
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
        restoringSlot = pendingEgg = keyDown = returning = protectedFall = false;
        guardedUntil = lastKey = lastAction = retryAt = 0;
        rearmY = 0;
        nextFrame = sampleTime = nextScan = 0;
        ModuleManager.timer.releaseSpeed(speed);
    }

    @SubscribeEvent
    public void onTeleport(PlayerTeleportEvent.Applying event) {
        // Never pin over a correction. The expected pearl teleport belongs to the unfrozen RISE phase.
        if (anchor != null || ownsInventory()) finish();
        sampleTime = nextScan = 0;
    }

    @SubscribeEvent
    public void onFrame(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.START || !currentPlayer() || mc.isPaused()) return;
        long ns = System.nanoTime();
        if (ns < nextFrame || !player.isAlive()) return;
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
        if (phase != Phase.IDLE || !pearlSave.isToggled() || event.y >= 0 || !currentPlayer()) return;
        if (player.onGround || !canAct() || Utils.isLocalPlayerSubUpdate()) return;
        int min = minBuild();
        if (min <= 0 || player.y + event.y > min - below.getInput()) return;
        long now = System.currentTimeMillis();
        if (now >= retryAt && !guarded(now) && !startCatch(false, now)) retryAt = now + 250;
    }

    private boolean currentPlayer() {
        return player != null && player == mc.player;
    }

    private boolean canAct() {
        return mc.screen == null && !player.abilities.flying && !player.isSpectator();
    }

    private boolean eggArmed(int min) {
        return rearmY == 0 && player.y - min >= slow.getInput() - 1;
    }

    boolean saving() {
        return phase != Phase.IDLE && player == mc.player;
    }

    // Let the restored slot survive the rest of this update, even if a builder runs later.
    public boolean usingItems() {
        return player == mc.player && (anchor != null || ownsInventory() || restoringSlot);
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
        protectedFall = (pendingEgg || eggSave.isToggled() && eggArmed(minBuild())) && available(Items.EGG, eggSlot)
                || pearlSave.isToggled() && hasCatchItems();
        return protectedFall;
    }

    private boolean guarded(long now) {
        if (guard.getInput() == 0) {
            guardedUntil = 0;
            return false;
        }
        return now < guardedUntil || isPearl(player.getItemInHand());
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
        int max = LocrawHelper.getMaxBuild();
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

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onTick(PreUpdateEvent event) {
        LocalClientPlayerEntity current = Utils.nullCheck() && mc.player.isAlive() ? mc.player : null;
        if (player != current) {
            reset();
            player = current;
        }
        if (player == null) return;
        if (player.onGround || LocrawHelper.isRising()) protectedFall = false;
        if (player.onGround || player.y > rearmY) rearmY = 0;
        if (player.onGround) pendingEgg = false;
        if (pendingEgg && canAct()) {
            int max = LocrawHelper.getMaxBuild();
            if (max > 0 && player.y > max - 2) return;
            pendingEgg = false;
            startEgg(manual, System.currentTimeMillis(), player.velocityY * 20);
        }
        if (phase == Phase.IDLE) return;
        long now = System.currentTimeMillis();
        checkRelease(now);
        if (phase == Phase.IDLE) return;
        if (!manual && !(first == Items.EGG ? eggSave : pearlSave).isToggled()) {
            finish();
            return;
        }
        if (priorFireball != null) {
            AntiFireball af = ModuleManager.antiFireball;
            if (ticks-- > 0 && af != null && af.aimedFireball() == priorFireball) return;
            priorFireball = null;
        }
        if (ownsInventory()) prepareTick(now);
        else if (landing != null) waitForCatch(now);
        else if (mc.screen != null || phase == Phase.RELEASE) finish();
        else if (phase == Phase.THROW) throwTick(now);
    }

    private void queueThrow(Item item, int delay) {
        throwing = item;
        ticks = delay;
        phase = Phase.THROW;
    }

    // The last aim tick selects the slot. Use it on the next update, after the look was sent.
    private void throwTick(long now) {
        aim();
        if (ticks > 0) {
            if (--ticks != 0) return;
            int slot = find(throwing, false);
            if (slot < 0) finish();
            else Utils.switchSlot(slot, true);
        } else if (!dispatch()) {
            finish();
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
        return anchor != null && player == mc.player;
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
        if (player == mc.player) {
            player.velocityX = motion.x;
            player.velocityY = motion.y;
            player.velocityZ = motion.z;
            Utils.switchSlot(originalSlot, false);
            restoringSlot = true;
        }
        anchor = motion = null;
        returning = aimed;
        aimed = false;
    }

    private void finish() {
        priorFireball = null;
        closeInventory();
        first = second = throwing = null;
        unfreeze();
        phase = Phase.IDLE;
        landing = null;
    }

    private void aim() {
        // Frozen momentum is constant; calculate the throw once, then keep the same ray.
        if (!aimed) {
            yaw = player.yaw;
            pitch = throwing == Items.WATER_BUCKET ? 90 : -90;
            if (throwing == Items.EGG) {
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
            inventory = new SurvivalInventoryScreen(player);
            player.networkHandler.sendPacket(
                    new ClientStatusC2SPacket(ClientStatusC2SPacket.Status.OPEN_INVENTORY_ACHIEVEMENT));
            mc.openScreen(inventory);
            waitTick = true;
            phase = Phase.CHECK;
        } else if (first == Items.EGG) {
            queueThrow(first, 0);
            aim();
            Utils.switchSlot(slot, true);
        } else {
            // Inventory time isn't part of the pearl catch hold.
            freeze(now + 2000);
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
        if (matches(player.inventory.getItem(target), keep)) {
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
    }

    @SubscribeEvent
    public void onSend(SendPacketEvent event) {
        if (!frozen() || !(event.getPacket() instanceof PlayerMoveC2SPacket)) return;
        if (!((PlayerMoveC2SPacket) event.getPacket()).hasAngles()) event.setCanceled(true);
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
}
