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
import java.util.EnumSet;
import java.util.HashMap;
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
import net.minecraft.client.options.KeyBinding;
import net.minecraft.client.render.Window;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.s2c.play.BlockMiningProgressS2CPacket;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.BlocksUpdateS2CPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.lwjgl.input.Keyboard;
import pool.party.feral.Feral;
import pool.party.feral.FeralFiles;
import pool.party.feral.clickgui.BedDefensePopup;
import pool.party.feral.clickgui.PresetOwner;
import pool.party.feral.event.KeyEvent;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.helper.LocrawHelper;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.combat.KillAura;
import pool.party.feral.module.setting.Setting;
import pool.party.feral.module.setting.impl.BlockListSetting;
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
import pool.party.feral.utility.HypixelMaps;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.RotationUtils;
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
        /** A Bed Roof cell: any block there will do, and blocks come from the roof's own blacklist. */
        final boolean roof;

        Pending(BlockPos pos, BlockType type, int blockId) {
            this(pos, type, blockId, false);
        }

        Pending(BlockPos pos, BlockType type, int blockId, boolean roof) {
            this.pos = pos;
            this.type = type;
            this.blockId = blockId;
            this.roof = roof;
        }

        boolean isPlaced() {
            Block block = mc.world.getBlockState(this.pos).getBlock();
            return this.roof ? !block.canBeReplaced(mc.world, this.pos) : this.type.matches(block, this.blockId);
        }
    }

    private static final class BuildPlan {
        final Preset preset;
        final String name;
        final List<Pending> remaining;
        final boolean complete;

        BuildPlan(Preset preset, List<Pending> remaining, boolean complete) {
            this.preset = preset;
            this.name = preset.name;
            this.remaining = remaining;
            this.complete = complete;
        }
    }

    /** The preset that was built (or started) at a bed, for repair and the status overlay. */
    private static final class Built {
        final BedFrame frame;
        final Preset preset;

        Built(BedFrame frame, Preset preset) {
            this.frame = frame;
            this.preset = preset;
        }
    }

    // ---------------------------------------------------------------- settings / state
    private final GroupSetting builder = new GroupSetting("Builder");
    private final GroupSetting overlay = new GroupSetting("Defense status");
    private final ButtonSetting overlayEnabled = new ButtonSetting(this.overlay, "Enabled", true);
    private final ButtonSetting overlayHighlight = new ButtonSetting(this.overlay, "Highlight missing", true);
    private final SliderSetting overlayRange =
            new SliderSetting(this.overlay, "Range", " blocks", 24.0, 4.0, 64.0, 1.0);
    private final GroupSetting blockOff = new GroupSetting("Breaker block-off");
    private final ButtonSetting blockOffEnabled = new ButtonSetting(this.blockOff, "Enabled", false);
    private final SliderSetting blockOffReaction =
            new SliderSetting(this.blockOff, "Reaction", " ticks", 2.0, 0.0, 10.0, 1.0);
    private final ButtonSetting blockOffThroughPlayers = new ButtonSetting(this.blockOff, "Through players", true);
    private final SliderSetting blockOffExtra =
            new SliderSetting(this.blockOff, "Max extra size", " blocks", 1.0, 0.0, 3.0, 1.0);
    private final BlockListSetting blockOffBlacklist = new BlockListSetting(this.blockOff, "Blacklisted blocks");
    private final GroupSetting roof = new GroupSetting("Bed Roof");
    private final KeySetting roofKey = new KeySetting(this.roof, "Roof key", 0);
    private final SliderSetting roofGap = new SliderSetting(this.roof, "Air gap", " blocks", 2.0, 2.0, 3.0, 1.0);
    private final SliderSetting roofSize = new SliderSetting(this.roof, "Size", " blocks", 1.0, 0.0, 3.0, 1.0);
    private final BlockListSetting roofBlacklist = new BlockListSetting(this.roof, "Blacklisted blocks");
    private final SliderSetting waitToPlace;
    private final SliderSetting smoothing;
    private final ButtonSetting optimizeMovement;
    private final ButtonSetting render;
    private final ButtonSetting swing;
    private final KeySetting buildBind = new KeySetting(this.builder, "Build bind", 0) {
        @Override
        public void loadProfile(JsonObject data) {
            this.setKey(0);
            super.loadProfile(data);
        }
    };
    private final ButtonSetting hold = new ButtonSetting(this.builder, "Hold build bind", false) {
        @Override
        public void loadProfile(JsonObject data) {
            this.setEnabled(false);
            super.loadProfile(data);
        }
    };
    private final ButtonSetting statusHud = new ButtonSetting(this.builder, "Status HUD", true);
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
    private final Map<BlockPos, Built> built = new HashMap<>();
    private List<String> overlayLines = Collections.emptyList();
    private List<BlockPos> overlayMissing = Collections.emptyList();
    private int overlayTicks;
    private World overlayWorld;
    /** Enemies mining near a remembered bed, by entity id (from block-break animation packets). */
    private final Map<Integer, Mining> mining = new ConcurrentHashMap<>();
    /** Blocks of a defense area that someone broke while we saw them mine it: put back, by when it broke. */
    private final Map<BlockPos, long[]> refills = new ConcurrentHashMap<>();

    private BlockPos blockOffCell;
    private String blockOffName;
    private int playerTicks;
    private boolean roofKeyWasDown;
    /** Roof cells left while a roof is being built, else null. Separate from the builder: no walking, clicks stop it. */
    private List<Pending> roofPending;

    private World roofWorld;
    /** Roofs started per bed (frame origin): {y, minX, maxX, minZ, maxZ, facing}, so a restart finishes the same one. */
    private final Map<BlockPos, int[]> roofs = new HashMap<>();
    /** Input you held when the roof started: it only stops the roof once you press something new. */
    private int roofHeld;
    /** Cells the walker found no route to, tried again after the next placement. */
    private final Set<BlockPos> roofNoRoute = new HashSet<>();

    private int roofIdle;
    private int roofClimbs;
    private int roofClimbTries;
    private BlockPos roofTower;
    private boolean roofClimbing;

    public BedDefense() {
        super("Bed Defense", Module.category.player);
        this.registerSetting(new DescriptionSetting("Covers your bed (Adjust)"));
        // Settings moved into groups load their old ungrouped key as a fallback, so old profiles keep working.
        this.registerSetting(this.builder);
        this.registerSetting(this.buildBind);
        this.registerSetting(this.hold);
        this.registerSetting(
                this.waitToPlace = new SliderSetting(this.builder, "Wait to place", " ticks", 0.0, 0.0, 3.0, 1.0));
        this.registerSetting(
                this.smoothing = new SliderSetting(this.builder, "Smoothing", "%", 25.0, 0.0, 95.0, 1.0) {
                    @Override
                    public void loadProfile(JsonObject data) {
                        JsonElement old = data.get("Snapback speed");
                        if (!data.has(this.getProfileKey())
                                && !data.has(this.getName())
                                && old != null
                                && old.isJsonPrimitive()
                                && old.getAsJsonPrimitive().isNumber()) {
                            this.setValue(100 - old.getAsDouble());
                        } else {
                            super.loadProfile(data);
                        }
                    }
                });
        this.registerSetting(this.optimizeMovement = new ButtonSetting(this.builder, "Optimize movement", false));
        this.registerSetting(this.swing = new ButtonSetting(this.builder, "Clientside swing", true));
        this.registerSetting(this.render = new ButtonSetting(this.builder, "Render", true));
        this.registerSetting(this.statusHud);
        ButtonSetting manage = new ButtonSetting("Manage presets", () -> BedDefensePopup.open(this));
        manage.group = this.builder;
        this.registerSetting(manage);
        this.registerSetting(this.overlay);
        this.registerSetting(this.overlayEnabled);
        this.registerSetting(this.overlayHighlight);
        this.registerSetting(this.overlayRange);
        this.registerSetting(this.blockOff);
        this.registerSetting(this.blockOffEnabled);
        this.registerSetting(this.blockOffReaction);
        this.registerSetting(this.blockOffThroughPlayers);
        this.registerSetting(this.blockOffExtra);
        this.registerSetting(this.blockOffBlacklist);
        this.registerSetting(this.roof);
        this.registerSetting(this.roofKey);
        this.registerSetting(this.roofGap);
        this.registerSetting(this.roofSize);
        this.registerSetting(this.roofBlacklist);
        this.priority.visible = false;
        this.registerSetting(this.priority);
        builtInPresets().forEach(this::registerPreset);
        loadCustomPresets().forEach(this::registerPreset);
        // Registered for good so the world-change reset also happens while the module is off.
        MinecraftForge.EVENT_BUS.register(new OverlayListener());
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
        this.resetBuild(false);
    }

    @Override
    public void onDisable() {
        this.stopRoof(null);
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
        this.resetBuild(false, true);
    }

    private boolean updateBuildBind() {
        int key = this.buildBind.getKey();
        boolean wheel = isWheelBind(key);
        boolean down = this.isBuildKeyDown(key);
        // A Dial key slice also presses a scroll bind
        boolean pressed = wheel ? this.buildWheelPressed || this.buildBind.isPulsing() : down && !this.buildKeyWasDown;
        this.buildWheelPressed = false;
        if (this.lastBuildKey != key || this.buildWorld != mc.world) {
            this.lastBuildKey = key;
            this.resetBlockHistory();
            this.buildWorld = mc.world;
            this.buildKeyWasDown = down;
            this.resetBuild(false);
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
        this.playerTicks++;
        if (this.tickBlockOff()) return;
        if (this.finishing) {
            if (this.buildWorld == mc.world) this.placer.idle();
            if (!this.placer.isRotating() || this.buildWorld != mc.world) this.stopBuild();
            return;
        }
        boolean roofDown = mc.screen == null && this.recording == null && this.roofKey.isPressed();
        if (roofDown && !this.roofKeyWasDown) this.toggleRoof();
        this.roofKeyWasDown = roofDown;
        if (this.roofPending != null) {
            this.tickRoof();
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
        // A click hands control back: the roof stops and the click uses your own aim
        if (this.roofPending != null && mc.screen == null) {
            this.stopRoof(null);
            this.placer.reset();
            return;
        }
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
        java.util.function.Predicate<ItemStack> usable = stack -> this.matches(stack, pending.type, pending.blockId)
                && !(pending.roof && this.blacklisted(stack, this.roofBlacklist));
        if (usable.test(mc.player.inventory.getItem(current))) {
            return current;
        }
        return Utils.findHotbarSlot(usable);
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
        Preset repair = anchor == null ? null : this.rememberedPreset(anchor);
        BuildPlan plan = anchor == null ? null : this.selectPlan(anchor, repair);
        if (plan != null && (plan.complete || !plan.remaining.isEmpty())) {
            this.built.put(anchor.origin, new Built(anchor, plan.preset));
        }
        if (anchor == null) {
            Utils.sendMessage("&7[Bed Defense] &cCould not determine your bed orientation.");
        } else if (plan == null && repair != null) {
            Utils.sendMessage("&7[Bed Defense] &cNot enough " + this.shortMaterials(anchor, repair)
                    + " in your hotbar to repair &b" + repair.name + "&c.");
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
        BedFrame frame = frontTowardCenter(foot, facing)
                ? new BedFrame(foot, facing, facing)
                : new BedFrame(foot.offset(facing), facing.getOpposite(), facing);
        return frame.isValid(mc.world) ? frame : null;
    }

    /**
     * Presets put their tip past the head, but maps place beds either way round. Hypixel Bed Wars maps are built around
     * (0, 0), so the front is the end that points toward it. Falls back to the head when the bed lies sideways to it
     * (more than 60 degrees off the bed's axis).
     */
    private static boolean frontTowardCenter(BlockPos foot, Direction facing) {
        double toX = -(foot.getX() + 0.5 + facing.getOffsetX() * 0.5);
        double toZ = -(foot.getZ() + 0.5 + facing.getOffsetZ() * 0.5);
        double along = toX * facing.getOffsetX() + toZ * facing.getOffsetZ();
        return along >= 0 || along * along < 0.25 * (toX * toX + toZ * toZ);
    }

    /** Layout coordinates run from the back of the bed (z = 0) to its front (z = 1), whatever the block's facing. */
    private static final class BedFrame {
        final BlockPos origin;
        final Direction facing;
        final Direction blockFacing;
        final int fx, fz;

        BedFrame(BlockPos origin, Direction facing, Direction blockFacing) {
            this.origin = origin;
            this.facing = facing;
            this.blockFacing = blockFacing;
            this.fx = facing.getOffsetX();
            this.fz = facing.getOffsetZ();
        }

        BlockPos other() {
            return this.origin.offset(this.facing);
        }

        boolean isValid(World world) {
            boolean headFirst = this.facing != this.blockFacing;
            return this.matches(world.getBlockState(this.origin), headFirst ? BedBlock.Part.HEAD : BedBlock.Part.FOOT)
                    && this.matches(
                            world.getBlockState(this.other()), headFirst ? BedBlock.Part.FOOT : BedBlock.Part.HEAD);
        }

        private boolean matches(BlockState state, BedBlock.Part part) {
            return state.getBlock() == Blocks.BED
                    && state.get(BedBlock.PART) == part
                    && state.get(BedBlock.FACING) == this.blockFacing;
        }

        BlockPos position(Placement placement) {
            return this.origin.add(
                    placement.z * this.fx - placement.x * this.fz,
                    placement.y,
                    placement.z * this.fz + placement.x * this.fx);
        }
    }

    /** The preset built at this bed before, if it still exists and is enabled. */
    private Preset rememberedPreset(BedFrame bed) {
        Built entry = this.built.get(bed.origin);
        return entry != null
                        && entry.frame.facing == bed.facing
                        && this.presets.contains(entry.preset)
                        && this.isEnabled(entry.preset)
                ? entry.preset
                : null;
    }

    /**
     * Prefer the first buildable preset; retain an obstructed one for the status message. A bed that already has a
     * preset only repairs that one, so missing materials don't start a different layout on top of it.
     */
    private BuildPlan selectPlan(BedFrame bed, Preset repair) {
        BuildPlan obstructed = null;
        // All presets here are alternatives for the same click-free planning pass.
        int materialCount = -1;
        presets:
        for (Preset preset : repair != null ? Collections.singletonList(repair) : this.orderedPresets()) {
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
            if (complete || !positions.isEmpty()) return new BuildPlan(preset, positions, complete);
            if (obstructed == null) obstructed = new BuildPlan(preset, positions, false);
        }
        return obstructed;
    }

    public int movementKeys() {
        if (this.movementKeys != 0
                && this.isEnabled()
                && (this.buildActive || this.roofPending != null)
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
        // The roof always walks: you take over by pressing anything
        return (this.optimizeMovement.isToggled() || this.roofPending != null)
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
            // Broken: they start on the next block, which sends a new animation. Remember the spot to put it back.
            for (Map.Entry<Integer, Mining> m : this.mining.entrySet()) {
                if (m.getValue().pos.equals(pos)) {
                    this.mining.remove(m.getKey());
                    this.refills.put(pos, new long[] {System.currentTimeMillis(), m.getKey()});
                }
            }
            if (this.confirmedBlocks.remove(pos)) this.brokenAt.put(pos, System.currentTimeMillis());
        } else {
            if (this.confirmedBlocks.size() >= 512) this.confirmedBlocks.clear();
            this.confirmedBlocks.add(pos);
            this.brokenAt.remove(pos);
        }
    }

    @SubscribeEvent
    public void onReceivePacket(ReceivePacketEvent e) {
        if (e.getPacket() instanceof BlockMiningProgressS2CPacket) {
            BlockMiningProgressS2CPacket packet = (BlockMiningProgressS2CPacket) e.getPacket();
            int progress = packet.getProgress();
            if (progress < 0 || progress > 9) {
                this.mining.remove(packet.getPlayerId());
            } else {
                Mining old = this.mining.get(packet.getPlayerId());
                boolean same = old != null && old.pos.equals(packet.getPos());
                this.mining.put(
                        packet.getPlayerId(),
                        new Mining(packet.getPos(), same ? old.since : -1, System.currentTimeMillis()));
            }
            return;
        }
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
        List<Pending> roofCells = this.roofPending;
        if (roofCells != null && Utils.nullCheck() && this.render.isToggled() && mc.screen == null) {
            boolean first = true;
            for (Pending p : roofCells) {
                if (p.isPlaced()) continue;
                RenderUtils.renderBlock(p.pos, first ? 0x6048DC70 : 0x3C3399FF, true, true);
                first = false;
            }
        }
        if (!Utils.nullCheck()
                || !this.render.isToggled()
                || this.pending == null
                || this.buildWorld != mc.world
                || mc.screen != null) {
            return;
        }
        boolean next = true;
        for (Pending p : this.pending) {
            if (p.isPlaced()) continue;
            RenderUtils.renderBlock(p.pos, next ? 0x6048DC70 : 0x3CB33636, true, true);
            next = false;
        }
    }

    // ---------------------------------------------------------------- bed roof

    /** Glass first (blast-proof in Bed Wars), then softest first so the hard blocks stay for the defense. */
    private static final BlockType[] ROOF_ORDER = {
        BlockType.GLASS, BlockType.WOOL, BlockType.CLAY, BlockType.WOOD, BlockType.END_STONE, BlockType.OBSIDIAN
    };

    /** Roof key: starts a roof at the nearest bed, or stops the one that's being built. */
    private void toggleRoof() {
        if (this.roofPending != null) {
            this.stopRoof(null);
            return;
        }
        BlockPos bed = this.findBed();
        BedFrame frame = bed == null ? null : this.bedFrame(bed);
        if (frame == null) {
            Utils.sendMessage("&7[Bed Defense] &cNo bed nearby for a roof.");
            return;
        }
        List<Pending> plan = new ArrayList<>();
        String error = this.roofPlan(frame, plan);
        if (error != null) {
            Utils.sendMessage("&7[Bed Defense] &c" + error);
            return;
        }
        // The roof takes over from a running build
        if (this.buildActive) this.resetBuild(false);
        this.roofPending = plan;
        this.roofWorld = mc.world;
        this.roofIdle = 0;
        this.roofClimbs = 0;
        this.roofClimbTries = 0;
        this.roofTower = null;
        this.roofClimbing = false;
        this.roofHeld = heldInput();
        this.roofNoRoute.clear();
        this.navigator.reset();
    }

    /** Walking, jumping, sneaking or clicking yourself, as bits. */
    private static int heldInput() {
        KeyBinding[] keys = {
            mc.options.forwardKey,
            mc.options.backKey,
            mc.options.leftKey,
            mc.options.rightKey,
            mc.options.jumpKey,
            mc.options.sneakKey,
            mc.options.attackKey,
            mc.options.useKey
        };
        int held = 0;
        for (int i = 0; i < keys.length; i++) {
            if (Utils.isBindDown(keys[i])) held |= 1 << i;
        }
        return held;
    }

    private void stopRoof(String message) {
        if (this.roofPending == null) return;
        this.roofPending = null;
        this.roofTower = null;
        this.roofClimbing = false;
        this.navigator.reset();
        this.placer.returnToView();
        if (message != null) Utils.sendMessage("&7[Bed Defense] " + message);
    }

    /**
     * Places the roof from where you stand: the first cell it can reach, in plan order (each one touches a block). When
     * none is in reach it climbs: jumps and places a block under you, at most 4 blocks. Never walks, so WASD stays
     * yours; stops when done, after 2 s with nothing to place, or when you click.
     */
    private void tickRoof() {
        if (mc.world != this.roofWorld || mc.player.getHealth() <= 0) {
            this.stopRoof(null);
            return;
        }
        if (mc.screen != null) {
            this.placer.idle();
            return;
        }
        // Like Water Helper: anything you press yourself hands control back
        int held = heldInput();
        if ((held & ~this.roofHeld) != 0) {
            this.stopRoof(null);
            this.placer.reset();
            return;
        }
        this.roofHeld &= held;
        this.roofPending.removeIf(Pending::isPlaced);
        if (this.roofPending.isEmpty()) {
            this.stopRoof("&7Finished building &bBed Roof&7.");
            return;
        }
        this.placer.swing = this.swing.isToggled();
        int delay = (int) this.waitToPlace.getInput();
        // Climbing: look down at the block under us first, jump once we do, place under us at the top of the jump
        if (this.roofTower != null) {
            BlockPos tower = this.roofTower;
            if (this.solid(tower)) {
                this.roofTower = null;
                this.roofIdle = 0;
                this.roofClimbs++;
            } else if (++this.roofIdle > 30 || mc.player.onGround && !new BlockPos(mc.player).equals(tower)) {
                this.roofTower = null;
            } else if (mc.player.onGround && !this.roofClimbing) {
                this.placer.aim(new Vec3d(tower.getX() + 0.5, tower.getY(), tower.getZ() + 0.5));
                if (RotationUtils.serverRotations[1] > 70.0F) {
                    mc.player.jump();
                    this.roofClimbing = true;
                }
                return;
            } else {
                this.roofClimbing = false;
                Pending under = this.roofPending.get(0);
                this.placer.tick(tower, delay, () -> this.materialSlot(under), 4.0F, null);
                return;
            }
        }
        float[] server = RotationUtils.serverRotations;
        boolean onlyInUs = true;
        Pending walkTo = null;
        double walkDistance = Double.MAX_VALUE;
        for (Pending cell : this.roofPending) {
            // Where we stand gets left: the placer can't put a block into us
            if (mc.player.getShape().intersects(BuilderPlacer.blockBox(cell.pos))) continue;
            onlyInUs = false;
            if (BuilderPlacer.findPlacement(cell.pos, server, 4.0F) == null) {
                double distance = distanceSquared(cell.pos);
                if (distance < walkDistance && this.touchesBlock(cell.pos) && !this.roofNoRoute.contains(cell.pos)) {
                    walkTo = cell;
                    walkDistance = distance;
                }
                continue;
            }
            this.roofIdle = 0;
            this.roofNoRoute.clear();
            this.navigator.reset();
            this.placer.tick(cell.pos, delay, () -> this.materialSlot(cell), 4.0F, null);
            return;
        }
        if (onlyInUs) {
            this.stopRoof("&7Finished building &bBed Roof&7, except the spot you're standing in.");
            return;
        }
        // Walk to where the nearest cell that touches a block can be placed
        if (walkTo != null && this.canSteer()) {
            BedDefenseMovement motion = new BedDefenseMovement(1 + delay, false, null);
            this.navigator.target(walkTo.pos);
            this.nextStep = this.navigator.next(motion, false);
            if (this.nextStep != null) {
                this.movementKeys = this.plannedKeys(motion);
                this.roofIdle = 0;
                this.placer.pause(walkTo.pos);
                return;
            }
            // No way to that one: try the next cell first
            if (this.navigator.hasNoRoute()) {
                this.roofNoRoute.add(walkTo.pos);
                this.navigator.reset();
                this.placer.pause(walkTo.pos);
                return;
            }
            // At the end of a route: give the placer a moment before calling it unreachable
            if (this.roofIdle < 15) {
                this.roofIdle++;
                this.placer.pause(walkTo.pos);
                return;
            }
        }
        // Nothing to place: climb one block while our eyes are below the roof (the first roof block goes on top of
        // something, and a top face can only be clicked from above it) and there's room to jump
        BlockPos feet = new BlockPos(mc.player);
        int roofY = Integer.MIN_VALUE;
        for (Pending cell : this.roofPending) roofY = Math.max(roofY, cell.pos.getY());
        if (this.roofClimbs < 4
                && this.roofClimbTries < 8
                && mc.player.onGround
                && feet.getY() + 1 < roofY
                && !this.solid(feet.up(2))
                && this.solid(feet.down())) {
            this.roofClimbTries++;
            this.roofTower = feet;
            this.roofClimbing = false;
            this.roofIdle = 0;
            return;
        }
        this.placer.pause(this.roofPending.get(0).pos);
        if (++this.roofIdle > 40) {
            this.stopRoof("&cBed Roof: can't reach the roof from here (move closer), stopped.");
        }
    }

    private boolean touchesBlock(BlockPos pos) {
        for (Direction d : Direction.values()) {
            if (this.solid(pos.offset(d))) return true;
        }
        return false;
    }

    private static BlockPos at(BedFrame f, int x, int y, int z) {
        return f.origin.add(z * f.fx - x * f.fz, y, z * f.fz + x * f.fx);
    }

    private boolean solid(BlockPos pos) {
        return !mc.world.getBlockState(pos).getBlock().canBeReplaced(mc.world, pos);
    }

    /** Highest solid block of a column from 8 above the bed down to 3 below, or MIN_VALUE when there is none. */
    private int columnTop(BedFrame f, int x, int z) {
        for (int y = 8; y >= -3; y--) {
            if (this.solid(at(f, x, y, z))) return y;
        }
        return Integer.MIN_VALUE;
    }

    /**
     * A flat roof over the top ridge of the defense (the highest columns), Size blocks past it on every side, with Air
     * gap empty blocks between. Fills {@code plan} with a pillar (when nothing reaches the roof yet) and the roof cells
     * in an order where each one touches a block that's already there.
     */
    private String roofPlan(BedFrame f, List<Pending> plan) {
        Built known = this.built.get(f.origin);
        boolean preset = known != null && known.frame.facing == f.facing;
        int[] b = preset ? known.preset.previewBounds() : new int[] {-3, 0, -3, 4, 6, 5};
        int w = b[3] - b[0], depth = b[5] - b[2];
        int[][] top = new int[w][depth];
        for (int[] column : top) Arrays.fill(column, Integer.MIN_VALUE);
        if (preset) {
            // The defense itself, not whatever got stacked on it since (a climb tower, half a roof)
            for (Placement p : known.preset.placements) {
                top[p.x - b[0]][p.z - b[2]] = Math.max(top[p.x - b[0]][p.z - b[2]], p.y);
            }
        } else {
            for (int x = 0; x < w; x++) {
                for (int z = 0; z < depth; z++) top[x][z] = this.columnTop(f, x + b[0], z + b[2]);
            }
            // A column that sticks out 2+ above all its neighbours is a pillar or a tower, not the defense
            int[][] scanned = new int[w][];
            for (int x = 0; x < w; x++) scanned[x] = top[x].clone();
            for (int x = 0; x < w; x++) {
                for (int z = 0; z < depth; z++) {
                    int around = Integer.MIN_VALUE;
                    for (int[] o : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                        int nx = x + o[0], nz = z + o[1];
                        int n = nx >= 0 && nx < w && nz >= 0 && nz < depth
                                ? scanned[nx][nz]
                                : this.columnTop(f, nx + b[0], nz + b[2]);
                        around = Math.max(around, n);
                    }
                    if (scanned[x][z] >= around + 2) top[x][z] = around == Integer.MIN_VALUE ? 0 : around;
                }
            }
        }
        int maxTop = 0;
        for (int[] column : top) {
            for (int t : column) maxTop = Math.max(maxTop, t);
        }
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        Set<Long> ridge = new HashSet<>();
        for (int x = b[0]; x < b[3]; x++) {
            for (int z = b[2]; z < b[5]; z++) {
                if (top[x - b[0]][z - b[2]] != maxTop) continue;
                ridge.add(key(x, z));
                minX = Math.min(minX, x);
                maxX = Math.max(maxX, x);
                minZ = Math.min(minZ, z);
                maxZ = Math.max(maxZ, z);
            }
        }
        int size = (int) this.roofSize.getInput();
        minX -= size;
        maxX += size;
        minZ -= size;
        maxZ += size;
        int roofY = maxTop + (int) this.roofGap.getInput() + 1;
        int limit = this.buildLimit();
        if (limit != Integer.MAX_VALUE) {
            int highest = limit - f.origin.getY();
            if (highest < maxTop + 2) return "The roof would be above the build limit.";
            roofY = Math.min(roofY, highest);
        }
        // Started before at this bed: finish that one
        int[] saved = this.roofs.get(f.origin);
        if (saved != null && saved[5] == f.facing.ordinal()) {
            roofY = saved[0];
            minX = saved[1];
            maxX = saved[2];
            minZ = saved[3];
            maxZ = saved[4];
        }
        this.roofs.put(f.origin, new int[] {roofY, minX, maxX, minZ, maxZ, f.facing.ordinal()});

        // Roof cells, and where it can start: next to a block that's already there
        List<BlockPos> cells = new ArrayList<>();
        Map<BlockPos, int[]> local = new HashMap<>();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                BlockPos pos = at(f, x, roofY, z);
                local.put(pos, new int[] {x, z});
                if (!this.solid(pos)) cells.add(pos);
            }
        }
        if (cells.isEmpty()) return "There is already a roof.";
        List<BlockPos> order = new ArrayList<>();
        java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
        for (BlockPos pos : cells) {
            for (Direction d : Direction.values()) {
                BlockPos n = pos.offset(d);
                if (!local.containsKey(n) && this.solid(n)) {
                    queue.add(pos);
                    break;
                }
            }
        }
        if (queue.isEmpty()) {
            // Pillar: the column that needs the fewest blocks, preferring the back of the bed
            List<BlockPos> best = null;
            BlockPos bestRoof = null;
            double bestScore = Double.MAX_VALUE;
            for (int x = minX - 1; x <= maxX + 1; x++) {
                for (int z = minZ - 1; z <= maxZ + 1; z++) {
                    boolean inside = x >= minX && x <= maxX && z >= minZ && z <= maxZ;
                    boolean edge = !inside && (x >= minX && x <= maxX || z >= minZ && z <= maxZ);
                    if (!inside && !edge || ridge.contains(key(x, z))) continue;
                    int ground = this.columnTop(f, x, z);
                    if (ground == Integer.MIN_VALUE || ground >= roofY) continue;
                    List<BlockPos> column = new ArrayList<>();
                    boolean free = true;
                    for (int y = ground + 1; y <= (inside ? roofY - 1 : roofY); y++) {
                        BlockPos pos = at(f, x, y, z);
                        if (this.solid(pos)) free = false;
                        column.add(pos);
                    }
                    if (!free) continue;
                    double score = column.size() + 0.01 * z;
                    if (score < bestScore) {
                        bestScore = score;
                        best = column;
                        int rx = Math.max(minX, Math.min(maxX, x)), rz = Math.max(minZ, Math.min(maxZ, z));
                        bestRoof = at(f, rx, roofY, rz);
                    }
                }
            }
            if (best == null) return "Found no spot for a pillar up to the roof.";
            order.addAll(best);
            queue.add(bestRoof);
        }
        Set<BlockPos> seen = new HashSet<>(queue);
        while (!queue.isEmpty()) {
            BlockPos pos = queue.poll();
            if (!this.solid(pos)) order.add(pos);
            for (Direction d : new Direction[] {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST}) {
                BlockPos n = pos.offset(d);
                if (local.containsKey(n) && seen.add(n)) queue.add(n);
            }
        }

        // Materials: per cell the first type in ROOF_ORDER that's left in the hotbar
        Map<BlockType, Integer> left = new java.util.EnumMap<>(BlockType.class);
        boolean creative = mc.interactionManager.hasCreativeInventory();
        for (int slot = 0; slot < 9; slot++) {
            ItemStack stack = mc.player.inventory.getItem(slot);
            // Not isFullBlock: that leaves out glass (not an opaque cube), and every BlockType is a full block
            if (stack == null
                    || stack.size <= 0
                    || !(stack.getItem() instanceof BlockItem)
                    || this.blacklisted(stack, this.roofBlacklist)) continue;
            BlockType type = BlockType.of(((BlockItem) stack.getItem()).getBlock());
            if (type != BlockType.OTHER) left.merge(type, creative ? 256 : stack.size, Integer::sum);
        }
        for (BlockPos pos : order) {
            BlockType type = null;
            for (BlockType t : ROOF_ORDER) {
                if (left.getOrDefault(t, 0) > 0) {
                    type = t;
                    break;
                }
            }
            if (type == null) return "Not enough blocks for the roof (" + order.size() + " needed).";
            left.merge(type, -1, Integer::sum);
            plan.add(new Pending(pos, type, type.previewId(), true));
        }
        return null;
    }

    private static long key(int x, int z) {
        return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
    }

    /** Highest y blocks may go on this Bed Wars map, or MAX_VALUE when the map isn't known. */
    private int buildLimit() {
        String type = LocrawHelper.getGameType();
        String map = type == null || type.equalsIgnoreCase("BEDWARS") ? LocrawHelper.getMap() : null;
        int limit = map == null ? -1 : HypixelMaps.maxBuild(map, "BEDWARS");
        return limit > 0 ? limit - 1 : Integer.MAX_VALUE;
    }

    // ---------------------------------------------------------------- breaker block-off

    private static final class Mining {
        final BlockPos pos;
        /** Player tick when we first saw them on this block, -1 until the next tick picks it up. */
        int since;

        final long updated;

        Mining(BlockPos pos, int since, long updated) {
            this.pos = pos;
            this.since = since;
            this.updated = updated;
        }
    }

    /**
     * When an enemy mines our bed or its defense, places a block in the first free cell on the line from their eyes to
     * that block. A legit client then mines the new block (progress starts over); once a layer breaks, the line runs
     * through the hole, so the hole gets plugged. Returns true while it uses the placer this tick.
     */
    private boolean tickBlockOff() {
        BlockPos cell = null;
        String name = null;
        if (this.isEnabled()
                && this.blockOffEnabled.isToggled()
                && this.recording == null
                && mc.screen == null
                && !this.built.isEmpty()
                && !(ModuleManager.killAura != null && ModuleManager.killAura.isEnabled() && KillAura.target != null)) {
            long now = System.currentTimeMillis();
            double best = Double.MAX_VALUE;
            for (Map.Entry<Integer, Mining> entry : this.mining.entrySet()) {
                Mining m = entry.getValue();
                Entity entity = mc.world.getEntity(entry.getKey());
                if (now - m.updated > 3000L
                        || !(entity instanceof PlayerEntity)
                        || entity == mc.player
                        || Utils.isTeammate(entity)
                        || entity.squaredDistanceTo(m.pos.getX() + 0.5, m.pos.getY() + 0.5, m.pos.getZ() + 0.5) > 49) {
                    this.mining.remove(entry.getKey());
                    continue;
                }
                if (m.since < 0) m.since = this.playerTicks;
                if (this.playerTicks - m.since < this.blockOffReaction.getInput()) continue;
                Built bed = this.protecting(m.pos);
                if (bed == null) continue;
                BlockPos candidate = this.blockOffCell((PlayerEntity) entity, m.pos, bed);
                double d = candidate == null ? 0 : distanceSquared(candidate);
                if (candidate != null && d < best) {
                    best = d;
                    cell = candidate;
                    name = "Blocking off " + entity.getName();
                }
            }
        }
        if (cell == null && this.isEnabled() && this.blockOffEnabled.isToggled() && this.recording == null) {
            double best = Double.MAX_VALUE;
            long now = System.currentTimeMillis();
            for (Map.Entry<BlockPos, long[]> refill : this.refills.entrySet()) {
                BlockPos pos = refill.getKey();
                Entity breaker = mc.world.getEntity((int) refill.getValue()[1]);
                if (now - refill.getValue()[0] > 5000L
                        || breaker != null && Utils.isTeammate(breaker)
                        || !mc.world.getBlockState(pos).getBlock().canBeReplaced(mc.world, pos)
                        || this.protecting(pos) == null) {
                    this.refills.remove(pos);
                    continue;
                }
                double d = distanceSquared(pos);
                if (d < best && this.canBlockOff(pos, null)) {
                    best = d;
                    cell = pos;
                    name = "Refilling a hole";
                }
            }
        }
        // No usable block (all blacklisted or none): don't turn toward a spot we can't fill
        BlockPos target = cell != null && this.blockOffSlot(cell) >= 0 ? cell : null;
        if (target == null) {
            if (this.blockOffCell != null) {
                this.blockOffCell = null;
                this.blockOffName = null;
                if (!this.buildActive) this.placer.returnToView();
            }
            return false;
        }
        this.blockOffCell = target;
        this.blockOffName = name;
        this.navigator.reset();
        this.placer.swing = this.swing.isToggled();
        this.placer.tick(target, 0, () -> this.blockOffSlot(target), 4.0F, null);
        return true;
    }

    /** The remembered bed whose defense area (preset bounds plus Max extra size, bed included) contains this block. */
    private Built protecting(BlockPos pos) {
        for (Built entry : this.built.values()) {
            BedFrame f = entry.frame;
            int dx = pos.getX() - f.origin.getX(), dy = pos.getY() - f.origin.getY(), dz = pos.getZ() - f.origin.getZ();
            int x = -dx * f.fz + dz * f.fx, z = dx * f.fx + dz * f.fz;
            int[] b = entry.preset.previewBounds();
            // The preset plus the extra size; never below it (that's the floor)
            int e = (int) this.blockOffExtra.getInput();
            if (x >= b[0] - e
                    && x < b[3] + e
                    && dy >= b[1]
                    && dy < b[4] + e
                    && z >= b[2] - e
                    && z < b[5] + e
                    && f.isValid(mc.world)) {
                return entry;
            }
        }
        return null;
    }

    /** First free cell on the breaker's line of sight, counted from the mined block, that we can reach. */
    private BlockPos blockOffCell(PlayerEntity breaker, BlockPos mined, Built bed) {
        Vec3d eyes = new Vec3d(breaker.x, breaker.y + breaker.getEyeHeight(), breaker.z);
        Vec3d to = new Vec3d(mined.getX() + 0.5, mined.getY() + 0.5, mined.getZ() + 0.5);
        Vec3d own = mc.player.getEyePosition(1.0F);
        BlockPos last = mined;
        for (int i = 1; i < 100; i++) {
            double t = 1.0 - i / 100.0;
            BlockPos pos = new BlockPos(
                    eyes.x + (to.x - eyes.x) * t, eyes.y + (to.y - eyes.y) * t, eyes.z + (to.z - eyes.z) * t);
            if (pos.equals(last)) continue;
            last = pos;
            if (breaker.getShape().intersects(BuilderPlacer.blockBox(pos))) return null;
            if (!mc.world.getBlockState(pos).getBlock().canBeReplaced(mc.world, pos)) return null;
            // Further out only gets further from the defense
            if (this.protecting(pos) != bed) return null;
            if (this.canBlockOff(pos, own)) return pos;
        }
        return null;
    }

    /** In reach, no one standing in it, and (unless Through players) no player between us and it. */
    private boolean canBlockOff(BlockPos pos, Vec3d own) {
        if (own == null) own = mc.player.getEyePosition(1.0F);
        Box box = BuilderPlacer.blockBox(pos);
        if (pos.squaredDistanceToCenter(own.x, own.y, own.z) > 20.25 || !mc.world.isUnobstructed(box, null)) {
            return false;
        }
        if (this.blockOffThroughPlayers.isToggled()) return true;
        Vec3d center = new Vec3d(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        for (PlayerEntity player : mc.world.players) {
            if (player == mc.player) continue;
            float grow = player.getPickRadius();
            Box shape = player.getShape().grown(grow, grow, grow);
            if (shape.contains(own) || shape.clip(own, center) != null) return false;
        }
        return true;
    }

    /**
     * The preset's block for that spot when we have it, else the hardest full block (resets them the longest). Never a
     * blacklisted block.
     */
    private int blockOffSlot(BlockPos cell) {
        for (Built entry : this.built.values()) {
            for (Placement placement : entry.preset.placements) {
                if (entry.frame.position(placement).equals(cell)) {
                    int slot = Utils.findHotbarSlot(stack ->
                            this.matches(stack, placement.type, placement.blockId) && !this.blacklisted(stack));
                    if (slot >= 0) return slot;
                }
            }
        }
        return Utils.bestHotbarSlot(
                stack -> BuilderPlacer.isFullBlock(stack) && !this.blacklisted(stack),
                stack -> ((BlockItem) stack.getItem()).getBlock().getMiningTime(mc.world, BlockPos.ORIGIN));
    }

    private boolean blacklisted(ItemStack stack) {
        return this.blacklisted(stack, this.blockOffBlacklist);
    }

    private boolean blacklisted(ItemStack stack, BlockListSetting list) {
        if (stack == null || !(stack.getItem() instanceof BlockItem)) return false;
        Object key = Block.REGISTRY.getKey(((BlockItem) stack.getItem()).getBlock());
        if (key == null) return false;
        String registryId = key.toString();
        int meta = stack.getMetadata();
        return list.contains(meta != 0 ? registryId + ":" + meta : registryId) || list.contains(registryId);
    }

    // ---------------------------------------------------------------- defense status overlay

    /** Materials the hotbar has too few of to fill the empty spots of this preset, e.g. "end stone, wool". */
    private String shortMaterials(BedFrame bed, Preset preset) {
        Map<String, Integer> needed = new LinkedHashMap<>();
        Map<String, Placement> kinds = new HashMap<>();
        for (Placement placement : preset.placements) {
            BlockPos pos = bed.position(placement);
            Block block = mc.world.getBlockState(pos).getBlock();
            if (placement.type.matches(block, placement.blockId) || !block.canBeReplaced(mc.world, pos)) continue;
            String name = placement.materialName().toLowerCase(Locale.ROOT);
            needed.merge(name, 1, Integer::sum);
            kinds.putIfAbsent(name, placement);
        }
        List<String> short_ = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : needed.entrySet()) {
            Placement kind = kinds.get(entry.getKey());
            int have = 0;
            for (int slot = 0; slot < 9; slot++) {
                ItemStack stack = mc.player.inventory.getItem(slot);
                if (this.matches(stack, kind.type, kind.blockId)) have += stack.size;
            }
            if (have < entry.getValue()) short_.add(entry.getKey());
        }
        return short_.isEmpty() ? "materials" : String.join(", ", short_);
    }

    private final class OverlayListener {
        @SubscribeEvent
        public void onClientTick(ClientTickEvent e) {
            if (e.phase == Phase.END) updateOverlay();
        }

        @SubscribeEvent
        public void onRenderWorld(RenderWorldLastEvent e) {
            if (Utils.nullCheck()) renderOverlayHighlight();
        }

        @SubscribeEvent
        public void onRenderTick(RenderTickEvent e) {
            if (e.phase == Phase.END && recording == null) renderOverlayText();
            List<Pending> roofCells = roofPending;
            if (e.phase == Phase.END && statusHud.isToggled() && roofCells != null && blockOffName == null) {
                drawStatus(
                        "Bed Roof - " + roofCells.size() + " left" + (roofTower != null ? " | climbing" : "")
                                + " | click to stop",
                        0xFF74DAFF);
            }
            if (e.phase == Phase.END && statusHud.isToggled() && blockOffName != null && isEnabled()) {
                drawStatus(blockOffName, 0xFFFF7755);
            }
        }
    }

    private void updateOverlay() {
        if (mc.world != this.overlayWorld) {
            this.overlayWorld = mc.world;
            this.built.clear();
            this.roofs.clear();
            this.mining.clear();
            this.refills.clear();
        }
        if (++this.overlayTicks % 5 != 0) return;
        List<String> lines = Collections.emptyList();
        List<BlockPos> missing = Collections.emptyList();
        Built nearest = null;
        if (this.isEnabled() && this.overlayEnabled.isToggled() && Utils.nullCheck()) {
            double range = this.overlayRange.getInput(), best = range * range;
            for (Built entry : this.built.values()) {
                double d = Math.min(distanceSquared(entry.frame.origin), distanceSquared(entry.frame.other()));
                if (d <= best && entry.frame.isValid(mc.world)) {
                    best = d;
                    nearest = entry;
                }
            }
        }
        if (nearest != null) {
            missing = new ArrayList<>();
            lines = this.describeMissing(nearest, missing);
        }
        this.overlayLines = lines;
        this.overlayMissing = missing;
    }

    /**
     * One line per material, e.g. "2 end stone: front, left" or "wool instead of end stone: top". Fills {@code
     * positions} with every spot that doesn't match the preset.
     */
    private List<String> describeMissing(Built entry, List<BlockPos> positions) {
        Map<String, int[]> counts = new LinkedHashMap<>();
        Map<String, Set<Side>> sides = new LinkedHashMap<>();
        for (Placement placement : entry.preset.placements) {
            BlockPos pos = entry.frame.position(placement);
            Block block = mc.world.getBlockState(pos).getBlock();
            if (placement.type.matches(block, placement.blockId)) continue;
            positions.add(pos);
            String want = placement.materialName().toLowerCase(Locale.ROOT);
            String key = block.canBeReplaced(mc.world, pos)
                    ? want
                    : Placement.of(0, 0, 0, block).materialName().toLowerCase(Locale.ROOT) + " instead of " + want;
            counts.computeIfAbsent(key, k -> new int[1])[0]++;
            sides.computeIfAbsent(key, k -> EnumSet.noneOf(Side.class)).add(Side.of(placement));
        }
        if (counts.isEmpty()) return Collections.emptyList();
        List<String> lines = new ArrayList<>();
        lines.add(entry.preset.name + " - " + positions.size() + " missing");
        for (Map.Entry<String, int[]> count : counts.entrySet()) {
            List<String> names = new ArrayList<>();
            for (Side side : sides.get(count.getKey())) names.add(side.label);
            lines.add(count.getValue()[0] + " " + count.getKey() + ": " + String.join(", ", names));
        }
        return lines;
    }

    /** Where a placement sits, seen from the back of the bed looking to the front (the map center). */
    private enum Side {
        TOP("top"),
        UNDER("under"),
        FRONT("front"),
        BACK("back"),
        LEFT("left"),
        RIGHT("right"),
        FRONT_LEFT("front left"),
        FRONT_RIGHT("front right"),
        BACK_LEFT("back left"),
        BACK_RIGHT("back right");

        final String label;

        Side(String label) {
            this.label = label;
        }

        static Side of(Placement p) {
            int along = p.z > 1 ? p.z - 1 : Math.min(p.z, 0);
            int ax = Math.abs(p.x), az = Math.abs(along);
            if (ax == 0 && az == 0) return p.y > 0 ? TOP : UNDER;
            if (az > ax) return along > 0 ? FRONT : BACK;
            if (ax > az) return p.x > 0 ? RIGHT : LEFT;
            return along > 0 ? (p.x > 0 ? FRONT_RIGHT : FRONT_LEFT) : (p.x > 0 ? BACK_RIGHT : BACK_LEFT);
        }
    }

    private void renderOverlayHighlight() {
        // While building, the build render already marks what's left.
        if (!this.overlayEnabled.isToggled()
                || !this.overlayHighlight.isToggled()
                || this.overlayMissing.isEmpty()
                || mc.screen != null
                || (this.buildActive && this.pending != null)) return;
        for (BlockPos pos : this.overlayMissing) {
            Block block = mc.world.getBlockState(pos).getBlock();
            RenderUtils.renderBlock(pos, block.canBeReplaced(mc.world, pos) ? 0x50FFAA33 : 0x50FF4444, true, false);
        }
    }

    private void renderOverlayText() {
        if (!this.overlayEnabled.isToggled()
                || this.overlayLines.isEmpty()
                || !Utils.nullCheck()
                || mc.options.hideGui
                || mc.screen != null) return;
        Window window = new Window(mc);
        // Above the build status line, which sits at height - 62.
        int y = Math.max(2, window.getHeight() - 74 - (this.overlayLines.size() - 1) * 10);
        for (int i = 0; i < this.overlayLines.size(); i++) {
            String text = mc.textRenderer.trim(this.overlayLines.get(i), Math.max(0, window.getWidth() - 12));
            int x = (window.getWidth() - mc.textRenderer.getWidth(text)) / 2;
            mc.textRenderer.drawWithShadow(text, x, y + i * 10, i == 0 ? 0xFFFFAA33 : 0xFFE0E0E0);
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
                || this.blockOffName != null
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
     * x = right/left, y = up, z = along the bed (0 = back, 1 = front, the end facing the map center).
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
