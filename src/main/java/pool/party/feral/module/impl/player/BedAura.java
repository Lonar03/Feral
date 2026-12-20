// Ported from Hard's version of Lizzie's BedAura.
package pool.party.feral.module.impl.player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.block.BedBlock;
import net.minecraft.block.BedBlock.Part;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.options.KeyBinding;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.entity.living.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import org.lwjgl.input.Mouse;
import pool.party.feral.event.ClientRotationEvent;
import pool.party.feral.event.PreAttackEvent;
import pool.party.feral.event.PrePlayerInteractEvent;
import pool.party.feral.event.PreSlotScrollEvent;
import pool.party.feral.event.SlotUpdateEvent;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityRenderer;
import pool.party.feral.mixin.impl.accessor.IAccessorMinecraft;
import pool.party.feral.mixin.impl.accessor.IAccessorPlayerControllerMP;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.combat.KillAura;
import pool.party.feral.module.impl.render.BlockOverlay;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.ColorSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.ItemListSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.SharedBlockHighlightCache;
import pool.party.feral.utility.Utils;

public class BedAura extends Module {
    private final SliderSetting fov;
    private final SliderSetting range;
    private final SliderSetting smoothing;
    private final SliderSetting breakDelay;
    private final SliderSetting breakSpeed;
    private final ButtonSetting breakNearBlock;
    private final ButtonSetting prioritizeManualBreak;
    private final ButtonSetting exceptionItemsToggle;
    private final ButtonSetting breakExposedBedWithExceptionItem;
    private final ItemListSetting exceptionItems;
    private final ButtonSetting prioritizeKillAura;
    private final GroupSetting swapGroup;
    private final ButtonSetting swapToTools;
    private final ButtonSetting switchBackWhenDone;
    private final ButtonSetting overrideSwapBack;
    private final ButtonSetting renderOutline;
    private final ButtonSetting visualise;
    private final ColorSetting outlineColor;
    private static final int MS_PER_TICK = 50;
    private static final int ROTATION_IDLE = 0;
    private static final int ROTATION_TRACK = 1;
    private static final int ROTATION_RETURN = 3;
    private static final double BED_FIND_EXTRA_BLOCKS = 1.0;
    // Pixel-center samples (1/16 block spacing) let the route search find
    // narrow, one-pixel openings in an exposed bed surface.
    private static final double[] BED_FACE_SAMPLES = new double[] {
        0.03125, 0.09375, 0.15625, 0.21875, 0.28125, 0.34375, 0.40625, 0.46875,
        0.53125, 0.59375, 0.65625, 0.71875, 0.78125, 0.84375, 0.90625, 0.96875
    };
    private static final int MAX_ROUTE_CELLS = 64;
    private final List<BlockPos[]> bedPairsCache = new ArrayList<>();
    private final List<BlockPos> bedBlockCandidates = new ArrayList<>();
    private final Set<BlockPos> seenBedFeet = new HashSet<>();
    private final Set<BlockPos> routeDefenseBlocks = new HashSet<>();
    private final List<RouteCell> routeObstructions = new ArrayList<>();
    private int rotationState;
    private BlockPos targetPos;
    private BlockPos lockedAimBlock;
    private Vec3d targetHitVec;
    private boolean miningActive;
    private boolean exceptionPauseActive;
    private boolean manualBreakSequenceActive;
    private boolean manualBreakIdleUntilRelease;
    private boolean manualBreakButtonDown;
    private boolean controlsInput;
    private int hotbarProgrammaticDepth;
    private boolean hasSwapped;
    private int previousSlot = -1;
    private int manualBreakPreviousSlot = -1;

    public BedAura() {
        super("BedAura", Module.category.player);
        this.registerSetting(this.breakSpeed = new SliderSetting("Break speed", "x", 1.0, 1.0, 2.0, 0.02));
        this.registerSetting(this.breakDelay = new SliderSetting("Break delay", "ms", 250.0, 0.0, 250.0, 50.0));
        this.registerSetting(this.fov = new SliderSetting("FOV", "", 180.0, 30.0, 360.0, 1.0));
        this.registerSetting(this.range = new SliderSetting("Range", " block", 4.5, 2.0, 6.0, 0.1));
        this.registerSetting(this.smoothing = new SliderSetting("Smoothing", "%", 30.0, 0.0, 100.0, 1.0));
        this.registerSetting(this.breakNearBlock = new ButtonSetting("Break near block", true));
        this.registerSetting(this.prioritizeManualBreak = new ButtonSetting("Prioritize manual break", false));
        this.registerSetting(this.exceptionItemsToggle = new ButtonSetting("Pause on exception items", false));
        this.registerSetting(
                this.breakExposedBedWithExceptionItem =
                        new ButtonSetting("Break exposed bed with exception item", true));
        this.registerSetting(this.exceptionItems = new ItemListSetting("Exception items"));
        this.registerSetting(this.prioritizeKillAura = new ButtonSetting("Prioritize KillAura", false));
        this.registerSetting(this.swapGroup = new GroupSetting("Swap"));
        this.registerSetting(this.swapToTools = new ButtonSetting(this.swapGroup, "Swap to tools", true));
        this.registerSetting(
                this.switchBackWhenDone =
                        new ButtonSetting(this.swapGroup, "Switch back when done", true, "Swap to previous slot"));
        this.registerSetting(this.overrideSwapBack = new ButtonSetting(this.swapGroup, "Override swap back", true));
        this.registerSetting(this.renderOutline = new ButtonSetting("Render block outline", true));
        this.registerSetting(this.visualise = new ButtonSetting("Visualise", false));
        this.registerSetting(this.outlineColor = new ColorSetting("Outline color", 255, 64, 64, 229));
    }

    @Override
    public String getInfo() {
        return "Auto";
    }

    @Override
    public void guiUpdate() {
        this.exceptionItems.setVisible(this.exceptionItemsToggle.isToggled(), this);
        this.breakExposedBedWithExceptionItem.setVisible(this.exceptionItemsToggle.isToggled(), this);
        this.switchBackWhenDone.setVisible(this.swapToTools.isToggled(), this);
        this.overrideSwapBack.setVisible(this.swapToTools.isToggled(), this);
        this.outlineColor.setVisible(this.renderOutline.isToggled(), this);
    }

    @Override
    public void onDisable() {
        this.finishManualBreakTool();
        this.resetMining();
        this.bedPairsCache.clear();
        this.bedBlockCandidates.clear();
        this.seenBedFeet.clear();
        this.resetRotationSmoothing();
        this.exceptionPauseActive = false;
        this.routeDefenseBlocks.clear();
        this.manualBreakSequenceActive = false;
        this.manualBreakIdleUntilRelease = false;
        this.manualBreakButtonDown = false;
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOWEST)
    public void onPrePlayerInteract(PrePlayerInteractEvent e) {
        this.applyMiningKeyState();
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.HIGH)
    public void onMouse(ForgeEvents.MouseEvent e) {
        if (this.shouldSuppressManualMouse() && (e.button == 0 || e.button == 1)) {
            e.setCanceled(true);
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.HIGH)
    public void onPreAttack(PreAttackEvent e) {
        if (this.shouldSuppressManualMouse()) {
            e.setCanceled(true);
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.HIGH)
    public void onSlotScroll(PreSlotScrollEvent e) {
        int nextSlot = Math.floorMod(e.previousSlot - Integer.compare(e.slot, 0), PlayerInventory.getHotbarSize());
        if (this.tryPauseForExceptionSlot(nextSlot)) {
            return;
        }
        if (!this.shouldSuppressManualMouse()) {
            return;
        }
        if (this.hasSwapped && this.overrideSwapBack.isToggled() && Utils.nullCheck()) {
            int slot = Integer.compare(e.slot, 0);
            this.previousSlot = Math.floorMod(mc.player.inventory.selectedSlot - slot, PlayerInventory.getHotbarSize());
        }
        e.setCanceled(true);
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.HIGH)
    public void onSlotUpdate(SlotUpdateEvent e) {
        if (this.tryPauseForExceptionSlot(e.slot)) {
            return;
        }
        if (!this.shouldSuppressManualMouse() || this.hotbarProgrammaticDepth > 0) {
            return;
        }
        if (this.hasSwapped && this.overrideSwapBack.isToggled()) {
            this.previousSlot = e.slot;
        }
        e.setCanceled(true);
    }

    private boolean shouldSuppressManualMouse() {
        return this.miningActive
                && this.isEnabled()
                && Utils.nullCheck()
                && mc.screen == null
                && this.canMineBlocks()
                && !this.shouldYieldToRotationModules()
                && !this.isManualBreakOverrideActive()
                && !this.exceptionPauseActive;
    }

    private boolean isManualBreakOverrideActive() {
        this.updateManualBreakState();
        return this.manualBreakSequenceActive;
    }

    private void updateManualBreakState() {
        boolean pressed = this.prioritizeManualBreak.isToggled() && Mouse.isButtonDown(0);
        if (!pressed) {
            this.manualBreakSequenceActive = false;
            this.manualBreakIdleUntilRelease = false;
            this.manualBreakButtonDown = false;
            return;
        }
        if (!this.manualBreakButtonDown) {
            boolean sequenceInProgress = this.miningActive || this.exceptionPauseActive;
            this.manualBreakSequenceActive = sequenceInProgress;
            this.manualBreakIdleUntilRelease = !sequenceInProgress;
        }
        this.manualBreakButtonDown = true;
    }

    private boolean tryPauseForExceptionSlot(int slot) {
        if (!this.miningActive
                || !this.exceptionItemsToggle.isToggled()
                || this.hotbarProgrammaticDepth > 0
                || slot < 0
                || slot >= PlayerInventory.getHotbarSize()
                || !Utils.nullCheck()) {
            return false;
        }
        ItemStack stack = mc.player.inventory.getItem(slot);
        if (!this.exceptionItems.matches(stack)) {
            return false;
        }
        this.exceptionPauseActive = true;
        // Keep the item the user selected; don't apply BedAura's switch-back.
        this.previousSlot = -1;
        this.manualBreakPreviousSlot = -1;
        this.resetMining();
        return true;
    }

    public void applyMiningKeyState() {
        if (!this.canMineBlocks()
                || this.shouldYieldToRotationModules()
                || this.isManualBreakOverrideActive()
                || this.exceptionPauseActive) {
            if (this.miningActive) {
                this.resetMining();
            }
            return;
        }
        if (!(this.miningActive && this.isEnabled() && Utils.nullCheck() && mc.screen == null)) {
            this.restoreInput();
            return;
        }
        int atk = mc.options.attackKey.getKeyCode();
        this.controlsInput = true;
        KeyBinding.set(atk, false);
        KeyBinding.set(mc.options.useKey.getKeyCode(), false);
        boolean silentAimOnTarget = this.isSilentAimOnTarget();
        if (this.lockedAimBlock != null && (!this.lockedAimBlock.equals(this.targetPos) || !silentAimOnTarget)) {
            this.lockedAimBlock = null;
        }
        if (this.lockedAimBlock == null && silentAimOnTarget) {
            this.lockedAimBlock = this.targetPos;
        }
        // Only hold attack once the server-side aim actually lands on the target block.
        if (this.lockedAimBlock != null && this.lockedAimBlock.equals(this.targetPos) && silentAimOnTarget) {
            KeyBinding.set(atk, true);
            // Vanilla sets leftClickCounter to 10000 whenever the game regains focus (closing chat, inventory, any
            // GUI) and only clears it once attack is released. Attack is held here the whole time, so without this
            // mining would never start after closing a GUI next to a bed.
            ((IAccessorMinecraft) mc).setLeftClickCounter(0);
        }
    }

    public BlockPos getAuraTargetPos() {
        return this.miningActive
                        && this.canMineBlocks()
                        && !this.shouldYieldToRotationModules()
                        && !this.isManualBreakOverrideActive()
                        && !this.exceptionPauseActive
                ? this.targetPos
                : null;
    }

    public boolean isActivelyMining() {
        return this.miningActive
                && this.isEnabled()
                && Utils.nullCheck()
                && mc.screen == null
                && this.canMineBlocks()
                && !this.shouldYieldToRotationModules()
                && !this.isManualBreakOverrideActive()
                && !this.exceptionPauseActive;
    }

    public boolean isPrioritizingKillAura() {
        return this.prioritizeKillAura.isToggled();
    }

    public boolean shouldSuspendAutoblock() {
        return this.isActivelyMining();
    }

    public boolean shouldOverrideFastMine() {
        return this.isActivelyMining();
    }

    public float getBreakSpeedMultiplier() {
        float multiplier = (float) this.breakSpeed.getInput();
        return multiplier > 1.0F ? multiplier : 1.0F;
    }

    public boolean swapsToTools() {
        return this.swapToTools.isToggled();
    }

    public int getBreakDelayTicks() {
        return Math.max(0, Math.min(5, (int) (this.breakDelay.getInput() / MS_PER_TICK)));
    }

    public float getAuraBreakProgress() {
        if (!this.canMineBlocks() || !this.miningActive || mc.interactionManager == null) {
            return 0.0F;
        }
        IAccessorPlayerControllerMP pc = (IAccessorPlayerControllerMP) mc.interactionManager;
        BlockPos target = pc.getCurrentBlock();
        if (this.targetPos == null || target == null || !this.targetPos.equals(target)) {
            return 0.0F;
        }
        return pc.getCurBlockDamageMP();
    }

    public boolean shouldOverrideMouseOver() {
        return this.isEnabled()
                && this.miningActive
                && Utils.nullCheck()
                && this.canMineBlocks()
                && this.targetPos != null
                && this.targetHitVec != null
                && !this.shouldYieldToRotationModules()
                && !this.isManualBreakOverrideActive()
                && !this.exceptionPauseActive;
    }

    public boolean tryOverrideMouseOver() {
        if (!this.shouldOverrideMouseOver()) {
            return false;
        }
        double reach = mc.interactionManager.hasExtendedReach() ? 6.0 : mc.interactionManager.getReach();
        Float serverYaw = RotationHelper.get().getServerYaw();
        Float serverPitch = RotationHelper.get().getServerPitch();
        float yaw = serverYaw == null ? RotationUtils.serverRotations[0] : serverYaw;
        float pitch = serverPitch == null ? RotationUtils.serverRotations[1] : serverPitch;
        // Block-only ray tracing keeps vanilla block occlusion but lets the aim
        // pass through entities, matching GhostHand's entity-ignore behavior.
        mc.crosshairTarget = RotationUtils.rayTraceCustom(reach, yaw, pitch);
        mc.targetEntity = null;
        GameRenderer renderer = mc.gameRenderer;
        if (renderer instanceof IAccessorEntityRenderer) {
            ((IAccessorEntityRenderer) renderer).setPointedEntity(null);
        }
        return true;
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOWEST)
    public void onClientRotation(ClientRotationEvent e) {
        this.updateManualBreakState();
        if (!(this.isEnabled() && Utils.nullCheck() && mc.screen == null && this.canMineBlocks())) {
            this.finishManualBreakTool();
            this.resetMining();
            this.resetRotationSmoothing();
            return;
        }
        boolean manualBreak = this.isManualBreakOverrideActive();
        // Holding an exception item can set the pause flag even when there was never a bed.
        // Let ordinary clicks stay manual until release, including if the bed disappeared.
        if (manualBreak && !this.hasNearbyCachedBed()) {
            this.manualBreakIdleUntilRelease = true;
            manualBreak = false;
        }
        if (!manualBreak) {
            this.finishManualBreakTool();
        }
        // Other rotation owners take precedence before BedAura can apply aim or
        // return its rotations, including while an exception pause is active.
        if (this.shouldYieldToRotationModules() || e.scriptRotations || e.yaw != null || e.pitch != null) {
            this.resetMining();
            this.resetRotationSmoothing();
            return;
        }
        boolean holdingExceptionItem = this.isHoldingExceptionItem();
        // Suppress the old mining target while deciding whether an exposed bed
        // can still be reached directly with the exception item selected.
        this.exceptionPauseActive = this.exceptionItemsToggle.isToggled() && holdingExceptionItem;
        if (this.exceptionPauseActive) {
            if (manualBreak && this.isManualBreakStartedOnDefense()) {
                this.exceptionPauseActive = false;
            } else {
                boolean canTryExposedBed =
                        holdingExceptionItem && this.breakExposedBedWithExceptionItem.isToggled() && !manualBreak;
                if (!canTryExposedBed) {
                    this.previousSlot = -1;
                    this.resetMining();
                    this.applySmoothReturn(e);
                    return;
                }
            }
        }
        if (manualBreak) {
            this.resetMining();
            this.updateManualBreakTool();
            this.applySmoothReturn(e);
            return;
        }
        if (this.manualBreakIdleUntilRelease) {
            this.resetMining();
            this.routeDefenseBlocks.clear();
            this.applySmoothReturn(e);
            return;
        }
        double reach = this.range.getInput();
        double reachSq = reach * reach;
        this.rebuildBedPairsCache(reach + BED_FIND_EXTRA_BLOCKS);
        if (this.bedPairsCache.isEmpty()) {
            this.routeDefenseBlocks.clear();
            this.resetMining();
            this.applySmoothReturn(e);
            return;
        }
        Choice best = this.chooseBestTarget(reachSq, holdingExceptionItem);
        if (best == null) {
            this.resetMining();
            this.exceptionPauseActive = holdingExceptionItem && this.exceptionItemsToggle.isToggled();
            this.applySmoothReturn(e);
            return;
        }
        this.exceptionPauseActive = false;
        this.targetPos = best.pos;
        this.targetHitVec = best.hitVec;
        this.miningActive = true;
        this.equipBestHotbarTool(BlockUtils.getBlock(this.targetPos));
        float baseYaw = RotationUtils.serverRotations[0];
        float basePitch = RotationUtils.serverRotations[1];
        float[] targetRotations = RotationUtils.getRotationsToPoint(
                this.targetHitVec.x, this.targetHitVec.y, this.targetHitVec.z, baseYaw, basePitch, 0.0F);
        boolean keepLock =
                this.lockedAimBlock != null && this.lockedAimBlock.equals(this.targetPos) && this.isSilentAimOnTarget();
        this.rotationState = ROTATION_TRACK;
        if (keepLock) {
            this.claimMovementFixedRotations(e, targetRotations[0], targetRotations[1]);
        } else {
            this.lockedAimBlock = null;
            float[] smoothed = this.getRotationsSmoothed(baseYaw, basePitch, targetRotations[0], targetRotations[1]);
            this.claimMovementFixedRotations(e, smoothed[0], smoothed[1]);
        }
    }

    private void applySmoothReturn(ClientRotationEvent event) {
        if (this.rotationState != ROTATION_TRACK && this.rotationState != ROTATION_RETURN) {
            return;
        }
        if (!Utils.nullCheck() || mc.screen != null) {
            this.resetRotationSmoothing();
            return;
        }
        float cameraYaw = mc.player.yaw;
        float cameraPitch = mc.player.pitch;
        float baseYaw = event.yaw != null ? event.yaw : RotationUtils.serverRotations[0];
        float basePitch = event.pitch != null ? event.pitch : RotationUtils.serverRotations[1];
        float[] smoothed = this.getRotationsSmoothed(baseYaw, basePitch, cameraYaw, cameraPitch);
        if (Math.abs(MathHelper.wrapDegrees(smoothed[0] - cameraYaw)) < 0.5F
                && Math.abs(smoothed[1] - cameraPitch) < 0.5F) {
            this.resetRotationSmoothing();
            return;
        }
        this.rotationState = ROTATION_RETURN;
        this.claimMovementFixedRotations(event, smoothed[0], smoothed[1]);
    }

    private void claimMovementFixedRotations(ClientRotationEvent event, float yaw, float pitch) {
        RotationHelper.get().forceMovementFix = true;
        event.claimExactRotations(yaw, pitch, false);
    }

    private float[] getRotationsSmoothed(float currentYaw, float currentPitch, float targetYaw, float targetPitch) {
        // Preserve the old 0-75% speed range, remapped across the full slider.
        float maxStep = 100.0F - (float) this.smoothing.getInput() * 0.75F;
        return RotationUtils.stepRotation(currentYaw, currentPitch, targetYaw, targetPitch, maxStep);
    }

    private void resetRotationSmoothing() {
        this.rotationState = ROTATION_IDLE;
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderWorldLast(ForgeEvents.RenderWorldLastEvent e) {
        if (!(this.isEnabled()
                && (this.renderOutline.isToggled() || this.visualise.isToggled())
                && this.miningActive
                && this.targetPos != null
                && Utils.nullCheck()
                && this.canMineBlocks())) {
            return;
        }
        Block b = BlockUtils.getBlock(this.targetPos);
        if (b == null || b == Blocks.AIR) {
            return;
        }
        int c = this.outlineColor.getColor();
        if (this.renderOutline.isToggled()) {
            BlockOverlay.renderBlockOutline(this.targetPos, c, c, 2.0F, true);
        }
        if (this.visualise.isToggled() && this.targetHitVec != null) {
            Vec3d t = this.targetHitVec;
            double half = 0.055;
            RenderUtils.renderBox(t.x - half, t.y - half, t.z - half, half * 2, half * 2, half * 2, c, true, true);
            HitResult silentHit = mc.crosshairTarget;
            if (silentHit != null && silentHit.type == HitResult.Type.BLOCK && silentHit.facePos != null) {
                Vec3d s = silentHit.facePos;
                double sh = 0.025;
                RenderUtils.renderBox(s.x - sh, s.y - sh, s.z - sh, sh * 2, sh * 2, sh * 2, 0xFF55FFFF, true, true);
            }
            double dh = 0.0125;
            RenderUtils.renderBox(t.x - dh, t.y - dh, t.z - dh, dh * 2, dh * 2, dh * 2, 0xFFFFFFFF, true, true);
        }
    }

    private void resetMining() {
        this.miningActive = false;
        if (this.swapToTools.isToggled()
                && this.switchBackWhenDone.isToggled()
                && this.previousSlot != -1
                && Utils.nullCheck()) {
            this.setSlot(this.previousSlot);
        }
        this.restoreInput();
        this.hotbarProgrammaticDepth = 0;
        this.targetPos = null;
        this.lockedAimBlock = null;
        this.targetHitVec = null;
        this.hasSwapped = false;
        this.previousSlot = -1;
    }

    private void restoreInput() {
        if (this.controlsInput) {
            KeyBinding.set(mc.options.attackKey.getKeyCode(), Mouse.isButtonDown(0));
            KeyBinding.set(mc.options.useKey.getKeyCode(), Mouse.isButtonDown(1));
            this.controlsInput = false;
        }
    }

    private boolean isSilentAimOnTarget() {
        if (this.targetPos == null || !Utils.nullCheck()) {
            return false;
        }
        HitResult mouseOver = mc.crosshairTarget;
        return mouseOver != null && mouseOver.type == HitResult.Type.BLOCK && this.targetPos.equals(mouseOver.getPos());
    }

    private void rebuildBedPairsCache(double searchRange) {
        this.bedPairsCache.clear();
        this.bedBlockCandidates.clear();
        this.seenBedFeet.clear();
        int ri = (int) Math.ceil(searchRange);
        BlockPos origin = new BlockPos(mc.player);
        Vec3d eye = mc.player.getEyePosition(1.0F);
        Vec3d look = mc.player.getRotationVector(1.0F);
        double searchRangeSq = searchRange * searchRange + 1.0E-4;
        float fovDeg = (float) this.fov.getInput();
        SharedBlockHighlightCache.get().collectBedBlocks(mc.world, origin, ri, this.bedBlockCandidates);
        for (BlockPos candidate : this.bedBlockCandidates) {
            BlockPos[] pair = this.footHeadPair(candidate);
            if (pair == null || !this.seenBedFeet.add(pair[0])) {
                continue;
            }
            Box box = BlockUtils.unionBlockBounds(pair[0], pair[1]);
            Vec3d center =
                    new Vec3d((box.minX + box.maxX) * 0.5, (box.minY + box.maxY) * 0.5, (box.minZ + box.maxZ) * 0.5);
            if ((eye.squaredDistanceTo(RotationUtils.closestPointOnAabb(box, eye)) <= searchRangeSq
                            || eye.squaredDistanceTo(center) <= searchRangeSq)
                    && this.inFov(eye, look, center, fovDeg)) {
                this.bedPairsCache.add(pair);
            }
        }
        if (ModuleManager.bedwars != null) {
            ModuleManager.bedwars.removeOwnBedPair(this.bedPairsCache);
            this.bedPairsCache.removeIf(ModuleManager.bedwars::isOwnBed);
        }
    }

    private BlockPos[] footHeadPair(BlockPos at) {
        BlockState st = mc.world.getBlockState(at);
        if (!(st.getBlock() instanceof BedBlock)) {
            return null;
        } else {
            Part part = (Part) st.get(BedBlock.PART);
            Direction facing = (Direction) st.get(BedBlock.FACING);
            BlockPos foot = part == Part.FOOT ? at : at.offset(facing.getOpposite());
            BlockState footSt = mc.world.getBlockState(foot);
            if (!(footSt.getBlock() instanceof BedBlock)) {
                return null;
            } else if (footSt.get(BedBlock.PART) != Part.FOOT) {
                return null;
            } else {
                Direction footFacing = (Direction) footSt.get(BedBlock.FACING);
                BlockPos head = foot.offset(footFacing);
                BlockState hs = mc.world.getBlockState(head);
                if (!(hs.getBlock() instanceof BedBlock)) {
                    return null;
                } else if (hs.get(BedBlock.PART) != Part.HEAD) {
                    return null;
                } else {
                    return hs.get(BedBlock.FACING) != footFacing ? null : new BlockPos[] {foot, head};
                }
            }
        }
    }

    private boolean inFov(Vec3d eyes, Vec3d look, Vec3d worldPoint, float fovDeg) {
        if (fovDeg >= 360.0F) {
            return true;
        }
        Vec3d to = worldPoint.subtract(eyes);
        double len = to.length();
        if (len < 1.0E-6) {
            return true;
        }
        to = new Vec3d(to.x / len, to.y / len, to.z / len);
        double dot = look.dot(to);
        double ang = Math.acos(MathHelper.clamp(dot, -1.0, 1.0)) * 57.29577951308232;
        return ang <= fovDeg * 0.5;
    }

    private double interpolate(double min, double max, double amount) {
        return min + (max - min) * amount;
    }

    private double faceAlignment(Vec3d eye, Vec3d hit, Direction side) {
        double x = eye.x - hit.x;
        double y = eye.y - hit.y;
        double z = eye.z - hit.z;
        double length = Math.sqrt(x * x + y * y + z * z);
        if (length < 1.0E-6) {
            return 1.0;
        }
        return Math.max(0.0, (x * side.getOffsetX() + y * side.getOffsetY() + z * side.getOffsetZ()) / length);
    }

    /** Scores straight rays to both bed halves and targets the first block on the best route. */
    private Choice chooseBestTarget(double reachSq, boolean exposedBedsOnly) {
        this.routeDefenseBlocks.clear();
        IAccessorPlayerControllerMP pc = (IAccessorPlayerControllerMP) mc.interactionManager;
        Vec3d eye = mc.player.getEyePosition(1.0F);
        RouteSolve solve = new RouteSolve(
                eye,
                pc.getCurrentBlock(),
                pc.getCurBlockDamageMP(),
                Math.max(0, pc.getBlockHitDelay()),
                this.getBreakDelayTicks(),
                Math.max(1.0, this.breakSpeed.getInput()));
        for (BlockPos[] pair : this.bedPairsCache) {
            for (BlockPos half : pair) {
                Box box = BlockUtils.getBlockSelectionBox(half);
                if (box == null) {
                    continue;
                }
                for (Direction face : Direction.values()) {
                    if (face == Direction.DOWN) {
                        continue;
                    }
                    for (double u : BED_FACE_SAMPLES) {
                        for (double v : BED_FACE_SAMPLES) {
                            Vec3d endpoint = this.sampleEndpoint(box, face, u, v);
                            this.traceBreakRoute(pair, eye, endpoint, reachSq, exposedBedsOnly, solve);
                        }
                    }
                }
            }
        }
        this.routeObstructions.clear();
        return solve.best.action;
    }

    private Vec3d sampleEndpoint(Box box, Direction face, double u, double v) {
        double x = this.interpolate(box.minX, box.maxX, u);
        double y = this.interpolate(box.minY, box.maxY, v);
        double z = (box.minZ + box.maxZ) * 0.5;
        if (face == Direction.UP || face == Direction.DOWN) {
            y = face == Direction.UP ? box.maxY : box.minY;
            z = this.interpolate(box.minZ, box.maxZ, v);
        } else if (face == Direction.NORTH || face == Direction.SOUTH) {
            z = face == Direction.NORTH ? box.minZ : box.maxZ;
        } else {
            x = face == Direction.WEST ? box.minX : box.maxX;
            z = this.interpolate(box.minZ, box.maxZ, u);
        }
        return new Vec3d(x - face.getOffsetX() * 0.001, y - face.getOffsetY() * 0.001, z - face.getOffsetZ() * 0.001);
    }

    private void traceBreakRoute(
            BlockPos[] pair, Vec3d eye, Vec3d endpoint, double reachSq, boolean exposedBedsOnly, RouteSolve solve) {
        int x = MathHelper.floor(eye.x);
        int y = MathHelper.floor(eye.y);
        int z = MathHelper.floor(eye.z);
        int endX = MathHelper.floor(endpoint.x);
        int endY = MathHelper.floor(endpoint.y);
        int endZ = MathHelper.floor(endpoint.z);
        double dx = endpoint.x - eye.x;
        double dy = endpoint.y - eye.y;
        double dz = endpoint.z - eye.z;
        int stepX = dx > 0.0 ? 1 : dx < 0.0 ? -1 : 0;
        int stepY = dy > 0.0 ? 1 : dy < 0.0 ? -1 : 0;
        int stepZ = dz > 0.0 ? 1 : dz < 0.0 ? -1 : 0;
        double tDeltaX = stepX == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / dx);
        double tDeltaY = stepY == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / dy);
        double tDeltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / dz);
        double tMaxX = stepX > 0 ? (x + 1.0 - eye.x) / dx : stepX < 0 ? (x - eye.x) / dx : Double.POSITIVE_INFINITY;
        double tMaxY = stepY > 0 ? (y + 1.0 - eye.y) / dy : stepY < 0 ? (y - eye.y) / dy : Double.POSITIVE_INFINITY;
        double tMaxZ = stepZ > 0 ? (z + 1.0 - eye.z) / dz : stepZ < 0 ? (z - eye.z) / dz : Double.POSITIVE_INFINITY;
        List<RouteCell> obstructions = this.routeObstructions;
        obstructions.clear();
        Vec3d firstHit = null;
        double firstHitDistanceSq = 0.0;
        for (int guard = 0; guard < MAX_ROUTE_CELLS; guard++) {
            RouteCell cell = solve.cell(x, y, z);
            BlockPos pos = cell.pos;
            Block block = cell.block;
            if (cell.traceBlock) {
                HitResult hit = block.rayTrace(mc.world, pos, eye, endpoint);
                if (hit != null && hit.facePos != null && hit.face != null) {
                    boolean bedHalf = pos.equals(pair[0]) || pos.equals(pair[1]);
                    if (bedHalf) {
                        if (!(block instanceof BedBlock)) {
                            return;
                        }
                        double bedDistanceSq = eye.squaredDistanceTo(hit.facePos);
                        double actionDistanceSq = firstHit == null ? bedDistanceSq : firstHitDistanceSq;
                        if (actionDistanceSq > reachSq + 0.001) {
                            return;
                        }
                        double time = this.routeTime(cell, solve);
                        if (!Double.isFinite(time)) {
                            return;
                        }
                        for (int i = 0; i < obstructions.size(); i++) {
                            this.recordDefenseBlock(obstructions.get(i));
                        }
                        this.recordDefenseBlock(cell);
                        if (!exposedBedsOnly || obstructions.isEmpty()) {
                            RouteChoice best = solve.best;
                            int comparison =
                                    best.compareScore(time, obstructions.size(), actionDistanceSq, bedDistanceSq);
                            if (comparison <= 0) {
                                double alignment = this.faceAlignment(eye, hit.facePos, hit.face);
                                if (comparison < 0 || alignment > best.alignment) {
                                    best.update(
                                            firstHit == null ? pos : obstructions.get(0).pos,
                                            firstHit == null ? hit.facePos : firstHit,
                                            time,
                                            obstructions.size(),
                                            actionDistanceSq,
                                            bedDistanceSq,
                                            alignment);
                                }
                            }
                        }
                        return;
                    }
                    if (block instanceof BedBlock || !this.breakNearBlock.isToggled() || cell.isUnbreakable()) {
                        return;
                    }
                    if (firstHit == null) {
                        firstHit = hit.facePos;
                        firstHitDistanceSq = eye.squaredDistanceTo(firstHit);
                        if (firstHitDistanceSq > reachSq + 0.001) {
                            return;
                        }
                    }
                    if (!obstructions.contains(cell)) {
                        obstructions.add(cell);
                    }
                }
            }
            if (x == endX && y == endY && z == endZ) {
                break;
            }
            if (tMaxX < tMaxY && tMaxX < tMaxZ) {
                x += stepX;
                tMaxX += tDeltaX;
            } else if (tMaxY < tMaxZ) {
                y += stepY;
                tMaxY += tDeltaY;
            } else {
                z += stepZ;
                tMaxZ += tDeltaZ;
            }
        }
    }

    private void recordDefenseBlock(RouteCell cell) {
        if (!cell.defenseBlock) {
            cell.defenseBlock = true;
            this.routeDefenseBlocks.add(cell.pos);
        }
    }

    /** Estimated ticks to clear the obstructions in order, then mine the bed. */
    private double routeTime(RouteCell bed, RouteSolve solve) {
        List<RouteCell> obstructions = this.routeObstructions;
        RouteCell first = obstructions.isEmpty() ? bed : obstructions.get(0);
        boolean keepProgress = first.pos.equals(solve.breaking) && solve.progress > 0.0F;
        double ticks = keepProgress ? 0.0 : solve.hitDelay;
        for (int i = 0; i < obstructions.size(); i++) {
            double time = this.stepTime(obstructions.get(i), keepProgress, solve);
            if (!Double.isFinite(time)) {
                return Double.POSITIVE_INFINITY;
            }
            ticks += time;
            ticks += solve.breakDelay;
            keepProgress = false;
        }
        double bedTime = this.stepTime(bed, keepProgress, solve);
        return Double.isFinite(bedTime) ? ticks + bedTime : Double.POSITIVE_INFINITY;
    }

    private double stepTime(RouteCell cell, boolean keepProgress, RouteSolve solve) {
        if (cell.digRate < 0.0F) {
            cell.digRate = solve.digRates.computeIfAbsent(cell.block, this::getRouteDigRate);
        }
        if (cell.digRate <= 0.0F) {
            return Double.POSITIVE_INFINITY;
        }
        double remaining = keepProgress ? Math.max(0.0, 1.0 - Math.min(1.0, solve.progress)) : 1.0;
        return remaining / (cell.digRate * solve.breakSpeed);
    }

    private float getRouteDigRate(Block block) {
        PlayerInventory inventory = mc.player.inventory;
        if (!this.swapToTools.isToggled()) {
            return Math.max(
                    0.0F, BlockUtils.getBlockHardness(block, inventory.getItem(inventory.selectedSlot), false, false));
        }
        return BlockUtils.maxDigRateAcrossSlots(block, PlayerInventory.getHotbarSize());
    }

    private void equipBestHotbarTool(Block block) {
        if (!this.swapToTools.isToggled()) {
            return;
        }
        int currentSlot = mc.player.inventory.selectedSlot;
        int slot = this.findBestHotbarToolSlot(block);
        if (this.previousSlot == -1 && slot != currentSlot) {
            this.previousSlot = currentSlot;
        }
        if (slot != currentSlot) {
            this.setSlot(slot);
        }
    }

    private int findBestHotbarToolSlot(Block block) {
        PlayerInventory inventory = mc.player.inventory;
        int slot = inventory.selectedSlot;
        ItemStack held = inventory.getItem(slot);
        boolean checkedHand = held == null;
        float bestRate = BlockUtils.getBlockHardness(block, held, false, false);
        for (int i = 0; i < PlayerInventory.getHotbarSize(); i++) {
            if (i == inventory.selectedSlot) continue;
            ItemStack stack = inventory.getItem(i);
            if (stack == null) {
                if (checkedHand) continue;
                checkedHand = true;
            }
            float rate = BlockUtils.getBlockHardness(block, stack, false, false);
            if (rate > bestRate) {
                bestRate = rate;
                slot = i;
            }
        }
        return slot;
    }

    private void updateManualBreakTool() {
        if (!this.swapToTools.isToggled() || !Utils.nullCheck()) {
            return;
        }
        BlockPos pos = null;
        HitResult mouseOver = mc.crosshairTarget;
        if (mouseOver != null && mouseOver.type == HitResult.Type.BLOCK) {
            BlockPos aimed = mouseOver.getPos();
            if (aimed != null && BlockUtils.getBlock(aimed) != Blocks.AIR) {
                pos = aimed;
            }
        }
        if (pos == null && mc.interactionManager != null) {
            pos = ((IAccessorPlayerControllerMP) mc.interactionManager).getCurrentBlock();
        }
        if (pos == null) {
            return;
        }
        Block block = BlockUtils.getBlock(pos);
        if (block == null || block == Blocks.AIR) {
            return;
        }
        int currentSlot = mc.player.inventory.selectedSlot;
        int bestSlot = this.findBestHotbarToolSlot(block);
        if (bestSlot == currentSlot) {
            return;
        }
        if (this.manualBreakPreviousSlot == -1) {
            this.manualBreakPreviousSlot = currentSlot;
        }
        this.setSlot(bestSlot);
    }

    private void finishManualBreakTool() {
        this.manualBreakSequenceActive = false;
        if (this.manualBreakPreviousSlot == -1) {
            return;
        }
        int restoreSlot = this.manualBreakPreviousSlot;
        this.manualBreakPreviousSlot = -1;
        if (this.swapToTools.isToggled() && this.switchBackWhenDone.isToggled() && Utils.nullCheck()) {
            this.setSlot(restoreSlot);
        }
    }

    private void setSlot(int slot) {
        if (!this.swapToTools.isToggled() || slot == -1 || slot == mc.player.inventory.selectedSlot) {
            return;
        }
        ++this.hotbarProgrammaticDepth;
        try {
            mc.player.inventory.selectedSlot = slot;
            this.hasSwapped = true;
            ((IAccessorPlayerControllerMP) mc.interactionManager).callSyncCurrentPlayItem();
        } finally {
            --this.hotbarProgrammaticDepth;
        }
    }

    private boolean canMineBlocks() {
        return Utils.nullCheck()
                && mc.interactionManager != null
                && mc.player.abilities.canModifyWorld
                && !mc.player.abilities.creativeMode
                && !mc.player.isSpectator();
    }

    private boolean isHoldingExceptionItem() {
        return this.exceptionItemsToggle.isToggled()
                && Utils.nullCheck()
                && this.exceptionItems.matches(mc.player.inventory.getItem(mc.player.inventory.selectedSlot));
    }

    private boolean shouldYieldToRotationModules() {
        if (ModuleManager.autoBlockin != null && ModuleManager.autoBlockin.isBuilding()) {
            return true;
        }
        if (ModuleManager.killAura != null && ModuleManager.killAura.isEnabled() && KillAura.target != null) {
            return true;
        }
        Module clutch = ModuleManager.getModule(Clutch.class);
        return clutch instanceof Clutch && ((Clutch) clutch).isActiveWindow();
    }

    private boolean hasNearbyCachedBed() {
        if (this.bedPairsCache.isEmpty()) return false;
        double range = this.range.getInput() + BED_FIND_EXTRA_BLOCKS;
        Vec3d eye = mc.player.getEyePosition(1.0F);
        for (BlockPos[] pair : this.bedPairsCache) {
            if (!(BlockUtils.getBlock(pair[0]) instanceof BedBlock)
                    || !(BlockUtils.getBlock(pair[1]) instanceof BedBlock)) continue;
            Box bounds = BlockUtils.unionBlockBounds(pair[0], pair[1]);
            if (eye.squaredDistanceTo(RotationUtils.closestPointOnAabb(bounds, eye)) <= range * range + 1.0E-4) {
                return true;
            }
        }
        return false;
    }

    private boolean isManualBreakStartedOnDefense() {
        if (!Mouse.isButtonDown(0) || mc.interactionManager == null) {
            return false;
        }
        BlockPos breaking = ((IAccessorPlayerControllerMP) mc.interactionManager).getCurrentBlock();
        if (breaking == null) {
            return false;
        }
        if (this.routeDefenseBlocks.contains(breaking)) {
            return true;
        }
        for (BlockPos[] pair : this.bedPairsCache) {
            if (breaking.equals(pair[0]) || breaking.equals(pair[1])) {
                return true;
            }
            for (BlockPos bedHalf : pair) {
                for (Direction side : Direction.values()) {
                    if (side != Direction.DOWN && breaking.equals(bedHalf.offset(side))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // Terrain and tool observations are only valid for this rotation's route search.
    private static final class RouteSolve {
        private static final int GRID_SIZE = 16;
        // Most rays repeatedly visit the same few cells near the player. Index those directly.
        final RouteCell[] nearbyCells = new RouteCell[GRID_SIZE * GRID_SIZE * GRID_SIZE];
        final Map<BlockPos, RouteCell> overflowCells = new HashMap<>();
        final int minX;
        final int minY;
        final int minZ;
        final BlockPos.Mutable cursor = new BlockPos.Mutable();
        final Map<Block, Float> digRates = new IdentityHashMap<>();
        final RouteChoice best = new RouteChoice();
        final BlockPos breaking;
        final float progress;
        final int hitDelay;
        final int breakDelay;
        final double breakSpeed;

        RouteSolve(Vec3d eye, BlockPos breaking, float progress, int hitDelay, int breakDelay, double breakSpeed) {
            this.minX = MathHelper.floor(eye.x) - GRID_SIZE / 2;
            this.minY = MathHelper.floor(eye.y) - GRID_SIZE / 2;
            this.minZ = MathHelper.floor(eye.z) - GRID_SIZE / 2;
            this.breaking = breaking;
            this.progress = progress;
            this.hitDelay = hitDelay;
            this.breakDelay = breakDelay;
            this.breakSpeed = breakSpeed;
        }

        RouteCell cell(int x, int y, int z) {
            int gridX = x - this.minX;
            int gridY = y - this.minY;
            int gridZ = z - this.minZ;
            if ((gridX | gridY | gridZ) >= 0 && (gridX | gridY | gridZ) < GRID_SIZE) {
                int index = (gridX * GRID_SIZE + gridY) * GRID_SIZE + gridZ;
                RouteCell cell = this.nearbyCells[index];
                if (cell == null) {
                    cell = new RouteCell(new BlockPos(x, y, z));
                    this.nearbyCells[index] = cell;
                }
                return cell;
            }
            // A ray may leave the grid; still trace its full path.
            RouteCell cell = this.overflowCells.get(this.cursor.set(x, y, z));
            if (cell == null) {
                cell = new RouteCell(new BlockPos(x, y, z));
                this.overflowCells.put(cell.pos, cell);
            }
            return cell;
        }
    }

    private static final class RouteCell {
        final BlockPos pos;
        final Block block;
        final boolean traceBlock;
        boolean defenseBlock;
        float digRate = -1.0F;
        private boolean hardnessChecked;
        private boolean unbreakable;

        RouteCell(BlockPos pos) {
            this.pos = pos;
            this.block = BlockUtils.getBlock(pos);
            // Match Hard's planning ray: ignore air, water and fire; test each other block's shape.
            this.traceBlock = block != Blocks.AIR
                    && block != Blocks.WATER
                    && block != Blocks.FLOWING_WATER
                    && block != Blocks.FIRE;
        }

        boolean isUnbreakable() {
            if (!this.hardnessChecked) {
                this.unbreakable = this.block.getMiningTime(mc.world, this.pos) < 0.0F;
                this.hardnessChecked = true;
            }
            return this.unbreakable;
        }
    }

    private static final class RouteChoice {
        Choice action;
        double estimatedTicks = Double.POSITIVE_INFINITY;
        double actionDistanceSq;
        double bedDistanceSq;
        double alignment;
        int obstructionCount;

        void update(
                BlockPos pos,
                Vec3d hit,
                double estimatedTicks,
                int obstructionCount,
                double actionDistanceSq,
                double bedDistanceSq,
                double alignment) {
            this.action = new Choice(pos, hit);
            this.estimatedTicks = estimatedTicks;
            this.obstructionCount = obstructionCount;
            this.actionDistanceSq = actionDistanceSq;
            this.bedDistanceSq = bedDistanceSq;
            this.alignment = alignment;
        }

        int compareScore(double estimatedTicks, int obstructionCount, double actionDistanceSq, double bedDistanceSq) {
            int result = Double.compare(estimatedTicks, this.estimatedTicks);
            if (result != 0) {
                return result;
            }
            result = Integer.compare(obstructionCount, this.obstructionCount);
            if (result != 0) {
                return result;
            }
            result = Double.compare(actionDistanceSq, this.actionDistanceSq);
            if (result != 0) {
                return result;
            }
            return Double.compare(bedDistanceSq, this.bedDistanceSq);
        }
    }

    private static final class Choice {
        final BlockPos pos;
        final Vec3d hitVec;

        Choice(BlockPos pos, Vec3d hitVec) {
            this.pos = pos;
            this.hitVec = hitVec;
        }
    }
}
