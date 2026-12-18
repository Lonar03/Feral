// Ported from Adjust (openadjust, github.com/yxzeroo/openadjust), modified for Feral
// Source: module/impl/combat/builder/feature/beddefense/* (BedDefenseFeature, BedAnchor, BedDefensePresets,
// BedDefensePlacement, BedDefenseBlockType) on top of BuilderPlacer. Preset UI and recording follow Hard's workflow.
package pool.party.feral.module.impl.player;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.block.BedBlock;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.render.Window;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.BlocksUpdateS2CPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;
import org.lwjgl.input.Keyboard;
import pool.party.feral.Feral;
import pool.party.feral.FeralFiles;
import pool.party.feral.clickgui.BedDefensePopup;
import pool.party.feral.clickgui.PresetOwner;
import pool.party.feral.event.KeyEvent;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.combat.KillAura;
import pool.party.feral.module.setting.Setting;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.KeySetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.module.setting.impl.StringListSetting;
import pool.party.feral.platform.ornithe.ForgeEvents.EventPriority;
import pool.party.feral.platform.ornithe.ForgeEvents.MinecraftForge;
import pool.party.feral.platform.ornithe.ForgeEvents.MouseEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.RenderWorldLastEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.ClientTickEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.Phase;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.RenderTickEvent;
import pool.party.feral.utility.BedDefenseMovement;
import pool.party.feral.utility.BuilderPlacer;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.SharedBlockHighlightCache;
import pool.party.feral.utility.Utils;

public class BedDefense extends Module implements PresetOwner {
    private static final int PRESET_LIMIT = 64, RECORD_LIMIT = 256;
    private static final long BROKEN_RETRY_MS = 2500L;
    private static final String PRESET_LIMIT_ERROR = "The preset limit has been reached.";
    private static final String WRITE_PRESET_ERROR = "Could not write the preset file.";

    // ---------------------------------------------------------------- block types (BedDefenseBlockType)
    private enum BlockType {
        WOOL(Blocks.WOOL),
        GLASS(Blocks.GLASS, Blocks.STAINED_GLASS),
        WOOD(Blocks.PLANKS, Blocks.LOG, Blocks.LOG2),
        END_STONE(Blocks.END_STONE),
        CLAY(Blocks.HARDENED_CLAY, Blocks.STAINED_HARDENED_CLAY),
        OBSIDIAN(Blocks.OBSIDIAN),
        OTHER();

        final Set<Block> blocks;
        final Block previewBlock;

        BlockType(Block... blocks) {
            this.blocks = new HashSet<>(Arrays.asList(blocks));
            this.previewBlock = blocks.length == 0 ? null : blocks[0];
        }

        boolean matches(Block block, int blockId) {
            return this == OTHER ? Block.getId(block) == blockId : this.blocks.contains(block);
        }

        int previewId() {
            return Block.getId(this == OTHER ? Blocks.WOOL : this.previewBlock);
        }

        static BlockType of(Block block) {
            for (BlockType type : values()) {
                if (type.blocks.contains(block)) return type;
            }
            return OTHER;
        }
    }

    /** x = lateral, y = up, z = along the bed. */
    public static final class Placement {
        public final int x;
        public final int y;
        public final int z;
        final BlockType type;
        public final int blockId;

        Placement(int x, int y, int z, BlockType type, int blockId) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.type = type;
            this.blockId = blockId;
        }

        static Placement of(int x, int y, int z, Block block) {
            return new Placement(x, y, z, BlockType.of(block), Block.getId(block));
        }

        public String materialName() {
            if (this.type == BlockType.OTHER) {
                Block block = Block.byId(this.blockId);
                return block == null ? "Block " + this.blockId : block.getName();
            }
            String name = this.type.name().replace('_', ' ').toLowerCase(Locale.ROOT);
            return Character.toUpperCase(name.charAt(0)) + name.substring(1);
        }

        public BlockState previewState() {
            Block block = this.type == BlockType.OTHER ? Block.byId(this.blockId) : this.type.previewBlock;
            // The preview only draws block models, and water doesn't have one.
            if (block == Blocks.WATER) block = Blocks.LAPIS_BLOCK;
            return (block == null ? Blocks.BARRIER : block).defaultState();
        }
    }

    public static final class Preset {
        public final String name;
        public final List<Placement> placements;
        public final boolean custom;
        final List<String> formerNames;
        private final int[] previewBounds = {0, 0, 0, 1, 1, 2};
        ButtonSetting toggle;

        Preset(String name, List<Placement> placements, boolean custom) {
            this(name, placements, custom, Collections.emptyList());
        }

        Preset(String name, List<Placement> placements, boolean custom, List<String> formerNames) {
            this.name = name;
            this.placements = Collections.unmodifiableList(placements);
            this.custom = custom;
            this.formerNames = formerNames;
            for (Placement p : placements) {
                this.previewBounds[0] = Math.min(this.previewBounds[0], p.x);
                this.previewBounds[1] = Math.min(this.previewBounds[1], p.y);
                this.previewBounds[2] = Math.min(this.previewBounds[2], p.z);
                this.previewBounds[3] = Math.max(this.previewBounds[3], p.x + 1);
                this.previewBounds[4] = Math.max(this.previewBounds[4], p.y + 1);
                this.previewBounds[5] = Math.max(this.previewBounds[5], p.z + 1);
            }
        }

        public int[] previewBounds() {
            return this.previewBounds.clone();
        }
    }

    private static final class Pending {
        final BlockPos pos;
        final BlockType type;
        final int blockId;

        Pending(BlockPos pos, BlockType type, int blockId) {
            this.pos = pos;
            this.type = type;
            this.blockId = blockId;
        }

        boolean isPlaced() {
            return this.type.matches(mc.world.getBlockState(this.pos).getBlock(), this.blockId);
        }
    }

    private static final class BuildPlan {
        final String name;
        final List<Pending> remaining;
        final boolean complete;

        BuildPlan(String name, List<Pending> remaining, boolean complete) {
            this.name = name;
            this.remaining = remaining;
            this.complete = complete;
        }
    }

    // ---------------------------------------------------------------- settings / state
    private final SliderSetting waitToPlace;
    private final SliderSetting smoothing;
    private final ButtonSetting optimizeMovement;
    private final ButtonSetting render;
    private final ButtonSetting swing;
    private final KeySetting buildBind = new KeySetting("Build bind", 0) {
        @Override
        public void loadProfile(JsonObject data) {
            this.setKey(0);
            super.loadProfile(data);
        }
    };
    private final ButtonSetting hold = new ButtonSetting("Hold build bind", false) {
        @Override
        public void loadProfile(JsonObject data) {
            this.setEnabled(false);
            super.loadProfile(data);
        }
    };
    private final ButtonSetting statusHud = new ButtonSetting("Status HUD", true);
    private final GroupSetting defenses = new GroupSetting("Defenses");
    private final StringListSetting priority = new StringListSetting("Defense priority", "", Integer.MAX_VALUE) {
        @Override
        public void loadProfile(JsonObject data) {
            this.clearEntries();
            super.loadProfile(data);
            ordered = null;
        }
    };
    private final List<Preset> presets = new ArrayList<>();
    private final Block[] materials = new Block[9];
    private final int[] available = new int[9];
    private final int[] remaining = new int[9];
    private List<Preset> ordered;
    private final BuilderPlacer placer = new BuilderPlacer(true);
    private final BedDefenseMovement.Navigator navigator = new BedDefenseMovement.Navigator();
    private final Map<BlockPos, Long> brokenAt = new ConcurrentHashMap<>();
    private final Set<BlockPos> confirmedBlocks = ConcurrentHashMap.newKeySet();
    private int lastBuildKey;
    private World buildWorld;
    private boolean buildKeyWasDown;
    private boolean buildWheelPressed;
    private boolean buildActive;
    private List<Pending> pending;
    private Pending target;
    private String presetName;
    private List<BlockPos> bedCells;
    private long nextSearch;
    private BedDefenseMovement.Step nextStep;
    private int movementKeys;
    private boolean waitForClearance;
    private boolean finishing;
    private boolean manualInteraction;
    private Recording recording;

    public BedDefense() {
        super("Bed Defense", Module.category.player);
        this.registerSetting(new DescriptionSetting("Covers your bed (Adjust)"));
        this.registerSetting(this.buildBind);
        this.registerSetting(this.hold);
        this.registerSetting(this.waitToPlace = new SliderSetting("Wait to place", " ticks", 0.0, 0.0, 3.0, 1.0));
        this.registerSetting(
                this.smoothing = new SliderSetting("Smoothing", "%", 25.0, 0.0, 95.0, 1.0) {
                    @Override
                    public void loadProfile(JsonObject data) {
                        JsonElement old = data.get("Snapback speed");
                        if (!data.has(this.getProfileKey())
                                && old != null
                                && old.isJsonPrimitive()
                                && old.getAsJsonPrimitive().isNumber()) {
                            this.setValue(100 - old.getAsDouble());
                        } else {
                            super.loadProfile(data);
                        }
                    }
                });
        this.registerSetting(this.optimizeMovement = new ButtonSetting("Optimize movement", false));
        this.registerSetting(this.swing = new ButtonSetting("Clientside swing", true));
        this.registerSetting(this.render = new ButtonSetting("Render", true));
        this.registerSetting(this.statusHud);
        this.registerSetting(new ButtonSetting("Manage presets", () -> BedDefensePopup.open(this)));
        this.priority.visible = false;
        this.registerSetting(this.priority);
        builtInPresets().forEach(this::registerPreset);
        loadCustomPresets().forEach(this::registerPreset);
    }

    @Override
    public String getInfo() {
        return this.presetName == null ? "" : this.presetName;
    }

    @Override
    public void onEnable() {
        this.resetBlockHistory();
        this.lastBuildKey = this.buildBind.getKey();
        this.buildWorld = mc.world;
        this.buildKeyWasDown = this.isBuildKeyDown(this.lastBuildKey);
        this.buildWheelPressed = false;
        this.resetBuild(this.lastBuildKey == 0);
    }

    @Override
    public void onDisable() {
        this.resetBuild(false, true);
    }

    private void resetBuild(boolean active) {
        this.resetBuild(active, false);
    }

    private void resetBuild(boolean active, boolean smooth) {
        if (smooth && this.buildWorld == mc.world && Utils.nullCheck()) {
            this.placer.setSmoothingPercent(this.smoothing.getInput());
            this.placer.returnToView();
        } else {
            this.placer.reset();
            this.placer.current = null;
        }
        this.buildActive = active;
        this.pending = null;
        this.target = null;
        this.presetName = null;
        this.nextSearch = 0L;
        this.bedCells = null;
        this.nextStep = null;
        this.movementKeys = 0;
        this.navigator.reset();
        this.waitForClearance = false;
        this.finishing = false;
        this.manualInteraction = false;
    }

    private void stopBuild() {
        if (this.buildBind.getKey() == 0) {
            this.disable();
        } else {
            this.resetBuild(false, true);
        }
    }

    private boolean updateBuildBind() {
        int key = this.buildBind.getKey();
        boolean wheel = isWheelBind(key);
        boolean down = this.isBuildKeyDown(key);
        boolean pressed = wheel ? this.buildWheelPressed : down && !this.buildKeyWasDown;
        this.buildWheelPressed = false;
        if (this.lastBuildKey != key || this.buildWorld != mc.world) {
            this.lastBuildKey = key;
            this.resetBlockHistory();
            this.buildWorld = mc.world;
            this.buildKeyWasDown = down;
            this.resetBuild(key == 0);
            pressed = false;
        }
        if (key != 0) {
            boolean gameplay = mc.screen == null && this.recording == null;
            if (this.buildActive && !wheel && this.hold.isToggled() && (!down || !gameplay)) {
                this.resetBuild(false, true);
            } else if (gameplay && pressed) {
                this.resetBuild(!this.buildActive, this.buildActive);
            }
            this.buildKeyWasDown = down;
            if (!gameplay) {
                if (this.buildActive) {
                    this.placer.idle();
                }
                return false;
            }
        }
        return this.buildActive && this.recording == null;
    }

    private static boolean isWheelBind(int key) {
        return key == 1069 || key == 1070;
    }

    private boolean isBuildKeyDown(int key) {
        return key > 0 && !isWheelBind(key) && this.buildBind.isPressed();
    }

    @SubscribeEvent
    public void onBuildWheel(MouseEvent event) {
        int key = this.buildBind.getKey();
        if (mc.screen == null
                && this.recording == null
                && ((key == 1069 && event.dwheel > 0) || (key == 1070 && event.dwheel < 0))) {
            this.buildWheelPressed = true;
        }
    }

    // ---------------------------------------------------------------- tick (BedDefenseFeature.updateBuild +
    // BuilderPlacer)

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onPreUpdate(PreUpdateEvent e) {
        boolean manual = this.manualInteraction;
        this.manualInteraction = false;
        this.nextStep = null;
        this.movementKeys = 0;
        this.waitForClearance = false;
        if (!Utils.nullCheck()) return;
        this.placer.setSmoothingPercent(this.smoothing.getInput());
        if (this.finishing) {
            if (this.buildWorld == mc.world) this.placer.idle();
            if (!this.placer.isRotating() || this.buildWorld != mc.world) this.stopBuild();
            return;
        }
        if (!this.updateBuildBind()) {
            return;
        }
        if (ModuleManager.killAura != null && ModuleManager.killAura.isEnabled() && KillAura.target != null) {
            this.placer.reset();
            this.stopBuild();
            return;
        }
        if (!this.nearBed()) {
            this.stopBuild();
            return;
        }
        if (manual || mc.interactionManager.isMiningBlock()) {
            this.placer.yieldToManualInput();
            this.placer.pause(null);
            return;
        }
        if (ModuleManager.scaffoldAdjust != null && ModuleManager.scaffoldAdjust.isEnabled()) {
            this.placer.pause(null);
            return;
        }
        if (this.pending == null && !this.startPlan()) return;
        // Existing matching blocks need no click; only the first unfinished position can be placed.
        this.pending.removeIf(Pending::isPlaced);
        if (this.pending.isEmpty()) {
            Utils.sendMessage("&7[Bed Defense] &7Finished building &b" + this.presetName + " &7at your bed.");
            this.finishing = true;
            this.placer.idle();
            if (!this.placer.isRotating()) this.stopBuild();
            return;
        }
        int delay = (int) this.waitToPlace.getInput();
        BedDefenseMovement motion = new BedDefenseMovement(1 + delay, mc.options.jumpKey.isPressed(), this.bedCells);
        boolean steer = this.canSteer();
        Pending next = this.target = this.pending.get(0);
        if (!mc.world.getBlockState(next.pos).getBlock().canBeReplaced(mc.world, next.pos)) {
            Utils.sendMessage("&7[Bed Defense] &cA defense position got obstructed, stopped.");
            this.stopBuild();
            return;
        }
        Long broken = this.brokenAt.get(next.pos);
        if (broken != null && System.currentTimeMillis() - broken < BROKEN_RETRY_MS) {
            this.navigator.reset();
            this.placer.pause(next.pos);
            return;
        }
        if (steer) this.navigator.target(next.pos, this.lookahead());
        else this.navigator.reset();
        boolean overlaps = motion.overlapsPlayer(next.pos);
        boolean sealsExit = !overlaps && motion.cutsOffExit(next.pos);
        boolean followingPath = steer && this.navigator.followingPath();
        if (followingPath) {
            this.nextStep = this.navigator.next(motion, sealsExit);
        } else if (steer && !overlaps && !sealsExit) {
            this.nextStep = this.navigator.prepare(motion);
        }
        this.waitForClearance = sealsExit || overlaps;
        boolean placed = false;
        if (!this.waitForClearance) {
            this.placer.swing = this.swing.isToggled();
            placed = this.placer.tick(next.pos, delay, () -> this.materialSlot(next), 4.0F, null, () -> {
                this.movementKeys = this.plannedKeys(motion);
                this.waitForClearance = motion.overlapsPlayer(next.pos, this.nextStep, this.movementKeys);
                return !this.waitForClearance;
            });
        } else {
            this.placer.pause(next.pos);
        }
        if (steer
                && !followingPath
                && this.nextStep == null
                && !placed
                && (this.waitForClearance || !this.navigator.aiming(this.placer.current != null))) {
            this.nextStep = this.navigator.next(motion, sealsExit);
        }
        if (this.movementKeys == 0) this.movementKeys = this.plannedKeys(motion);
    }

    public void refreshManualPick() {
        if (this.isEnabled()
                && this.buildActive
                && !this.finishing
                && this.target != null
                && Utils.nullCheck()
                && this.buildWorld == mc.world
                && mc.screen == null
                && this.nearBed()) {
            this.manualInteraction = true;
            this.placer.refreshManualPick();
        }
    }

    private boolean nearBed() {
        if (this.bedCells == null) return true;
        for (BlockPos half : this.bedCells) {
            if (distanceSquared(half) <= 64) return true;
        }
        return false;
    }

    private static double distanceSquared(BlockPos pos) {
        return pos.squaredDistanceToCenter(mc.player.x, mc.player.y, mc.player.z);
    }

    private int plannedKeys(BedDefenseMovement motion) {
        return this.nextStep == null ? 0 : this.navigator.keysFor(motion, this.nextStep);
    }

    private BlockPos[] lookahead() {
        BlockPos[] future = new BlockPos[Math.min(3, this.pending.size() - 1)];
        int count = 0;
        while (count < future.length && this.pending.get(count).type != BlockType.OTHER) {
            BlockPos pos = this.pending.get(count + 1).pos;
            if (!mc.world.getBlockState(pos).getBlock().canBeReplaced(mc.world, pos)) break;
            future[count++] = pos;
        }
        return count == future.length ? future : Arrays.copyOf(future, count);
    }

    private int materialSlot(Pending pending) {
        int current = mc.player.inventory.selectedSlot;
        if (this.matches(mc.player.inventory.getItem(current), pending.type, pending.blockId)) {
            return current;
        }
        return Utils.findHotbarSlot(stack -> this.matches(stack, pending.type, pending.blockId));
    }

    private boolean matches(ItemStack stack, BlockType type, int blockId) {
        return stack != null
                && stack.size > 0
                && stack.getItem() instanceof BlockItem
                && type.matches(((BlockItem) stack.getItem()).getBlock(), blockId);
    }

    // ---------------------------------------------------------------- bed + plan

    private boolean startPlan() {
        if (System.currentTimeMillis() < this.nextSearch) return false;
        BlockPos bed = this.findBed();
        if (bed == null) {
            this.nextSearch = System.currentTimeMillis() + 100L;
            return false;
        }
        BedFrame anchor = this.bedFrame(bed);
        BuildPlan plan = anchor == null ? null : this.selectPlan(anchor);
        if (anchor == null) {
            Utils.sendMessage("&7[Bed Defense] &cCould not determine your bed orientation.");
        } else if (plan == null) {
            Utils.sendMessage("&7[Bed Defense] &cYou do not have enough materials in your hotbar.");
        } else if (plan.remaining.isEmpty()) {
            Utils.sendMessage(
                    plan.complete
                            ? "&7[Bed Defense] &b" + plan.name + " &7is already complete at your bed."
                            : "&7[Bed Defense] &cThe remaining defense positions are obstructed.");
        } else {
            this.presetName = plan.name;
            this.bedCells = Arrays.asList(anchor.origin, anchor.other());
            this.pending = plan.remaining;
            return true;
        }
        this.stopBuild();
        return false;
    }

    private BlockPos findBed() {
        BlockPos origin = new BlockPos(mc.player);
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        List<BlockPos> beds = new ArrayList<>();
        SharedBlockHighlightCache.get().collectBedBlocks(mc.world, origin.add(-6, -6, -6), origin.add(5, 5, 5), beds);
        for (BlockPos pos : beds) {
            if (mc.world.getBlockState(pos).getBlock() != Blocks.BED) {
                continue;
            }
            double d = distanceSquared(pos);
            if (d < bestDistance) {
                bestDistance = d;
                best = pos;
            }
        }
        return best;
    }

    private BedFrame bedFrame(BlockPos pos) {
        BlockState state = mc.world.getBlockState(pos);
        if (state.getBlock() != Blocks.BED) {
            return null;
        }
        Direction facing = state.get(BedBlock.FACING);
        BlockPos foot = state.get(BedBlock.PART) == BedBlock.Part.FOOT ? pos : pos.offset(facing.getOpposite());
        BedFrame frame = new BedFrame(foot, facing);
        return frame.isValid(mc.world) ? frame : null;
    }

    /** Layout coordinates always run from the actual foot to the head. */
    private static final class BedFrame {
        final BlockPos origin;
        final Direction facing;
        final int fx, fz;

        BedFrame(BlockPos origin, Direction facing) {
            this.origin = origin;
            this.facing = facing;
            this.fx = facing.getOffsetX();
            this.fz = facing.getOffsetZ();
        }

        BlockPos other() {
            return this.origin.offset(this.facing);
        }

        boolean isValid(World world) {
            return this.matches(world.getBlockState(this.origin), BedBlock.Part.FOOT)
                    && this.matches(world.getBlockState(this.other()), BedBlock.Part.HEAD);
        }

        private boolean matches(BlockState state, BedBlock.Part part) {
            return state.getBlock() == Blocks.BED
                    && state.get(BedBlock.PART) == part
                    && state.get(BedBlock.FACING) == this.facing;
        }

        BlockPos position(Placement placement) {
            return this.origin.add(
                    placement.z * this.fx - placement.x * this.fz,
                    placement.y,
                    placement.z * this.fz + placement.x * this.fx);
        }
    }

    /** Prefer the first buildable preset; retain an obstructed one for the status message. */
    private BuildPlan selectPlan(BedFrame bed) {
        BuildPlan obstructed = null;
        // All presets here are alternatives for the same click-free planning pass.
        int materialCount = -1;
        presets:
        for (Preset preset : this.orderedPresets()) {
            if (!this.isEnabled(preset)) continue;
            if (materialCount < 0) {
                materialCount = 0;
                boolean creative = mc.interactionManager.hasCreativeInventory();
                for (int slot = 0; slot < this.materials.length; slot++) {
                    ItemStack stack = mc.player.inventory.getItem(slot);
                    if (stack == null || stack.size <= 0 || !(stack.getItem() instanceof BlockItem)) continue;
                    this.materials[materialCount] = ((BlockItem) stack.getItem()).getBlock();
                    this.available[materialCount++] = creative ? 256 : stack.size;
                }
            }
            System.arraycopy(this.available, 0, this.remaining, 0, materialCount);
            List<Pending> positions = new ArrayList<>();
            boolean complete = true;
            for (Placement placement : preset.placements) {
                BlockPos pos = bed.position(placement);
                Block block = mc.world.getBlockState(pos).getBlock();
                if (placement.type.matches(block, placement.blockId)) continue;
                complete = false;
                if (block.canBeReplaced(mc.world, pos)) {
                    int slot = 0;
                    while (slot < materialCount
                            && (this.remaining[slot] < 1
                                    || !placement.type.matches(this.materials[slot], placement.blockId))) {
                        slot++;
                    }
                    if (slot == materialCount) continue presets;
                    this.remaining[slot]--;
                } else if (positions.isEmpty()) {
                    break;
                }
                positions.add(new Pending(pos, placement.type, placement.blockId));
            }
            if (complete || !positions.isEmpty()) return new BuildPlan(preset.name, positions, complete);
            if (obstructed == null) obstructed = new BuildPlan(preset.name, positions, false);
        }
        return obstructed;
    }

    public int movementKeys() {
        if (this.movementKeys != 0
                && this.isEnabled()
                && this.buildActive
                && this.recording == null
                && !Utils.isLocalPlayerSubUpdate()
                && Utils.nullCheck()
                && this.canSteer()) {
            this.navigator.applied(this.movementKeys, mc.player);
            return this.movementKeys;
        }
        return 0;
    }

    private boolean canSteer() {
        return this.optimizeMovement.isToggled()
                && mc.screen == null
                && !isMovementKeyDown()
                && mc.player.vehicle == null
                && !mc.player.abilities.flying
                && !mc.player.isInWater();
    }

    private static boolean isMovementKeyDown() {
        return mc.options.forwardKey.isPressed()
                || mc.options.leftKey.isPressed()
                || mc.options.backKey.isPressed()
                || mc.options.rightKey.isPressed()
                || mc.options.jumpKey.isPressed()
                || Utils.isBindDown(mc.options.sneakKey);
    }

    private void resetBlockHistory() {
        if (this.buildWorld != mc.world) {
            this.brokenAt.clear();
            this.confirmedBlocks.clear();
        }
    }

    // Repeated AIR or a correction for an unconfirmed click is not evidence of a broken block.
    private void onBlockUpdate(BlockPos pos, BlockState state) {
        if (state.getBlock() == Blocks.AIR) {
            if (this.confirmedBlocks.remove(pos)) this.brokenAt.put(pos, System.currentTimeMillis());
        } else {
            if (this.confirmedBlocks.size() >= 512) this.confirmedBlocks.clear();
            this.confirmedBlocks.add(pos);
            this.brokenAt.remove(pos);
        }
    }

    @SubscribeEvent
    public void onReceivePacket(ReceivePacketEvent e) {
        if (e.getPacket() instanceof BlockUpdateS2CPacket) {
            BlockUpdateS2CPacket packet = (BlockUpdateS2CPacket) e.getPacket();
            this.onBlockUpdate(packet.getPos(), packet.getBlockState());
        } else if (e.getPacket() instanceof BlocksUpdateS2CPacket) {
            for (BlocksUpdateS2CPacket.BlockUpdate data : ((BlocksUpdateS2CPacket) e.getPacket()).getUpdates()) {
                this.onBlockUpdate(data.getBlockPos(), data.getBlockState());
            }
        } else return;
        if (this.brokenAt.size() > 512) {
            long now = System.currentTimeMillis();
            this.brokenAt.values().removeIf(t -> now - t > BROKEN_RETRY_MS);
        }
    }

    @SubscribeEvent
    public void onRenderWorld(RenderWorldLastEvent e) {
        if (!Utils.nullCheck()
                || !this.render.isToggled()
                || this.pending == null
                || (this.lastBuildKey != 0 && (this.buildWorld != mc.world || mc.screen != null))) {
            return;
        }
        boolean next = true;
        for (Pending p : this.pending) {
            if (p.isPlaced()) continue;
            RenderUtils.renderBlock(p.pos, next ? 0x6048DC70 : 0x3CB33636, true, true);
            next = false;
        }
    }

    // ---------------------------------------------------------------- presets

    private void registerPreset(Preset preset) {
        this.registerPreset(preset, true);
    }

    private void registerPreset(Preset preset, boolean enabled) {
        this.setPresetToggle(preset, enabled);
        this.registerSetting(preset.toggle);
        this.presets.add(preset);
        this.ordered = null;
    }

    private void setPresetToggle(Preset preset, boolean enabled) {
        String[] aliases = preset.formerNames.stream()
                .map(name -> this.defenses.getName() + "." + name)
                .toArray(String[]::new);
        preset.toggle = new ButtonSetting(this.defenses, preset.name, enabled, aliases) {
            @Override
            public void loadProfile(JsonObject data) {
                this.setEnabled(true);
                super.loadProfile(data);
            }
        };
        preset.toggle.visible = false;
    }

    @Override
    public String title() {
        return "Bed Defense";
    }

    @Override
    public String listTitle() {
        return "Preset priority";
    }

    @Override
    public String recordHint() {
        return "Build around a bed, then Ctrl+R";
    }

    @Override
    public boolean canReorder() {
        return true;
    }

    @Override
    public boolean isEnabled(Preset preset) {
        return preset.toggle.isToggled();
    }

    @Override
    public List<Preset> orderedPresets() {
        if (this.ordered == null) {
            Set<Preset> sorted = new LinkedHashSet<>();
            for (String name : this.priority.getEntries()) {
                for (Preset preset : this.presets) {
                    if (preset.name.equals(name) || preset.formerNames.contains(name)) {
                        sorted.add(preset);
                    }
                }
            }
            sorted.addAll(this.presets);
            this.ordered = Collections.unmodifiableList(new ArrayList<>(sorted));
        }
        return this.ordered;
    }

    @Override
    public void movePreset(Preset preset, int to) {
        List<Preset> order = new ArrayList<>(this.orderedPresets());
        int from = order.indexOf(preset);
        if (from >= 0 && to >= 0 && to < order.size() && from != to) {
            order.add(to, order.remove(from));
            this.savePriority(order);
        }
    }

    private void savePriority(List<Preset> order) {
        this.priority.clearEntries();
        for (Preset preset : order) {
            this.priority.addEntry(preset.name);
        }
        this.ordered = null;
        markProfileChanged();
    }

    @Override
    public void togglePreset(Preset preset) {
        if (this.presets.contains(preset)) {
            preset.toggle.toggle();
            markProfileChanged();
        }
    }

    private static void markProfileChanged() {
        if (Feral.currentProfile != null) {
            Feral.currentProfile.getModule().saved = false;
        }
    }

    private String nameError(String name, Preset except) {
        if (name.isEmpty() || name.length() > 32 || name.indexOf('\u00a7') >= 0) {
            return "Enter a name of 1 to 32 characters.";
        }
        for (Preset preset : this.presets) {
            if (preset != except
                    && (preset.name.equalsIgnoreCase(name)
                            || preset.formerNames.stream().anyMatch(name::equalsIgnoreCase))) {
                return NAME_USED;
            }
        }
        return null;
    }

    @Override
    public String editCustomPreset(Preset preset, String requestedName) {
        if (!this.isCustomPreset(preset)) {
            return "Only custom presets can be edited.";
        }
        String name = requestedName == null ? null : requestedName.trim();
        if (name != null) {
            String error = this.nameError(name, preset);
            if (error != null || name.equals(preset.name)) {
                return error;
            }
        }
        List<String> formerNames = new ArrayList<>();
        try {
            JsonArray source = readPresetsFile();
            int index = -1, matches = 0;
            boolean conflict = false;
            for (int i = 0; i < source.size(); i++) {
                String stored = presetName(source.get(i));
                if (preset.name.equals(stored)) {
                    index = i;
                    matches++;
                } else if (name != null && name.equalsIgnoreCase(stored)) {
                    conflict = true;
                }
            }
            if (matches > 0 && name != null && (conflict || matches > 1)) {
                return NAME_IN_FILE;
            }
            if (matches != 1) return "The layout file changed or has duplicate names.";
            if (name == null) {
                source.remove(index);
            } else {
                formerNames.add(preset.name);
                for (String old : preset.formerNames) {
                    if (!old.equals(name) && !old.equals(preset.name)) formerNames.add(old);
                }
                JsonObject object = source.get(index).getAsJsonObject();
                object.addProperty("name", name);
                JsonArray aliases = new JsonArray();
                formerNames.forEach(aliases::add);
                object.add("formerNames", aliases);
            }
            writePresetsFile(source);
        } catch (IOException | RuntimeException ex) {
            System.out.println("[Bed Defense] could not update presets: " + ex);
            return WRITE_PRESET_ERROR;
        }
        List<Preset> order = new ArrayList<>(this.orderedPresets());
        int position = order.indexOf(preset);
        int original = this.presets.indexOf(preset);
        int row = this.getSettings().indexOf(preset.toggle);
        if (name == null) {
            this.presets.remove(original);
            this.getSettings().remove(row);
            order.remove(position);
        } else {
            Preset renamed = new Preset(name, preset.placements, true, formerNames);
            this.setPresetToggle(renamed, this.isEnabled(preset));
            this.presets.set(original, renamed);
            this.getSettings().set(row, renamed.toggle);
            order.set(position, renamed);
        }
        this.savePriority(order);
        Setting.reloadModuleRows(this);
        return null;
    }

    @Override
    public String duplicatePreset(Preset preset, String requestedName) {
        if (!this.isCustomPreset(preset)) {
            return "Only custom presets can be duplicated.";
        }
        String name = requestedName.trim();
        String error = this.nameError(name, null);
        if (error != null) return error;
        if (this.presets.size() >= PRESET_LIMIT) return PRESET_LIMIT_ERROR;
        return this.appendPreset(new Preset(name, preset.placements, true), false);
    }

    private boolean isCustomPreset(Preset preset) {
        return preset != null && preset.custom && this.presets.contains(preset);
    }

    private String appendPreset(Preset preset, boolean enabled) {
        try {
            JsonArray definitions = readPresetsFile();
            for (JsonElement entry : definitions) {
                if (preset.name.equalsIgnoreCase(presetName(entry))) {
                    return NAME_IN_FILE;
                }
            }
            definitions.add(encodePreset(preset));
            writePresetsFile(definitions);
        } catch (IOException | RuntimeException ex) {
            System.out.println("[Bed Defense] could not save preset: " + ex);
            return WRITE_PRESET_ERROR;
        }
        this.registerPreset(preset, enabled);
        markProfileChanged();
        Setting.reloadModuleRows(this);
        return null;
    }

    // ---------------------------------------------------------------- recorder and HUD

    @Override
    public String beginRecording(String requestedName) {
        String name = requestedName.trim();
        if (this.recording != null) return "Save or cancel the current recording first.";
        String error = this.nameError(name, null);
        if (error != null) return error;
        if (!Utils.nullCheck()) return "Join a world before recording.";
        if (this.presets.size() >= PRESET_LIMIT) return PRESET_LIMIT_ERROR;
        this.resetBuild(false);
        Recording next = new Recording(name, mc.world);
        this.recording = next;
        boolean found = next.findAnchor();
        MinecraftForge.EVENT_BUS.register(next);
        message(found ? "Place blocks, then press Ctrl+R to save." : "Place a bed nearby to start recording.");
        return null;
    }

    @Override
    public boolean isRecording() {
        return this.recording != null;
    }

    @Override
    public void cancelRecording() {
        if (this.recording == null) return;
        MinecraftForge.EVENT_BUS.unregister(this.recording);
        this.recording = null;
        if (this.isEnabled() && this.buildBind.getKey() == 0) this.resetBuild(true);
    }

    public void recordPlacedBlock(World world, PlayerEntity player, BlockPos pos, Block block) {
        Recording current = this.recording;
        if (current == null
                || world != current.world
                || world != mc.world
                || player != mc.player
                || block == Blocks.BED
                || block == Blocks.AIR) {
            return;
        }
        if (current.anchor == null && !current.findAnchor()) return;
        BedFrame a = current.anchor;
        int dx = pos.getX() - a.origin.getX();
        int dy = pos.getY() - a.origin.getY();
        int dz = pos.getZ() - a.origin.getZ();
        int x = -dx * a.fz + dz * a.fx;
        int z = dx * a.fx + dz * a.fz;
        if ((x == 0 && dy == 0 && (z == 0 || z == 1)) || current.placements.containsKey(pos)) {
            return;
        }
        if (Math.abs(x) > 16 || Math.abs(dy) > 16 || Math.abs(z) > 16) {
            message("That block is too far from the bed to record.");
            return;
        }
        if (current.placements.size() >= RECORD_LIMIT) {
            message("This defense has reached the placement limit.");
            return;
        }
        current.placements.put(pos, new Placement(x, dy, z, BlockType.of(block), Block.getId(block)));
    }

    private final class Recording {
        final String name;
        final World world;
        final Map<BlockPos, Placement> placements = new LinkedHashMap<>();
        BedFrame anchor;
        int ticks;

        Recording(String name, World world) {
            this.name = name;
            this.world = world;
        }

        boolean findAnchor() {
            BlockPos bed = BedDefense.this.findBed();
            return bed != null && (this.anchor = BedDefense.this.bedFrame(bed)) != null;
        }

        @SubscribeEvent
        public void onTick(ClientTickEvent e) {
            if (e.phase != Phase.END) return;
            if (mc.world != this.world || mc.player == null || mc.player.getHealth() <= 0) {
                cancelRecording();
                return;
            }
            if (this.anchor == null) {
                if (++this.ticks % 5 == 0 && this.findAnchor()) {
                    message("Place blocks, then press Ctrl+R to save.");
                }
                return;
            }
            if (!this.anchor.isValid(mc.world)
                    || Math.min(distanceSquared(this.anchor.origin), distanceSquared(this.anchor.other())) > 400) {
                cancelRecording();
                message("Recording interrupted: bed lost or too far away.");
            }
        }

        @SubscribeEvent
        public void onKey(KeyEvent e) {
            if (e.inGui
                    || !e.state
                    || e.keyCode != Keyboard.KEY_R
                    || Keyboard.isRepeatEvent()
                    || !(Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL))) {
                return;
            }
            this.save();
        }

        private void save() {
            if (mc.world != this.world || mc.player == null) {
                cancelRecording();
                return;
            }
            if (this.anchor == null) {
                message("Place a bed before saving the layout.");
                return;
            }
            if (this.placements.isEmpty()) {
                message("Place at least one block before saving.");
                return;
            }
            // The linked map retains the first successful placement at each position, in order.
            String error = appendPreset(new Preset(this.name, new ArrayList<>(this.placements.values()), true), true);
            if (error != null) {
                message(error + " Recording is still active.");
                return;
            }
            cancelRecording();
            buildKeyWasDown = isBuildKeyDown(buildBind.getKey());
            message("Saved " + this.name + " (" + this.placements.size() + " blocks).");
        }

        @SubscribeEvent
        public void onRenderTick(RenderTickEvent e) {
            if (e.phase == Phase.END && statusHud.isToggled() && this.world == mc.world) {
                drawStatus(
                        this.anchor == null
                                ? "Recording " + this.name + " - place a bed"
                                : "Recording " + this.name + " - " + this.placements.size()
                                        + " blocks | Ctrl+R to save",
                        0xFFFFBB55);
            }
        }
    }

    @SubscribeEvent
    public void onRenderTick(RenderTickEvent e) {
        if (e.phase != Phase.END
                || !this.statusHud.isToggled()
                || this.recording != null
                || !this.buildActive
                || this.buildWorld != mc.world
                || this.pending == null) {
            return;
        }
        String text = this.presetName + " - " + this.pending.size() + " left";
        if (this.optimizeMovement.isToggled() && this.navigator.hasNoRoute()) text += " | no safe route";
        else if (this.nextStep != null) text += " | moving into position";
        else if (this.waitForClearance) text += " | waiting for clearance";
        drawStatus(text, 0xFF74DAFF);
    }

    static void drawStatus(String text, int color) {
        if (!Utils.nullCheck() || mc.options.hideGui || mc.screen != null) {
            return;
        }
        Window window = new Window(mc);
        text = mc.textRenderer.trim(text, Math.max(0, window.getWidth() - 12));
        int x = (window.getWidth() - mc.textRenderer.getWidth(text)) / 2;
        int y = Math.max(2, window.getHeight() - 62);
        mc.textRenderer.drawWithShadow(text, x, y, color);
    }

    private static void message(String text) {
        if (mc.player != null) {
            Utils.sendMessage("&7[Bed Defense] &b" + text);
        }
    }

    private static List<Preset> builtInPresets() {
        String path = "/assets/feral/beddefense/presets.json";
        try (java.io.InputStream stream = BedDefense.class.getResourceAsStream(path)) {
            if (stream == null) throw new IOException("Missing " + path);
            return decodePresets(
                    new JsonParser()
                            .parse(new java.io.InputStreamReader(stream, StandardCharsets.UTF_8))
                            .getAsJsonArray(),
                    false);
        } catch (IOException | RuntimeException ex) {
            System.out.println("[Bed Defense] could not load built-in presets: " + ex);
            return Collections.emptyList();
        }
    }

    private static File presetsFile() {
        return new File(FeralFiles.DIR, "beddefense.json");
    }

    /**
     * feral/beddefense.json: [{"name": "My defense", "placements": [[x, y, z, "WOOL"], [x, y, z, 49]]}]
     * x = right/left, y = up, z = along the bed (0 = foot, 1 = head).
     * The 4th value is a type (WOOL, GLASS, WOOD, END_STONE, CLAY, OBSIDIAN) or a block id.
     */
    private static List<Preset> loadCustomPresets() {
        File file = presetsFile();
        try {
            if (!file.exists()) {
                Files.createDirectories(file.toPath().getParent());
                Files.write(
                        file.toPath(),
                        ("[\n  {\"name\": \"Example (disable me)\", \"placements\": "
                                        + "[[0, 0, -1, \"WOOL\"], [0, 0, 2, \"WOOL\"], [-1, 0, 0, \"WOOL\"], [-1, 0, 1, \"WOOL\"], "
                                        + "[1, 0, 0, \"WOOL\"], [1, 0, 1, \"WOOL\"], [0, 1, 0, \"WOOL\"], [0, 1, 1, \"WOOL\"]]}\n]\n")
                                .getBytes(StandardCharsets.UTF_8));
            }
            return decodePresets(readPresetsFile(), true);
        } catch (Exception ex) {
            System.out.println("[Bed Defense] could not load " + file + ": " + ex);
            return Collections.emptyList();
        }
    }

    private static List<Preset> decodePresets(JsonArray data, boolean custom) {
        List<Preset> presets = new ArrayList<>();
        for (JsonElement element : data) {
            try {
                JsonObject object = element.getAsJsonObject();
                String name = object.get("name").getAsString();
                List<Placement> placements = new ArrayList<>();
                for (JsonElement entry : object.getAsJsonArray("placements")) {
                    JsonArray row = entry.getAsJsonArray();
                    JsonElement kind = row.get(3);
                    boolean numeric = kind.getAsJsonPrimitive().isNumber();
                    BlockType type = numeric
                            ? BlockType.OTHER
                            : BlockType.valueOf(kind.getAsString().toUpperCase(Locale.ROOT));
                    placements.add(new Placement(
                            row.get(0).getAsInt(),
                            row.get(1).getAsInt(),
                            row.get(2).getAsInt(),
                            type,
                            numeric ? kind.getAsInt() : type.previewId()));
                }
                if (placements.isEmpty()) continue;
                List<String> aliases = new ArrayList<>();
                JsonElement formerNames = object.get("formerNames");
                if (formerNames != null && formerNames.isJsonArray()) {
                    for (JsonElement alias : formerNames.getAsJsonArray()) {
                        if (alias.isJsonPrimitive()
                                && alias.getAsJsonPrimitive().isString()) aliases.add(alias.getAsString());
                    }
                }
                presets.add(new Preset(name, placements, custom, aliases));
            } catch (RuntimeException ex) {
                System.out.println(
                        "[Bed Defense] skipping an invalid " + (custom ? "custom" : "built-in") + " preset: " + ex);
            }
        }
        return presets;
    }

    private static String presetName(JsonElement entry) {
        if (!entry.isJsonObject()) return null;
        JsonElement value = entry.getAsJsonObject().get("name");
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    private static JsonArray readPresetsFile() throws IOException {
        Path path = presetsFile().toPath();
        // A malformed file is not treated as empty, so saving never replaces unreadable layouts.
        if (Files.notExists(path)) {
            return new JsonArray();
        }
        try (java.io.Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            return new JsonParser().parse(reader).getAsJsonArray();
        }
    }

    private static JsonObject encodePreset(Preset preset) {
        JsonObject object = new JsonObject();
        object.addProperty("name", preset.name);
        object.addProperty("footRelative", true);
        JsonArray placements = new JsonArray();
        for (Placement placement : preset.placements) {
            JsonArray row = new JsonArray();
            row.add(placement.x);
            row.add(placement.y);
            row.add(placement.z);
            if (placement.type == BlockType.OTHER) {
                row.add(placement.blockId);
            } else {
                row.add(placement.type.name());
            }
            placements.add(row);
        }
        object.add("placements", placements);
        return object;
    }

    private static void writePresetsFile(JsonArray presets) throws IOException {
        Path path = presetsFile().toPath();
        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), "beddefense-", ".tmp");
        try {
            try (java.io.Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(presets, writer);
            }
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
