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
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.block.BedBlock;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.SlabBlock;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.gui.screen.game.inventory.ChestScreen;
import net.minecraft.client.gui.screen.game.inventory.SurvivalInventoryScreen;
import net.minecraft.client.render.Window;
import net.minecraft.client.render.world.BlockMiningProgress;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.PrimedTntEntity;
import net.minecraft.entity.living.ArmorStandEntity;
import net.minecraft.entity.living.mob.passive.VillagerEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.inventory.menu.ChestMenu;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.BlocksUpdateS2CPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import net.minecraft.world.World;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import pool.party.feral.Feral;
import pool.party.feral.FeralFiles;
import pool.party.feral.clickgui.BedDefensePopup;
import pool.party.feral.clickgui.PresetOwner;
import pool.party.feral.event.KeyEvent;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.helper.LocrawHelper;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorMinecraft;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.combat.KillAura;
import pool.party.feral.module.impl.minigames.BedWars;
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
import pool.party.feral.platform.ornithe.ForgeEvents.WorldEvent;
import pool.party.feral.utility.BedDefenseMovement;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.BuilderPlacer;
import pool.party.feral.utility.CombatTargeting;
import pool.party.feral.utility.ExplosionPredictor;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.SharedBlockHighlightCache;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.WorldEntityScan;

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
        public final int x, y, z;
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

        private boolean matches(Block block) {
            return this.type == BlockType.OTHER ? Block.getId(block) == this.blockId : this.type.blocks.contains(block);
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
        final Placement placement;
        Block material;
        // Packet thread: 0 = unconfirmed, -1 = confirmed, positive = time broken.
        volatile long brokenAt;

        Pending(BlockPos pos, Placement placement) {
            this.pos = pos;
            this.placement = placement;
        }

        boolean isPlaced() {
            return this.placement.matches(mc.world.getBlockState(this.pos).getBlock());
        }

        void update(BlockState state) {
            if (state.getBlock() != Blocks.AIR) this.brokenAt = -1;
            else if (this.brokenAt == -1) this.brokenAt = System.currentTimeMillis();
        }

        int materialSlot() {
            if (this.material == null) return -1; // Unfunded wool; don't spend a stale stack twice.
            int current = mc.player.inventory.selectedSlot;
            return this.usableMaterial(mc.player.inventory.getItem(current))
                    ? current
                    : Utils.findHotbarSlot(this::usableMaterial);
        }

        private boolean usableMaterial(ItemStack stack) {
            return stack != null
                    && stack.size > 0
                    && stack.getItem() instanceof BlockItem
                    && ((BlockItem) stack.getItem()).getBlock() == this.material;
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
    private final SliderSetting autoStart = new SliderSetting("AutoStart", 0, new String[] {"Off"}) {
        @Override
        public void loadProfile(JsonObject data) {
            this.setValue(0);
            super.loadProfile(data);
        }
    };
    private AutoStart opening;
    private long countdownUntil;
    private final ButtonSetting breakSave, tntSaver, toolGaps, exposedBed;
    private final SliderSetting saveFov, saveSmoothing;
    private BedSaver saver;
    private Vec3d spawnBed;
    private int captureBed;
    private boolean saving;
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
    private volatile Map<BlockPos, Pending> watched;
    private int lastBuildKey;
    private World buildWorld;
    private boolean buildKeyWasDown;
    private boolean buildWheelPressed;
    private boolean buildActive;
    private List<Pending> pending;
    private BlockPos[] future = new BlockPos[0];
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
        this.registerSetting(this.autoStart);
        GroupSetting saves = new GroupSetting("Bed Saver");
        this.registerSetting(saves);
        this.registerSetting(this.breakSave = new ButtonSetting(saves, "Break save", false));
        this.registerSetting(this.tntSaver = new ButtonSetting(saves, "TNT Saver", false));
        this.registerSetting(this.saveFov = new SliderSetting(saves, "FOV", "", 180, 30, 360, 1));
        this.registerSetting(this.saveSmoothing = new SliderSetting(saves, "Smoothing", "%", 25, 0, 100, 1));
        this.registerSetting(this.toolGaps = new ButtonSetting(saves, "Tool gaps", true));
        this.registerSetting(this.exposedBed = new ButtonSetting(saves, "Exposed bed", true));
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
        this.refreshAutoStart();
    }

    private void refreshAutoStart() {
        List<String> names = new ArrayList<>();
        names.add("Off");
        for (Preset preset : this.presets) {
            if (preset.placements.stream().allMatch(p -> Supply.of(Block.byId(p.blockId)) != null))
                names.add(preset.name);
        }
        this.autoStart.setOptions(names.toArray(new String[0]));
    }

    public void onGameStart(boolean countdown) {
        if (!countdown && this.isEnabled() && this.saverEnabled()) {
            this.clearSaver();
            this.captureBed = 20;
        }
        if (!this.isEnabled() || this.autoStart.is(0)) return;
        // The game announcement confirms the countdown. Never restart a manually cancelled opening.
        long now = System.currentTimeMillis();
        if (now < this.countdownUntil) {
            if (!countdown && this.opening != null && this.opening.phase == AutoStart.Phase.SPAWN) {
                this.opening.announced = true;
                this.opening.ticks = 0;
            }
            return;
        }
        if (countdown) {
            if (Utils.getBedwarsStatus() != 1) return;
            this.countdownUntil = now + 5000;
        }
        if (this.opening != null
                || this.recording != null
                || this.buildActive
                || !Utils.nullCheck()
                || !Utils.tabbedIn()
                || isMovementKeyDown()
                || Utils.isBindDown(mc.options.forwardKey)
                || Utils.isBindDown(mc.options.backKey)
                || Utils.isBindDown(mc.options.leftKey)
                || Utils.isBindDown(mc.options.rightKey)
                || Utils.isBindDown(mc.options.jumpKey)
                || Utils.isBindDown(mc.options.sprintKey)
                || Utils.isBindDown(mc.options.attackKey)
                || Utils.isBindDown(mc.options.useKey)
                || Utils.isBedwarsPracticeOrReplay()) return;
        String selected = this.autoStart.getSelectedOption();
        for (Preset preset : this.presets) {
            if (!preset.name.equals(selected)) continue;
            this.buildWorld = mc.world;
            this.opening = new AutoStart(preset);
            this.opening.announced = !countdown;
            if (countdown) this.opening.ticks = -20;
            return;
        }
    }

    public static void onRawMouse() {
        BedDefense module = ModuleManager.bedDefense;
        if (module != null
                && module.opening != null
                && (Mouse.getEventDX() != 0
                        || Mouse.getEventDY() != 0
                        || Mouse.getEventDWheel() != 0
                        || Mouse.getEventButtonState())) cancelAutoStart();
    }

    public static void cancelAutoStart() {
        BedDefense module = ModuleManager.bedDefense;
        if (module == null || module.opening == null) return;
        if (module.buildActive) module.resetBuild(false);
        else module.clearOpening();
    }

    private void clearOpening() {
        if (this.opening != null && this.opening.toss != null) this.opening.toss.cancelToss();
        this.opening = null;
        this.movementKeys = 0;
    }

    @Override
    public String getInfo() {
        return this.presetName == null ? "" : this.presetName;
    }

    @Override
    public void onEnable() {
        this.lastBuildKey = this.buildBind.getKey();
        this.buildWorld = mc.world;
        this.buildKeyWasDown = this.isBuildKeyDown(this.lastBuildKey);
        this.buildWheelPressed = false;
        this.resetBuild(this.lastBuildKey == 0 && this.autoStart.is(0));
    }

    @Override
    public void onDisable() {
        this.resetBuild(false, true);
        this.buildWorld = null;
        this.clearSaver();
    }

    @SubscribeEvent
    public void onWorldUnload(WorldEvent.Unload event) {
        this.countdownUntil = 0;
        this.buildWorld = null;
        this.resetBuild(false);
        this.clearSaver();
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
        this.saving = false;
        this.clearOpening();
        this.watched = null;
        this.pending = null;
        Arrays.fill(this.future, null);
        this.presetName = null;
        this.nextSearch = 0L;
        this.bedCells = null;
        this.nextStep = null;
        this.navigator.reset();
        this.waitForClearance = false;
        this.finishing = false;
        this.manualInteraction = false;
    }

    private void stopBuild() {
        if (this.opening == null && this.buildBind.getKey() == 0 && !this.saverEnabled()) {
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
            this.buildWorld = mc.world;
            this.buildKeyWasDown = down;
            this.resetBuild(key == 0 && this.autoStart.is(0));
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

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onPreUpdate(PreUpdateEvent e) {
        // If Bed Wars isn't tracking, only search at spawn, never around a roaming player.
        if (this.captureBed > 0
                && --this.captureBed == 0
                && this.saverEnabled()
                && ModuleManager.bedwars.getOwnBedCenter() == null
                && LocrawHelper.canPlay()) {
            this.spawnBed = BedWars.findOwnBedCenter(new BlockPos(mc.player));
        }
        if (this.opening != null) {
            if (this.buildWorld != mc.world || !this.opening.canContinue()) {
                this.resetBuild(false);
                return;
            }
            if (!this.buildActive) {
                this.movementKeys = this.opening.tick();
                if (this.movementKeys == AutoStart.STOP) this.resetBuild(false);
                else if (this.movementKeys == AutoStart.BUILD) {
                    this.movementKeys = 0;
                    this.buildActive = true;
                }
                return;
            }
        }
        if (!Utils.nullCheck()) return;
        boolean running = this.opening != null || this.finishing || this.updateBuildBind();
        if ((this.saverEnabled() || this.saver != null || this.saving) && this.saveBed()) return;
        if (!this.buildActive) return;
        boolean manual = this.manualInteraction;
        this.manualInteraction = false;
        this.nextStep = null;
        this.movementKeys = 0;
        this.waitForClearance = false;
        if (!running) return;
        this.placer.setSmoothingPercent(this.smoothing.getInput());
        if (this.finishing) {
            if (this.buildWorld == mc.world) this.placer.idle();
            if (!this.placer.isRotating() || this.buildWorld != mc.world) this.stopBuild();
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
        if (this.pending == null) {
            if (!this.startPlan()) return;
        } else {
            this.pending.removeIf(Pending::isPlaced);
        }
        if (this.pending.isEmpty()) {
            this.watched = null;
            Utils.sendMessage("&7[Bed Defense] &7Finished building &b" + this.presetName + " &7at your bed.");
            this.finishing = true;
            this.placer.idle();
            if (!this.placer.isRotating()) this.stopBuild();
            return;
        }
        Pending next = this.pending.get(0);
        if (!mc.world.getBlockState(next.pos).getBlock().canBeReplaced(mc.world, next.pos)) {
            Utils.sendMessage("&7[Bed Defense] &cA defense position got obstructed, stopped.");
            this.stopBuild();
            return;
        }
        int slot = next.materialSlot();
        if (slot < 0) {
            Utils.sendMessage("&7[Bed Defense] &b" + this.presetName + " &7needs &b" + next.placement.materialName()
                    + " &7in the hotbar (" + this.pending.size() + " blocks left). Restock and build again to resume.");
            this.stopBuild();
            return;
        }
        long broken = next.brokenAt;
        if (broken > 0 && System.currentTimeMillis() - broken < BROKEN_RETRY_MS) {
            this.navigator.reset();
            this.placer.pause(next.pos);
            return;
        }
        int delay = (int) this.waitToPlace.getInput();
        BedDefenseMovement motion = new BedDefenseMovement(1 + delay, mc.options.jumpKey.isPressed(), this.bedCells);
        boolean steer = this.canSteer();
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
            placed = this.placer.tick(next.pos, delay, () -> slot, 4.0F, null, () -> {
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
        if (this.saving) {
            this.placer.yieldToManualInput();
            this.saving = false;
            this.manualInteraction = true;
            return;
        }
        if (this.isEnabled()
                && this.buildActive
                && !this.finishing
                && this.pending != null
                && Utils.nullCheck()
                && this.buildWorld == mc.world
                && mc.screen == null
                && this.nearBed()) {
            this.manualInteraction = true;
            this.placer.refreshManualPick();
        }
    }

    private boolean nearBed() {
        return this.bedCells == null
                || distanceSquared(this.bedCells.get(0)) <= 64
                || distanceSquared(this.bedCells.get(1)) <= 64;
    }

    private static double distanceSquared(BlockPos pos) {
        return pos.squaredDistanceToCenter(mc.player.x, mc.player.y, mc.player.z);
    }

    private int plannedKeys(BedDefenseMovement motion) {
        return this.nextStep == null ? 0 : this.navigator.keysFor(motion, this.nextStep);
    }

    private BlockPos[] lookahead() {
        int count = 0, limit = Math.min(3, this.pending.size() - 1);
        while (count < limit && this.pending.get(count).placement.type != BlockType.OTHER) {
            BlockPos pos = this.pending.get(count + 1).pos;
            if (!mc.world.getBlockState(pos).getBlock().canBeReplaced(mc.world, pos)) break;
            count++;
        }
        if (this.future.length != count) this.future = new BlockPos[count];
        for (int i = 0; i < count; i++) this.future[i] = this.pending.get(i + 1).pos;
        return this.future;
    }

    // ---------------------------------------------------------------- bed saver

    private boolean saverEnabled() {
        return this.breakSave.isToggled() || this.tntSaver.isToggled();
    }

    @Override
    public void guiUpdate() {
        this.saveFov.setVisible(this.saverEnabled(), this);
        this.saveSmoothing.setVisible(this.saverEnabled(), this);
        this.toolGaps.setVisible(this.breakSave.isToggled(), this);
        this.exposedBed.setVisible(this.breakSave.isToggled(), this);
    }

    private void clearSaver() {
        this.saver = null;
        this.spawnBed = null;
        this.captureBed = 0;
    }

    // Remember only holes that were between an opponent and our bed when the block broke.
    public void onBlockRemoved(World world, BlockPos pos) {
        if (this.saver == null
                || !this.breakSave.isToggled()
                || world != mc.world
                || !this.saver.inside(pos)
                || this.saver.isBed(pos)
                || mc.player == null
                || mc.options.attackKey.isPressed()
                || mc.interactionManager.isMiningBlock()) return;
        Box hole = BuilderPlacer.blockBox(pos);
        for (PlayerEntity enemy : mc.world.players) {
            Vec3d eyes = this.saver.attackerEyes(enemy);
            if (eyes != null && this.saver.between(hole, eyes)) {
                this.saver.repairs.put(new BlockPos(pos), mc.player.ticks);
                return;
            }
        }
    }

    private boolean saveBed() {
        Vec3d center = ModuleManager.bedwars.getOwnBedCenter();
        if (center != null) this.spawnBed = null;
        else center = this.spawnBed;
        if (!this.saverEnabled()) this.clearSaver();
        else if (center == null || mc.player.squaredDistanceTo(center.x, center.y, center.z) > 100) this.saver = null;
        else if (this.saver == null || !this.saver.cells.contains(center)) {
            BedFrame bed = bedFrame(new BlockPos(center.x, center.y, center.z));
            this.saver = bed == null ? null : new BedSaver(center, bed);
        }

        boolean manual = this.manualInteraction;
        if (!this.buildActive) this.manualInteraction = false;
        if (this.saver == null && !this.saving) return false;
        if (this.opening != null
                || this.finishing
                || this.recording != null
                || !LocrawHelper.canPlay()
                || !Utils.tabbedIn()
                || mc.player.hasItemInUse()
                || mc.player.vehicle != null
                || mc.interactionManager.isMiningBlock()
                || manual
                || mc.options.attackKey.isPressed()
                || mc.options.useKey.isPressed()
                || RotationHelper.get().isActive()
                || Scaffold.ownsPlacement()
                || Feral.lagHandler != null && Feral.lagHandler.isBuffering()) {
            if (this.saving) this.placer.yieldToManualInput();
            this.saving = false;
            return false;
        }
        if (this.saver != null) {
            this.placer.swing = this.swing.isToggled();
            double smoothing = this.saveSmoothing.getInput();
            boolean acted = this.tntSaver.isToggled() && this.saver.stopTnt(smoothing);
            if (!acted && this.breakSave.isToggled()) {
                BlockPos gap = this.saver.target(this.toolGaps.isToggled(), this.exposedBed.isToggled());
                acted = gap != null && this.placer.flick(gap, smoothing, -1);
            }
            if (acted) {
                this.movementKeys = 0;
                this.saving = true;
                return true;
            }
        }
        if (this.saving) {
            this.placer.idle();
            this.saving = this.placer.isRotating();
        }
        return this.saving;
    }

    private final class BedSaver {
        final Vec3d center, foot, head;
        final BedFrame bed;
        final Box cells, bounds;
        final Map<BlockPos, Integer> repairs = new LinkedHashMap<>();
        final Map<Integer, Integer> looking = new HashMap<>();
        WorldEntityScan scan;
        ExplosionPredictor blasts;
        int jumpTick = -16, pouredAt = -10, wateredTnt = -1, towerTnt = -1, extendedTnt = -1;
        BlockPos tower;

        BedSaver(Vec3d center, BedFrame bed) {
            this.center = center;
            this.bed = bed;
            this.foot = bedCenter(bed.foot);
            this.head = bedCenter(bed.head);
            this.cells = BuilderPlacer.blockBox(bed.foot).union(BuilderPlacer.blockBox(bed.head));
            this.bounds = new Box(cells.minX, cells.minY, cells.minZ, cells.maxX, cells.minY + .5625, cells.maxZ);
        }

        boolean inside(BlockPos pos) {
            return pos.getY() >= bounds.minY
                    && pos.getY() <= bounds.minY + 2
                    && pos.getX() >= bounds.minX - 2
                    && pos.getX() < bounds.maxX + 2
                    && pos.getZ() >= bounds.minZ - 2
                    && pos.getZ() < bounds.maxZ + 2;
        }

        private Vec3d bedCenter(BlockPos pos) {
            return new Vec3d(pos.getX() + .5, pos.getY() + .28125, pos.getZ() + .5);
        }

        private boolean between(Box box, Vec3d attacker) {
            return box.clip(attacker, foot) != null || box.clip(attacker, head) != null;
        }

        private boolean open(BlockPos pos, Vec3d attacker, Vec3d bedHit) {
            if (!inside(pos) || !mc.world.isAir(pos)) return false;
            // Only interrupt a path to the bed. Never patch the back or sides of a block-in.
            Box box = BuilderPlacer.blockBox(pos);
            if (bedHit == null ? !between(box, attacker) : box.clip(attacker, bedHit) == null) return false;
            return reachable(pos) && clear(box);
        }

        private boolean reachable(BlockPos pos) {
            Vec3d eyes = mc.player.getEyePosition(1);
            double reach = mc.interactionManager.getReach();
            if (BlockUtils.dist2PointAABB(eyes, pos) > reach * reach) return false;
            double fov = saveFov.getInput();
            if (fov < 360) {
                Vec3d point = new Vec3d(pos.getX() + .5, pos.getY() + .5, pos.getZ() + .5);
                if (!Utils.inFov(eyes, mc.player.getRotationVector(1), point, fov)) return false;
            }
            return true;
        }

        private boolean clear(Box box) {
            if (!mc.world.isUnobstructed(box, null)) return false;
            // A remote player can already occupy the gap before their rendered body catches up.
            for (PlayerEntity player : mc.world.players) {
                if (!player.isAlive() || player.isSpectator()) continue;
                Box body = player.getShape();
                if (body.intersects(box)) return false;
                if (player != mc.player
                        && body.moved(
                                        player.lastKnownX / 32.0 - player.x,
                                        player.lastKnownY / 32.0 - player.y,
                                        player.lastKnownZ / 32.0 - player.z)
                                .intersects(box)) return false;
            }
            return true;
        }

        private boolean threatens(Vec3d blast, BlockPos cell) {
            if (inside(cell)) return true;
            // Outside the defense, only react if a blast ray can actually reach a breakable block in it.
            if (blasts == null) blasts = new ExplosionPredictor();
            ExplosionPredictor.Result result = blasts.predict(blast, 4, ExplosionPredictor.Source.TNT, true, false);
            for (BlockPos pos : result.sure) if (inside(pos)) return true;
            for (BlockPos pos : result.maybe) if (inside(pos)) return true;
            return false;
        }

        // Even a sliver of the TNT's footprint can catch the higher step. Check only that contact plane.
        private BlockPos landingTarget(BlockPos cell, Box shape) {
            Block below = BlockUtils.getBlock(cell.offset(Direction.DOWN));
            if (below == Blocks.BED || below.getMaterial().blocksMovement() && below.isCube()) return cell;
            double best = 0;
            BlockPos target = null;
            double y = shape.minY;
            Box feet = new Box(shape.minX, y - .001, shape.minZ, shape.maxX, y, shape.maxZ);
            for (Box support : mc.world.getBlockCollisions(feet)) {
                if (Math.abs(support.maxY - y) > 1e-6) continue;
                double dx = Math.min(feet.maxX, support.maxX) - Math.max(feet.minX, support.minX);
                double dz = Math.min(feet.maxZ, support.maxZ) - Math.max(feet.minZ, support.minZ);
                if (dx * dz <= best) continue;
                best = dx * dz;
                target = new BlockPos(
                        (support.minX + support.maxX) * .5, cell.getY(), (support.minZ + support.maxZ) * .5);
            }
            return target;
        }

        // Water spills down both sides of an outside corner, leaving the diagonal cell dry.
        // If TNT overlaps too far to slide off, extend one side level with the step for the pour.
        private boolean extendCorner(BlockPos landing, BlockPos cell, double smoothing, int id) {
            int wool = Utils.findHotbarSlot(stack -> stack != null && stack.getItem() == Item.byBlock(Blocks.WOOL));
            if (wool < 0) return false;
            for (int side = 0; side < 2; side++) {
                BlockPos edge = new BlockPos(
                        side == 0 ? cell.getX() : landing.getX(),
                        landing.getY() - 1,
                        side == 0 ? landing.getZ() : cell.getZ());
                BlockPos pour = edge.offset(Direction.UP);
                if (!mc.world.isAir(edge)
                        || !mc.world.isAir(pour)
                        || !reachable(edge)
                        || !reachable(pour)
                        || !clear(BuilderPlacer.blockBox(edge))
                        || !placer.flick(edge, smoothing, wool)) continue;
                if (!mc.world.isAir(edge)) extendedTnt = id;
                return true;
            }
            return false;
        }

        private boolean stopTnt(double smoothing) {
            scan = WorldEntityScan.refresh(scan, mc.world, WorldEntityScan.Kind.PRIMED_TNT.bit());
            List<Entity> candidates =
                    scan == null ? mc.world.entities : scan.candidates(WorldEntityScan.Kind.PRIMED_TNT);
            if (candidates.isEmpty()) {
                blasts = null;
                tower = null;
                return false;
            }
            if (!bed.isValid(mc.world) || mc.player.ticks - pouredAt < 5) return false;
            if (blasts != null) blasts.tick();
            int water = Utils.findHotbarSlot(stack -> stack != null && stack.getItem() == Items.WATER_BUCKET);
            if (water < 0 && !Utils.hotbarContains(BuilderPlacer::isFullBlock)) return false;
            BlockPos target = null, corner = null;
            int fuse = Integer.MAX_VALUE, spread = 0, id = -1;
            boolean bedWars = Utils.sidebarTitleContainsBedWars();
            int lead = 10 + (int) Math.ceil(250 / BuilderPlacer.flickSpeed(smoothing));
            for (Entity entity : candidates) {
                if (!(entity instanceof PrimedTntEntity) || entity.removed) continue;
                PrimedTntEntity tnt = (PrimedTntEntity) entity;
                int remaining = ExplosionPredictor.ticksToBlast(tnt, bedWars);
                // Early water can carry primed TNT out of its own stream before it detonates.
                if (remaining <= 0
                        || remaining >= fuse
                        || tnt.getNetworkId() == wateredTnt
                        || water >= 0 && remaining > lead + 20
                        || tnt.y < bounds.minY - 1
                        || water < 0 && tnt.onGround
                        || Math.abs(tnt.x - center.x) > 10 + Math.abs(tnt.velocityX) * 41
                        || Math.abs(tnt.z - center.z) > 10 + Math.abs(tnt.velocityZ) * 41) continue;
                Box feet = ExplosionPredictor.tntLanding(tnt, remaining);
                if (feet == null || feet.minY < bounds.minY || feet.minY > bounds.minY + 10) continue;
                Vec3d blast = new Vec3d((feet.minX + feet.maxX) * .5, feet.minY, (feet.minZ + feet.maxZ) * .5);
                BlockPos cell = new BlockPos(blast.x, blast.y, blast.z);
                if (BlockUtils.getBlock(cell).getMaterial() == Material.WATER) continue;
                if (!mc.world.isAir(cell)) cell = cell.offset(Direction.UP);
                BlockPos landing = landingTarget(cell, feet);
                if (landing == null) continue;
                int flow = 0;
                boolean extend = false;
                if (water >= 0) {
                    // A straight spill needs one water update. Diagonal drops need a cascade.
                    if (!landing.equals(cell)) {
                        boolean diagonal = landing.getX() != cell.getX() && landing.getZ() != cell.getZ();
                        double overhang = Math.max(
                                Math.abs(blast.x - landing.getX() - .5), Math.abs(blast.z - landing.getZ() - .5));
                        extend = diagonal && overhang < .71 && remaining > 18 && extendedTnt != tnt.getNetworkId();
                        flow = diagonal ? (overhang > .85 ? 20 : 13) : 3;
                    }
                    if (!extend && remaining > lead + flow) continue;
                } else {
                    // A tiny drift after clipping an edge must not start a second, lower column.
                    if (tower != null
                            && towerTnt == tnt.getNetworkId()
                            && landing.getY() <= tower.getY()
                            && !mc.world.isAir(tower)) continue;
                    if (landing.getY() + 1 > tnt.getShape().minY || !clear(BuilderPlacer.blockBox(landing))) continue;
                }
                if (!mc.world.isAir(landing) || !reachable(landing) || !threatens(blast, cell)) continue;
                target = landing;
                corner = extend ? cell : null;
                id = tnt.getNetworkId();
                spread = flow;
                fuse = remaining;
            }
            if (target == null) return false;
            if (corner != null && extendCorner(target, corner, smoothing, id)) return true;
            if (water >= 0 && fuse > 13 + spread) return placer.lineUp(target, smoothing, fuse - 10 - spread) >= 0;
            if (placer.flick(target, smoothing, water)) {
                if (water >= 0 && BlockUtils.getBlock(target).getMaterial() == Material.WATER) {
                    wateredTnt = id;
                    pouredAt = mc.player.ticks;
                } else if (water < 0 && !mc.world.isAir(target)) {
                    towerTnt = id;
                    tower = target;
                }
                return true;
            }
            // A top face above eye level needs a normal jump. Never move a walking player or jump repeatedly.
            double rise = target.getY() - mc.player.getEyePosition(1).y;
            if (rise < -1
                    || rise > 1.15
                    || !mc.player.onGround
                    || isMovementKeyDown()
                    || mc.player.isSneaking()
                    || mc.player.isInWater()
                    || mc.player.abilities.flying
                    || mc.player.ticks - jumpTick < 16
                    || mc.world.isAir(target.offset(Direction.DOWN))) return false;
            if (placer.lineUp(target, smoothing, 0) <= 5) jumpTick = mc.player.ticks;
            return true;
        }

        private boolean isBed(BlockPos pos) {
            return pos.equals(bed.foot) || pos.equals(bed.head);
        }

        private Vec3d attackerEyes(PlayerEntity enemy) {
            if (enemy == mc.player
                    || enemy.squaredDistanceTo(center.x, center.y, center.z) > 64
                    || !enemy.isAlive()
                    || enemy.isSpectator()
                    || enemy.squaredDistanceTo(
                                    enemy.lastKnownX / 32.0, enemy.lastKnownY / 32.0, enemy.lastKnownZ / 32.0)
                            > 2.25) return null;
            Vec3d eyes = enemy.getEyePosition(1);
            return eyes.squaredDistanceTo(RotationUtils.closestPointOnAabb(bounds, eyes)) <= 4.5 * 4.5
                            && eyes.squaredDistanceTo(enemy.getEyePosition(0)) <= 1
                            && CombatTargeting.isTrackablePlayer(enemy)
                    ? eyes
                    : null;
        }

        BlockPos target(boolean tools, boolean exposed) {
            int now = mc.player.ticks;
            if (!looking.isEmpty()) looking.values().removeIf(t -> t != now - 1);
            if (!repairs.isEmpty())
                repairs.entrySet()
                        .removeIf(e -> now < e.getValue() || now - e.getValue() > 20 || !mc.world.isAir(e.getKey()));
            Map<Integer, BlockMiningProgress> mining = mc.worldRenderer.miningProgress;
            if (!exposed && repairs.isEmpty() && (!tools || mining.isEmpty())) return null;
            if (!bed.isValid(mc.world)) return null;
            BlockPos repair = null, cover = null, gap = null;
            for (PlayerEntity enemy : mc.world.players) {
                Vec3d eyes = attackerEyes(enemy);
                if (eyes == null) continue;
                if (repair == null && !repairs.isEmpty()) {
                    for (BlockPos hole : repairs.keySet()) {
                        if (open(hole, eyes, null)) {
                            repair = hole;
                            break;
                        }
                    }
                }
                int id = enemy.getNetworkId();
                BlockMiningProgress crack = mining.isEmpty() ? null : mining.get(id);
                int age = crack == null ? -1 : mc.worldRenderer.ticks - crack.getLastUpdateTick();
                boolean digging = age >= 0 && age <= 5;
                if (!exposed && (repair != null || !tools || !digging)) continue;
                HitResult hit = enemy.rayTrace(4.5, 1);
                if (hit == null || hit.type != HitResult.Type.BLOCK) continue;
                BlockPos pos = hit.getPos();
                if (exposed && isBed(pos)) {
                    // Both halves count, but looks from different players or nonconsecutive ticks don't.
                    Integer last = looking.put(id, now);
                    if (cover != null || repair != null) continue;
                    if ((last == null || last != now - 1) && !(digging && isBed(crack.getPos()))) continue;
                    // A shallow ray can hit the top of a low bed without passing through the block above it.
                    HitResult contact = cells.clip(eyes, hit.facePos);
                    if (contact == null) continue;
                    Vec3d p = contact.facePos;
                    BlockPos next = new BlockPos(
                            p.x + (eyes.x - p.x) * .001, p.y + (eyes.y - p.y) * .001, p.z + (eyes.z - p.z) * .001);
                    if (open(next, eyes, hit.facePos)) cover = next;
                    continue;
                }
                if (gap != null
                        || !tools
                        || !digging
                        || !pos.equals(crack.getPos())
                        || !inside(pos)
                        || isBed(pos)
                        || !between(BuilderPlacer.blockBox(pos), eyes)) continue;
                ItemStack held = enemy.getDisplayItemInHand();
                if (held == null || held.getMiningSpeed(BlockUtils.getBlock(pos)) <= 1) continue;
                BlockPos next = pos.offset(hit.face);
                if (open(next, eyes, null)) gap = next;
            }
            return repair != null ? repair : cover != null ? cover : gap;
        }
    }

    // ---------------------------------------------------------------- bed + plan

    private boolean startPlan() {
        long now = System.currentTimeMillis();
        if (now < this.nextSearch) return false;
        BlockPos bed = this.opening == null ? this.findBed() : this.opening.bed;
        if (bed == null) {
            this.nextSearch = now + 100L;
            return false;
        }
        BedFrame anchor = bedFrame(bed);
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
            this.bedCells = Arrays.asList(anchor.foot, anchor.head);
            this.pending = plan.remaining;
            // Publish once; the packet thread never traverses the changing placement queue.
            Map<BlockPos, Pending> targets = new HashMap<>(this.pending.size() * 4 / 3 + 1);
            for (Pending p : this.pending) targets.put(p.pos, p);
            this.watched = targets;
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
            double d = distanceSquared(pos);
            if (d < bestDistance && mc.world.getBlockState(pos).getBlock() == Blocks.BED) {
                bestDistance = d;
                best = pos;
            }
        }
        return best;
    }

    private static BedFrame bedFrame(BlockPos pos) {
        BlockState state = mc.world.getBlockState(pos);
        if (state.getBlock() != Blocks.BED) return null;
        BedFrame frame = new BedFrame(pos, state);
        return frame.isValid(mc.world) ? frame : null;
    }

    /** Recording and validation always use the physical bed. */
    private static final class BedFrame {
        final BlockPos foot, head;
        final Direction facing;

        BedFrame(BlockPos pos, BlockState state) {
            this.facing = state.get(BedBlock.FACING);
            boolean atFoot = state.get(BedBlock.PART) == BedBlock.Part.FOOT;
            this.foot = atFoot ? pos : pos.offset(this.facing.getOpposite());
            this.head = atFoot ? pos.offset(this.facing) : pos;
        }

        boolean isValid(World world) {
            return this.matches(world.getBlockState(this.foot), BedBlock.Part.FOOT)
                    && this.matches(world.getBlockState(this.head), BedBlock.Part.HEAD);
        }

        private boolean matches(BlockState state, BedBlock.Part part) {
            return state.getBlock() == Blocks.BED
                    && state.get(BedBlock.PART) == part
                    && state.get(BedBlock.FACING) == this.facing;
        }

        boolean reverseForBuild() {
            // Both halves share Y. Only check the match if the recorded head would point away from mid.
            return this.foot.squaredDistanceTo(0, 0, 0) < this.head.squaredDistanceTo(0, 0, 0)
                    && Utils.getBedwarsStatus() == 2
                    && !Utils.isBedwarsPracticeOrReplay();
        }
    }

    private int countMaterials() {
        int count = 0;
        boolean creative = mc.interactionManager.hasCreativeInventory();
        for (int slot = 0; slot < this.materials.length; slot++) {
            ItemStack stack = mc.player.inventory.getItem(slot);
            if (stack == null || stack.size <= 0 || !(stack.getItem() instanceof BlockItem)) continue;
            this.materials[count] = ((BlockItem) stack.getItem()).getBlock();
            this.available[count++] = creative ? RECORD_LIMIT : stack.size;
        }
        return count;
    }

    /** Prefer the first buildable preset; retain an obstructed one for the status message. */
    private BuildPlan selectPlan(BedFrame bed) {
        boolean reverse = bed.reverseForBuild();
        BlockPos origin = reverse ? bed.head : bed.foot;
        Direction forward = reverse ? bed.facing.getOpposite() : bed.facing;
        int fx = forward.getOffsetX(), fz = forward.getOffsetZ();
        BuildPlan obstructed = null;
        List<Pending> positions = new ArrayList<>();
        int materialCount = -1;
        presets:
        for (Preset preset : this.orderedPresets()) {
            if (this.opening == null ? !this.isEnabled(preset) : preset != this.opening.preset) continue;
            if (materialCount < 0) materialCount = this.countMaterials();
            System.arraycopy(this.available, 0, this.remaining, 0, materialCount);
            positions.clear();
            boolean complete = true, core = false;
            for (Placement p : preset.placements) {
                BlockPos pos = origin.add(p.z * fx - p.x * fz, p.y, p.z * fz + p.x * fx);
                Block block = mc.world.getBlockState(pos).getBlock();
                if (p.matches(block)) continue;
                complete = false;
                if (!block.canBeReplaced(mc.world, pos)) {
                    positions.clear();
                    break;
                }
                positions.add(new Pending(pos, p));
                if (p.type != BlockType.WOOL) core = true;
            }
            // Reserve exact block IDs before interchangeable material categories.
            boolean shortWool = false;
            for (int pass = 0; pass < 2; pass++) {
                for (Pending target : positions) {
                    Placement p = target.placement;
                    if ((p.type == BlockType.OTHER) != (pass == 0)) continue;
                    int slot = 0;
                    while (slot < materialCount && (this.remaining[slot] < 1 || !p.matches(this.materials[slot]))) {
                        slot++;
                    }
                    // A shortage in the outer wool must not downgrade an affordable core to pure wool.
                    if (slot == materialCount && core && p.type == BlockType.WOOL && this.opening == null) {
                        shortWool = true;
                        continue;
                    }
                    if (slot == materialCount || shortWool) continue presets;
                    target.material = this.materials[slot];
                    this.remaining[slot]--;
                }
            }
            if (complete || !positions.isEmpty()) return new BuildPlan(preset.name, positions, complete);
            if (obstructed == null) obstructed = new BuildPlan(preset.name, Collections.emptyList(), false);
        }
        return obstructed;
    }

    public int movementKeys() {
        if (this.saving
                && this.saver != null
                && mc.player != null
                && mc.screen == null
                && this.saver.jumpTick == mc.player.ticks) return BedDefenseMovement.JUMP;
        if (this.opening != null && !this.buildActive && !Utils.isLocalPlayerSubUpdate()) this.opening.applyTurn();
        if (this.movementKeys != 0
                && this.isEnabled()
                && (this.buildActive || this.opening != null)
                && this.recording == null
                && !Utils.isLocalPlayerSubUpdate()
                && Utils.nullCheck()
                && this.canSteer()) {
            if (this.buildActive) this.navigator.applied(this.movementKeys, mc.player);
            return this.movementKeys;
        }
        return 0;
    }

    private boolean canSteer() {
        return (this.opening != null || this.optimizeMovement.isToggled())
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

    @SubscribeEvent
    public void onReceivePacket(ReceivePacketEvent e) {
        Map<BlockPos, Pending> targets = this.watched;
        if (targets == null) return;
        if (e.getPacket() instanceof BlockUpdateS2CPacket) {
            BlockUpdateS2CPacket packet = (BlockUpdateS2CPacket) e.getPacket();
            Pending p = targets.get(packet.getPos());
            if (p != null) p.update(packet.getBlockState());
        } else if (e.getPacket() instanceof BlocksUpdateS2CPacket) {
            for (BlocksUpdateS2CPacket.BlockUpdate data : ((BlocksUpdateS2CPacket) e.getPacket()).getUpdates()) {
                Pending p = targets.get(data.getBlockPos());
                if (p != null) p.update(data.getBlockState());
            }
        }
    }

    @SubscribeEvent
    public void onRenderWorld(RenderWorldLastEvent e) {
        if (this.pending == null
                || !this.render.isToggled()
                || !Utils.nullCheck()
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
        boolean selected = preset.name.equals(this.autoStart.getSelectedOption());
        this.refreshAutoStart();
        if (selected && name != null) this.autoStart.setSelectedOption(name);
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
        this.refreshAutoStart();
        markProfileChanged();
        Setting.reloadModuleRows(this);
        return null;
    }

    // ---------------------------------------------------------------- AutoStart
    private enum Supply {
        SWORD(null, 1, 10),
        WOOL(BlockType.WOOL, 16, 4),
        END_STONE(BlockType.END_STONE, 12, 24),
        WOOD(BlockType.WOOD, 16, 4),
        GLASS(BlockType.GLASS, 4, 12),
        CLAY(BlockType.CLAY, 16, 12),
        LADDER(null, 8, 4);

        static final Supply[] ALL = values();
        final BlockType type;
        final int amount, cost;

        Supply(BlockType type, int amount, int cost) {
            this.type = type;
            this.amount = amount;
            this.cost = cost;
        }

        static Supply of(Block block) {
            if (block == Blocks.LADDER) return LADDER;
            for (Supply s : ALL) if (s.type != null && s.type.blocks.contains(block)) return s;
            return null;
        }

        static Supply of(ItemStack stack) {
            if (stack == null || stack.size <= 0) return null;
            Item item = stack.getItem();
            if (item == Items.STONE_SWORD) return SWORD;
            return item instanceof BlockItem ? of(((BlockItem) item).getBlock()) : null;
        }

        boolean matchesPrice(ItemStack icon) {
            NbtCompound display = icon.getNbt("display", false);
            if (display == null) return false;
            NbtList lore = display.getList("Lore", 8);
            String price = "Cost: " + this.cost + (this == WOOD ? " Gold" : " Iron");
            for (int i = 0; i < lore.size(); i++) {
                if (price.equalsIgnoreCase(Utils.stripString(lore.getString(i)).trim())) return true;
            }
            return false;
        }
    }

    private static final class AutoStart {
        static final int STOP = -1, BUILD = -2;
        private static final int TOSS_DELAY_TICKS = 10;

        private enum Phase {
            SPAWN,
            GENERATOR,
            COLLECT,
            SHOP,
            MENU,
            BED,
            DEFEND
        }

        final Preset preset;
        final int[] need = new int[Supply.ALL.length], stock = new int[Supply.ALL.length];
        Phase phase = Phase.SPAWN;
        boolean announced;
        BlockPos bed, spawn;
        Entity keeper;
        Vec3d target, home, side;
        BedDefenseMovement.Route search;
        Deque<BedDefenseMovement.Step> path;
        int ticks, limit = 60, stalled, nextClick, before, stagedSlot = -1;
        double fromX, fromZ, best;
        float turnYaw = Float.NaN, turnPitch, yawSpeed;
        Supply purchase;
        AutoToss toss;
        String tab;

        AutoStart(Preset preset) {
            this.preset = preset;
            this.need[Supply.SWORD.ordinal()] = 1;
            this.need[Supply.WOOL.ordinal()] = 10;
            for (Placement p : preset.placements)
                this.need[Supply.of(Block.byId(p.blockId)).ordinal()]++;
        }

        private static int stop(String reason) {
            Utils.sendMessage("&7[AutoStart] &c" + reason);
            return STOP;
        }

        private int enter(Phase phase, int limit) {
            this.phase = phase;
            this.limit = limit;
            this.ticks = 0;
            this.yawSpeed = 0;
            if (phase != Phase.SHOP && phase != Phase.BED) {
                this.target = null;
                this.search = null;
                this.path = null;
            }
            return phase == Phase.DEFEND ? BUILD : 0;
        }

        boolean canContinue() {
            if (this.toss != null && !this.toss.ownsInventory()) this.toss = null;
            return ++this.ticks <= this.limit
                    && (this.phase == Phase.SPAWN ? Utils.nullCheck() : LocrawHelper.canPlay())
                    && mc.player.vehicle == null
                    && !mc.player.isInWater()
                    && (mc.screen == null
                            ? mc.focused
                            : this.phase == Phase.MENU
                                    || this.toss != null && mc.screen instanceof SurvivalInventoryScreen)
                    && (this.bed == null || mc.world.getBlockState(this.bed).getBlock() == Blocks.BED);
        }

        int tick() {
            switch (this.phase) {
                case SPAWN:
                    if (this.ticks < -10 || !LocrawHelper.canPlay()) return 0;
                    if (this.ticks < 1
                            || !mc.player.onGround
                            || this.ticks % 3 != 1
                            || !this.announced && Utils.getBedwarsStatus() != 2) return this.back();
                    // The sidebar can change before the server moves us out of the waiting room.
                    if (this.spawn == null || this.spawn.squaredDistanceTo(mc.player.x, mc.player.y, mc.player.z) > 16)
                        this.spawn = new BlockPos(mc.player);
                    Vec3d center = BedWars.findOwnBedCenter(this.spawn);
                    if (center == null) return this.back();
                    this.bed = new BlockPos(center.x, center.y, center.z);
                    if (this.funded()) return this.enter(Phase.SHOP, 180);
                    this.enter(Phase.GENERATOR, 160);
                    this.target = generatorFloor(this.spawn);
                // Fall through: move on the first spawn tick, before any ingots appear.
                case GENERATOR:
                    if (this.target == null) {
                        Entity drop = this.ticks % 3 == 0 ? this.nearest(true) : null;
                        if (drop == null) return this.back();
                        this.target = new Vec3d(drop.x, drop.y, drop.z);
                    }
                    return this.travel(.8, 32);
                case COLLECT:
                    if (this.ticks < 6) return 0;
                    if (this.ticks == 6) this.home = new Vec3d(mc.player.x, mc.player.y, mc.player.z);
                    if (this.side == null && this.ticks % 4 == 2 && this.funded()) return this.enter(Phase.SHOP, 180);
                    if (this.path == null && this.findShop()) this.travel(2.55, 4);
                    return this.sidestep();
                case SHOP:
                    if (!this.findShop()) return 0;
                    if (mc.crosshairTarget != null
                            && mc.crosshairTarget.entity == this.keeper
                            && mc.player.squaredDistanceTo(this.keeper) <= 9
                            && mc.player.onGround
                            && ((IAccessorMinecraft) mc).getRightClickDelayTimer() == 0) {
                        this.enter(Phase.MENU, 60);
                        this.target = new Vec3d(this.bed.getX() + .5, this.bed.getY() + .65, this.bed.getZ() + .5);
                        this.keeper = null;
                        ((IAccessorMinecraft) mc).callRightClickMouse();
                        return 0;
                    }
                    return this.travel(2.55, 32);
                case MENU:
                    if (this.ticks >= 5 && this.path == null) this.travel(2.45, 6);
                    return this.shop();
                case BED:
                    // Queue the normal inventory key. Keep the route while vanilla has the inventory open.
                    if (this.ticks == TOSS_DELAY_TICKS
                            && ModuleManager.autoToss != null
                            && ModuleManager.autoToss.tossAfterShop()) this.toss = ModuleManager.autoToss;
                    if (mc.screen != null) {
                        this.limit++;
                        return 0;
                    }
                    return this.travel(2.45, 32);
                default:
                    return STOP;
            }
        }

        private int back() {
            if (this.ticks > 10 || mc.player.collidingHorizontally) return 0;
            double yaw = Math.toRadians(mc.player.yaw);
            return BedDefenseMovement.supported(mc.player.x + Math.sin(yaw) * .8, mc.player.z - Math.cos(yaw) * .8, .6)
                    ? BedDefenseMovement.BACK
                    : 0;
        }

        // One 13 x 13 scan behind spawn. Each bit is a bottom slab half a block below our feet.
        private static Vec3d generatorFloor(BlockPos spawn) {
            Direction back = mc.player.getHorizontalFacing().getOpposite();
            int dx = back.getOffsetX(), dz = back.getOffsetZ();
            int x = spawn.getX(), y = spawn.getY() - 1, z = spawn.getZ();
            BlockPos.Mutable pos = new BlockPos.Mutable();
            int[] rows = new int[13];
            Vec3d best = null;
            double score = Double.MAX_VALUE;
            for (int d = 0; d < rows.length; d++) {
                for (int s = -6; s <= 6; s++) {
                    BlockState state = mc.world.getBlockState(pos.set(x + d * dx - s * dz, y, z + d * dz + s * dx));
                    if (state.getBlock() instanceof SlabBlock
                            && !((SlabBlock) state.getBlock()).isDouble()
                            && state.get(SlabBlock.HALF) == SlabBlock.Half.BOTTOM) rows[d] |= 1 << (s + 6);
                }
                int mask = rows[d];
                for (int first = d - 1; first >= 0 && (mask &= rows[first]) != 0; first--) {
                    int height = d - first + 1;
                    for (int bits = mask; bits != 0; ) {
                        int left = Integer.numberOfTrailingZeros(bits);
                        int width = Integer.numberOfTrailingZeros(~(bits >>> left));
                        bits &= bits + (1 << left);
                        if (width < 2 || width * height < 6) continue;
                        double side = left - 6 + (width - 1) * .5, depth = (d + first) * .5;
                        double rank = first + Math.abs(side) - .1 * width * height;
                        if (rank >= score) continue;
                        score = rank;
                        best = new Vec3d(x + .5 + depth * dx - side * dz, y + .5, z + .5 + depth * dz + side * dx);
                    }
                }
            }
            return best;
        }

        private boolean findShop() {
            if (this.keeper == null || this.keeper.removed) {
                if (this.ticks % 8 != 1) return false;
                this.keeper = this.nearest(false);
                this.path = null;
                this.search = null;
                if (this.keeper == null) return false;
                this.target = new Vec3d(this.keeper.x, this.keeper.y + this.keeper.height * .68, this.keeper.z);
            }
            return true;
        }

        private int travel(double radius, int budget) {
            if (this.path == null) {
                if (this.search == null) this.search = new BedDefenseMovement.Route(this.target, radius);
                this.path = this.search.plan(budget);
                if (this.path == null) return 0;
                this.search = null;
                this.fromX = mc.player.x;
                this.fromZ = mc.player.z;
                this.best = Double.POSITIVE_INFINITY;
                this.stalled = 0;
            }
            if (this.phase == Phase.COLLECT || this.phase == Phase.MENU) return 0;
            if (this.path.isEmpty()) return stop("No safe route.");
            if (this.phase != Phase.GENERATOR) this.look();
            BedDefenseMovement.Step next = this.path.peek();
            double distance = Math.hypot(next.x - mc.player.x, next.z - mc.player.z);
            if (mc.player.onGround && distance < .27 && Math.abs(mc.player.y - next.y) < .6) {
                if (this.path.size() == 1) {
                    if (this.phase == Phase.GENERATOR) return this.enter(Phase.COLLECT, 3600);
                    if (this.phase == Phase.BED && this.ticks >= TOSS_DELAY_TICKS && this.toss == null)
                        return this.enter(Phase.DEFEND, 1800);
                    return 0;
                }
                this.path.remove();
                this.fromX = next.x;
                this.fromZ = next.z;
                next = this.path.peek();
                this.best = Double.POSITIVE_INFINITY;
                this.stalled = 0;
            } else if (distance < this.best - .02) {
                this.best = distance;
                this.stalled = 0;
            } else if (mc.player.onGround && ++this.stalled > 6) {
                this.path = null;
                return 0;
            }
            int keys =
                    next.travelKeys(Float.isNaN(this.turnYaw) ? mc.player.yaw : this.turnYaw, this.fromX, this.fromZ);
            if (keys < 0) this.path = null;
            return Math.max(keys, 0);
        }

        // Briefly cross a block boundary, alternating sides, with the view left alone.
        private int sidestep() {
            int tick = this.ticks % 200;
            if (tick == 0) {
                double yaw = Math.toRadians(mc.player.yaw);
                double dx = Math.cos(yaw), dz = Math.sin(yaw);
                int sign = this.ticks % 400 == 0 ? -1 : 1;
                Box body = mc.player.getShape();
                for (int i = 0; i < 2; i++, sign = -sign) {
                    double x = sign * dx, z = sign * dz;
                    Box lane = body.expanded(x, 0, z);
                    if (!mc.world.getCollisions(mc.player, lane).isEmpty()
                            || !BedDefenseMovement.supported(mc.player.x + x, mc.player.z + z)) continue;
                    this.side = new Vec3d(this.home.x + x, this.home.y, this.home.z + z);
                    break;
                }
            }
            if (this.side == null) return 0;
            if (tick >= 7
                    || Math.floor(mc.player.x) != Math.floor(this.home.x)
                    || Math.floor(mc.player.z) != Math.floor(this.home.z)) this.side = this.home;
            int keys = BedDefenseMovement.steer(this.side.x, this.side.z, mc.player.yaw);
            if (tick >= 18 || this.side == this.home && keys == 0) this.side = null;
            return keys;
        }

        private void look() {
            float[] aim = RotationUtils.getRotationsToPoint(
                    this.target.x, this.target.y, this.target.z, mc.player.yaw, mc.player.pitch, 0);
            float delta = aim[0] - mc.player.yaw;
            this.yawSpeed = Math.min(12, this.yawSpeed + 2);
            this.turnYaw = mc.player.yaw + Math.copySign(Math.min(this.yawSpeed, Math.abs(delta) * .28F), delta);
            this.turnPitch = mc.player.pitch + Math.max(-6, Math.min(6, (aim[1] - mc.player.pitch) * .24F));
        }

        void applyTurn() {
            if (Float.isNaN(this.turnYaw)) return;
            mc.player.yaw = this.turnYaw;
            mc.player.pitch = this.turnPitch;
            this.turnYaw = Float.NaN;
        }

        private Entity nearest(boolean generator) {
            Entity best = null;
            double distance = generator ? 144 : 324;
            for (Entity e : mc.world.entities) {
                if (e.removed || (generator ? !(e instanceof ItemEntity) : !(e instanceof ArmorStandEntity))) continue;
                double d = generator ? this.spawn.squaredDistanceTo(e.x, e.y, e.z) : mc.player.squaredDistanceTo(e);
                if (d >= distance || Math.abs(e.y - mc.player.y) > (generator ? 2 : 5)) continue;
                if (generator) {
                    Item item = ((ItemEntity) e).getItem().getItem();
                    if (item != Items.IRON_INGOT && item != Items.GOLD_INGOT) continue;
                    best = e;
                } else {
                    String name = Utils.stripString(e.getCustomName()).trim();
                    if (!name.equalsIgnoreCase("ITEM SHOP")
                            && !name.equalsIgnoreCase("SHOP KEEPER")
                            && !name.equalsIgnoreCase("SHOPKEEPER")) continue;
                    Entity npc = below(e);
                    if (npc == null) continue;
                    best = npc;
                }
                distance = d;
            }
            return best;
        }

        private static Entity below(Entity label) {
            Entity best = null;
            double nearest = .64;
            for (Entity e : mc.world.entities) {
                if (e == mc.player || e.removed || e.y > label.y + .5 || label.y - e.y > 4) continue;
                double dx = e.x - label.x, dz = e.z - label.z, d = dx * dx + dz * dz;
                if (d >= nearest) continue;
                if (!(e instanceof VillagerEntity)
                        && (!(e instanceof PlayerEntity) || Utils.isInTabList((PlayerEntity) e))) continue;
                nearest = d;
                best = e;
            }
            return best;
        }

        private int batches(Supply s) {
            int missing = this.need[s.ordinal()] - this.stock[s.ordinal()];
            return missing <= 0 ? 0 : (missing + s.amount - 1) / s.amount;
        }

        private boolean funded() {
            Arrays.fill(this.stock, 0);
            int iron = 0, gold = 0;
            for (int i = 0; i < 36; i++) {
                ItemStack stack = mc.player.inventory.getItem(i);
                if (stack == null || stack.size <= 0) continue;
                if (stack.getItem() == Items.IRON_INGOT) iron += stack.size;
                else if (stack.getItem() == Items.GOLD_INGOT) gold += stack.size;
                else {
                    Supply s = Supply.of(stack);
                    if (s != null) this.stock[s.ordinal()] += stack.size;
                }
            }
            for (Supply s : Supply.ALL) if (s != Supply.WOOD) iron -= this.batches(s) * s.cost;
            return iron >= 0 && this.batches(Supply.WOOD) * Supply.WOOD.cost <= gold;
        }

        private int shop() {
            if (this.ticks < this.nextClick) return 0;
            if (mc.screen == null) return this.nextClick == 0 || this.tab != null ? 0 : STOP;
            if (!(mc.screen instanceof ChestScreen)
                    || !(mc.player.menu instanceof ChestMenu)
                    || ((ChestScreen) mc.screen).menu != mc.player.menu) return STOP;
            ChestMenu menu = (ChestMenu) mc.player.menu;
            String title = Utils.stripString(menu.getChest().getDisplayName().getString())
                    .trim();
            if (!title.equals("Quick Buy") && !title.equals("Blocks") && !title.equals("Melee")) return STOP;
            if ((this.tab != null && !this.tab.equals(title)) || mc.player.inventory.getCursorItem() != null) return 0;
            if (this.stagedSlot >= 0 && mc.player.inventory.getItem(this.stagedSlot) == null) return 0;
            this.tab = null;
            boolean funded = this.funded();
            if (this.purchase != null && this.stock[this.purchase.ordinal()] <= this.before) return 0;
            this.purchase = null;
            if (!funded) return stop("Insufficient resources.");
            int size = menu.getChest().getSize();
            for (Supply s : Supply.ALL) {
                if (this.batches(s) == 0) continue;
                for (int i = 9; i < size; i++) {
                    ItemStack icon = menu.getChest().getItem(i);
                    if (Supply.of(icon) != s) continue;
                    if (!s.matchesPrice(icon)) return stop("Unrecognized shop price.");
                    this.purchase = s;
                    this.before = this.stock[s.ordinal()];
                    return this.click(menu, i, 0, 0);
                }
                String category = s == Supply.SWORD ? "Melee" : "Blocks";
                if (title.equals(category)) return 0;
                for (int i = 0; i < Math.min(9, size); i++) {
                    ItemStack icon = menu.getChest().getItem(i);
                    if (icon == null
                            || !category.equals(
                                    Utils.stripString(icon.getHoverName()).trim())) continue;
                    this.tab = category;
                    return this.click(menu, i, 0, 0);
                }
                return 0;
            }
            // Move only the building stacks missing from the hotbar.
            Arrays.fill(this.stock, 0);
            for (int i = 0; i < 36; i++) {
                ItemStack stack = mc.player.inventory.getItem(i);
                Supply s = Supply.of(stack);
                if (s == null || s == Supply.SWORD) continue;
                if (i < 9) this.stock[s.ordinal()] += stack.size;
                else if (this.stock[s.ordinal()] < this.need[s.ordinal()] - (s == Supply.WOOL ? 10 : 0)) {
                    this.stagedSlot = Utils.findHotbarSlot(item -> item == null);
                    if (this.stagedSlot < 0) return stop("No free hotbar slot.");
                    return this.click(menu, size + i - 9, this.stagedSlot, 2);
                }
            }
            mc.player.closeMenu();
            return this.enter(Phase.BED, 200);
        }

        private int click(ChestMenu menu, int slot, int button, int mode) {
            this.nextClick = this.ticks + 4;
            this.limit = Math.min(400, this.ticks + 60);
            mc.interactionManager.clickSlot(menu.networkId, slot, button, mode, mc.player);
            return 0;
        }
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
        if (this.isEnabled() && this.buildBind.getKey() == 0 && this.autoStart.is(0)) this.resetBuild(true);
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
        int dx = pos.getX() - a.foot.getX();
        int dy = pos.getY() - a.foot.getY();
        int dz = pos.getZ() - a.foot.getZ();
        int fx = a.facing.getOffsetX(), fz = a.facing.getOffsetZ();
        int x = -dx * fz + dz * fx;
        int z = dx * fx + dz * fz;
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
        current.placements.put(pos, Placement.of(x, dy, z, block));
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
            return bed != null && (this.anchor = bedFrame(bed)) != null;
        }

        @SubscribeEvent
        public void onWorldUnload(WorldEvent.Unload event) {
            if (event.world == this.world) cancelRecording();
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
                    || (distanceSquared(this.anchor.foot) > 400 && distanceSquared(this.anchor.head) > 400)) {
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
        if (this.pending == null
                || e.phase != Phase.END
                || !this.statusHud.isToggled()
                || this.buildWorld != mc.world) {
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
