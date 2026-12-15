package pool.party.feral.module.impl.player;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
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
import java.util.Map;
import java.util.Set;
import net.minecraft.block.Blocks;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerUseC2SPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.lwjgl.input.Keyboard;
import pool.party.feral.Feral;
import pool.party.feral.FeralFiles;
import pool.party.feral.clickgui.PresetOwner;
import pool.party.feral.event.KeyEvent;
import pool.party.feral.event.SendPacketEvent;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.player.BedDefense.Placement;
import pool.party.feral.module.impl.player.BedDefense.Preset;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents.MinecraftForge;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.ClientTickEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.Phase;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.RenderTickEvent;
import pool.party.feral.utility.SharedBlockHighlightCache;
import pool.party.feral.utility.Utils;

/** Water Helper's own layouts: the recorder, feral/waterhelper.json and the list in the preset window. */
final class WaterLayouts implements PresetOwner {
    private static final Minecraft mc = Minecraft.getInstance();
    private static final int LIMIT = 64, STEP_LIMIT = 256, RANGE = 16;
    /** Height of the lowest block in the preview. The real one depends on the map. */
    private static final int PREVIEW_HEIGHT = 4;

    private static final int PREVIEW_ARM = 7, PREVIEW_SIZE = 2;

    private final WaterHelper helper;
    private final ButtonSetting auto;
    private final SliderSetting selected;
    private final List<WaterLayout> custom = new ArrayList<>();
    /** Entries that couldn't be read. They stay in the file. */
    private final List<JsonElement> unreadable = new ArrayList<>();

    private boolean broken;
    private List<Preset> presets;
    private Recording recording;

    WaterLayouts(WaterHelper helper, ButtonSetting auto, SliderSetting selected) {
        this.helper = helper;
        this.auto = auto;
        this.selected = selected;
        this.load();
        this.update();
    }

    WaterLayout find(String name) {
        for (WaterLayout layout : this.custom) if (layout.name.equals(name)) return layout;
        return null;
    }

    /** After a change in the list: the slider keeps its choice when that still exists. */
    private void update() {
        List<String> names = new ArrayList<>(Arrays.asList(WaterHelper.BUILT_IN));
        for (WaterLayout layout : this.custom) names.add(layout.name);
        this.selected.setOptions(names.toArray(new String[0]));
        this.presets = null;
    }

    private void select(String name) {
        this.selected.setSelectedOption(name);
        this.auto.setEnabled(false);
        this.changed();
    }

    private void changed() {
        this.helper.guiUpdate();
        if (Feral.currentProfile != null) Feral.currentProfile.getModule().saved = false;
    }

    // ---------------------------------------------------------------- file

    private static Path file() {
        return FeralFiles.DIR.toPath().resolve("waterhelper.json");
    }

    private void load() {
        if (Files.notExists(file())) return;
        try (Reader reader = Files.newBufferedReader(file(), StandardCharsets.UTF_8)) {
            for (JsonElement element : new JsonParser().parse(reader).getAsJsonArray()) {
                try {
                    WaterLayout layout = WaterLayout.fromJson(element);
                    if (this.nameError(layout.name, null) != null) throw new IllegalArgumentException("bad name");
                    this.custom.add(layout);
                } catch (RuntimeException ex) {
                    System.out.println("[Water Helper] skipping an invalid layout: " + ex);
                    this.unreadable.add(element);
                }
            }
        } catch (IOException | RuntimeException ex) {
            System.out.println("[Water Helper] could not load " + file() + ": " + ex);
            this.broken = true;
        }
    }

    /** @return an error for the player, or null. The list only changes when it's on disk too. */
    private String save(List<WaterLayout> layouts) {
        if (this.broken) return "waterhelper.json can't be read, fix or remove it.";
        JsonArray array = new JsonArray();
        for (WaterLayout layout : layouts) array.add(layout.toJson());
        for (JsonElement element : this.unreadable) array.add(element);
        try {
            Files.createDirectories(file().getParent());
            Path temporary = Files.createTempFile(file().getParent(), "waterhelper-", ".tmp");
            try {
                try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                    new GsonBuilder().create().toJson(array, writer);
                }
                Files.move(temporary, file(), StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException ex) {
            System.out.println("[Water Helper] could not save layouts: " + ex);
            return "Could not write the layout file.";
        }
        this.custom.clear();
        this.custom.addAll(layouts);
        this.update();
        return null;
    }

    private String nameError(String name, WaterLayout except) {
        if (name.isEmpty() || name.length() > 32 || name.indexOf('§') >= 0)
            return "Enter a name of 1 to 32 characters.";
        boolean used = false;
        for (String other : WaterHelper.BUILT_IN) used |= other.equalsIgnoreCase(name);
        for (WaterLayout other : this.custom) used |= other != except && other.name.equalsIgnoreCase(name);
        return used ? NAME_USED : null;
    }

    // ---------------------------------------------------------------- preset window

    @Override
    public String title() {
        return "Water Helper";
    }

    @Override
    public String listTitle() {
        return this.auto.isToggled() ? "Layouts (auto)" : "Layouts";
    }

    @Override
    public String recordHint() {
        return "Go up, then press Ctrl+R";
    }

    @Override
    public boolean canReorder() {
        return false;
    }

    @Override
    public void movePreset(Preset preset, int to) {}

    @Override
    public boolean isEnabled(Preset preset) {
        return !this.auto.isToggled() && preset.name.equals(this.selected.getSelectedOption());
    }

    /** Only one at a time; turning it off again leaves the choice to Auto layout. */
    @Override
    public void togglePreset(Preset preset) {
        if (!this.isEnabled(preset)) {
            this.select(preset.name);
            return;
        }
        this.auto.setEnabled(true);
        this.changed();
    }

    @Override
    public List<Preset> orderedPresets() {
        if (this.presets != null) return this.presets;
        List<Preset> list = new ArrayList<>();
        for (int i = 0; i < WaterHelper.BUILT_IN.length; i++) {
            int length = i == 0 ? 0 : PREVIEW_ARM;
            WaterHelper.Plan plan =
                    WaterHelper.shape(new BlockPos(-length, 100, 0), 0, BlockPos.ORIGIN, length, PREVIEW_SIZE, i == 2);
            Map<BlockPos, Boolean> blocks = new LinkedHashMap<>();
            for (BlockPos pos : plan.platform) blocks.put(pos, false);
            List<BlockPos> line = new ArrayList<>(plan.line);
            line.addAll(plan.dry);
            line.sort((a, b) -> a.getY() != b.getY() ? a.getY() - b.getY() : b.getX() - a.getX());
            for (BlockPos pos : line) blocks.put(pos, false);
            blocks.put(plan.source, true);
            list.add(preview(WaterHelper.BUILT_IN[i], blocks, false));
        }
        for (WaterLayout layout : this.custom) {
            Map<BlockPos, Boolean> blocks = new LinkedHashMap<>();
            for (WaterLayout.Cell cell : layout.cells) {
                if (cell.kind != WaterBuilder.BREAK) blocks.put(cell.pos(), cell.kind == WaterBuilder.WATER);
            }
            list.add(preview(layout.name, blocks, true));
        }
        return this.presets = Collections.unmodifiableList(list);
    }

    private static Preset preview(String name, Map<BlockPos, Boolean> blocks, boolean custom) {
        int lowest = blocks.keySet().stream().mapToInt(BlockPos::getY).min().orElse(0);
        List<Placement> placements = new ArrayList<>();
        blocks.forEach((pos, water) -> placements.add(Placement.of(
                pos.getX(), pos.getY() - lowest + PREVIEW_HEIGHT, pos.getZ(), water ? Blocks.WATER : Blocks.WOOL)));
        return new Preset(name, placements, custom);
    }

    @Override
    public String editCustomPreset(Preset preset, String requestedName) {
        WaterLayout old = this.find(preset.name);
        if (old == null) return "Only custom layouts can be edited.";
        List<WaterLayout> next = new ArrayList<>(this.custom);
        boolean active = old.name.equals(this.selected.getSelectedOption());
        if (requestedName == null) {
            next.remove(old);
        } else {
            String error = this.nameError(requestedName.trim(), old);
            if (error != null) return error;
            next.set(next.indexOf(old), new WaterLayout(requestedName.trim(), old.cells));
        }
        String error = this.save(next);
        if (error != null) return error;
        if (active && requestedName != null) this.selected.setSelectedOption(requestedName.trim());
        this.changed();
        return null;
    }

    @Override
    public String duplicatePreset(Preset preset, String requestedName) {
        WaterLayout old = this.find(preset.name);
        if (old == null) return "Only custom layouts can be duplicated.";
        return this.add(requestedName.trim(), old.cells);
    }

    private String add(String name, List<WaterLayout.Cell> cells) {
        String error = this.nameError(name, null);
        if (error != null) return error;
        if (this.custom.size() >= LIMIT) return "The layout limit has been reached.";
        List<WaterLayout> next = new ArrayList<>(this.custom);
        try {
            next.add(new WaterLayout(name, cells));
        } catch (IllegalArgumentException ex) {
            return ex.getMessage();
        }
        error = this.save(next);
        if (error == null) this.changed();
        return error;
    }

    // ---------------------------------------------------------------- recorder

    @Override
    public boolean isRecording() {
        return this.recording != null;
    }

    @Override
    public String beginRecording(String requestedName) {
        String name = requestedName.trim();
        if (this.recording != null || ModuleManager.bedDefense != null && ModuleManager.bedDefense.isRecording())
            return "Save or cancel the current recording first.";
        String error = this.nameError(name, null);
        if (error != null) return error;
        if (this.broken) return "waterhelper.json can't be read, fix or remove it.";
        if (this.custom.size() >= LIMIT) return "The layout limit has been reached.";
        if (!Utils.nullCheck()) return "Join a world before recording.";
        this.recording = new Recording(name, mc.world);
        MinecraftForge.EVENT_BUS.register(this.recording);
        message("Go up to where you want to build, over a bed, and press Ctrl+R to start.");
        return null;
    }

    @Override
    public void cancelRecording() {
        if (this.recording == null) return;
        MinecraftForge.EVENT_BUS.unregister(this.recording);
        this.recording = null;
    }

    void recordPlacedBlock(PlayerEntity player, BlockPos pos) {
        if (this.recording != null && player == mc.player) this.recording.placed(pos);
    }

    private static void message(String text) {
        if (mc.player != null) Utils.sendMessage("&9Water Helper: &7" + text);
    }

    private static boolean isSource(BlockPos pos) {
        return SharedBlockHighlightCache.isWaterSource(mc.world.getBlockState(pos));
    }

    private static final class Action {
        final int kind;
        final BlockPos pos;
        /** Water above it at that moment. */
        final boolean wet;
        /** Water above it at any time. */
        boolean wetLater;

        int missing;

        Action(int kind, BlockPos pos) {
            this.kind = kind;
            this.pos = pos;
            this.wet = this.wetLater = WaterHelper.isWater(pos.add(0, 1, 0));
        }
    }

    private final class Recording {
        private final String name;
        private final World world;
        private final List<Action> actions = new ArrayList<>();
        /** Blocks and water you placed that are still there. */
        private final Map<BlockPos, Action> standing = new LinkedHashMap<>();
        /** Water that was there before you used the bucket. */
        private final Set<BlockPos> otherWater = new HashSet<>();

        private int bucketTicks;
        /** What the last bucket became. */
        private Action poured;

        private BlockPos[] bed;

        Recording(String name, World world) {
            this.name = name;
            this.world = world;
        }

        private void placed(BlockPos pos) {
            if (this.bed == null || this.standing.containsKey(pos) || !WaterHelper.solid(pos)) return;
            this.add(new Action(WaterBuilder.PLACE, new BlockPos(pos.getX(), pos.getY(), pos.getZ())));
        }

        private void add(Action action) {
            BlockPos foot = this.bed[0];
            int dy = action.pos.getY() - foot.getY();
            if (Math.abs(action.pos.getX() - foot.getX()) > RANGE
                    || Math.abs(action.pos.getZ() - foot.getZ()) > RANGE
                    || dy < 1) {
                message("That's too far from the bed to record.");
            } else if (this.actions.size() >= STEP_LIMIT) {
                message("This layout has reached the limit of " + STEP_LIMIT + " steps.");
            } else {
                this.actions.add(action);
                if (action.kind != WaterBuilder.BREAK) this.standing.put(action.pos, action);
            }
        }

        @SubscribeEvent
        public void onSendPacket(SendPacketEvent event) {
            if (this.bed == null || !(event.getPacket() instanceof PlayerUseC2SPacket) || !Utils.nullCheck()) return;
            PlayerUseC2SPacket packet = (PlayerUseC2SPacket) event.getPacket();
            if (packet.getItemInHand() == null || packet.getItemInHand().getItem() != Items.WATER_BUCKET) return;
            this.otherWater.clear();
            for (BlockPos pos : around()) if (isSource(pos)) this.otherWater.add(pos);
            this.bucketTicks = 40;
            this.poured = null;
        }

        private List<BlockPos> around() {
            BlockPos center = new BlockPos(mc.player);
            List<BlockPos> result = new ArrayList<>();
            for (int dx = -6; dx <= 6; dx++)
                for (int dy = -6; dy <= 7; dy++) for (int dz = -6; dz <= 6; dz++) result.add(center.add(dx, dy, dz));
            return result;
        }

        @SubscribeEvent
        public void onTick(ClientTickEvent event) {
            if (event.phase != Phase.END) return;
            if (mc.world != this.world || mc.player == null || !mc.player.isAlive()) {
                cancelRecording();
                message("Recording stopped.");
                return;
            }
            if (this.bed == null) return;
            if (mc.world.getBlockState(this.bed[0]).getBlock() != Blocks.BED
                    || Math.abs(this.bed[0].getX() - mc.player.x) > 40
                    || Math.abs(this.bed[0].getZ() - mc.player.z) > 40) {
                cancelRecording();
                message("Recording stopped: the bed is gone or too far away.");
                return;
            }
            for (Action action : new ArrayList<>(this.standing.values())) {
                BlockPos pos = action.pos;
                if (action.kind == WaterBuilder.WATER) {
                    // Picked up again: it never happened.
                    action.missing = isSource(pos) ? 0 : action.missing + 1;
                    if (action.missing < 5) continue;
                    this.standing.remove(pos);
                    this.actions.remove(action);
                } else if (!WaterHelper.solid(pos)) {
                    this.standing.remove(pos);
                    Action broken = new Action(WaterBuilder.BREAK, pos);
                    this.add(broken);
                } else if (WaterHelper.isWater(pos.add(0, 1, 0))) {
                    action.wetLater = true;
                }
            }
            if (this.bucketTicks <= 0) return;
            this.bucketTicks--;
            if (this.poured != null && isSource(this.poured.pos)) return;
            // The server can put it somewhere else than it looked like at first.
            if (this.poured != null && this.standing.remove(this.poured.pos, this.poured))
                this.actions.remove(this.poured);
            this.poured = null;
            for (BlockPos pos : this.around()) {
                if (!isSource(pos) || this.otherWater.contains(pos) || this.standing.containsKey(pos)) continue;
                this.add(new Action(WaterBuilder.WATER, pos));
                this.poured = this.standing.get(pos);
                break;
            }
        }

        @SubscribeEvent
        public void onKey(KeyEvent event) {
            if (event.inGui
                    || !event.state
                    || event.keyCode != Keyboard.KEY_R
                    || Keyboard.isRepeatEvent()
                    || !Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) && !Keyboard.isKeyDown(Keyboard.KEY_RCONTROL)) return;
            if (this.bed != null) {
                this.save();
                return;
            }
            this.bed = WaterLayouts.this.helper.findBed(true);
            message(
                    this.bed == null
                            ? "No bed below you. Go over one and press Ctrl+R again."
                            : "Recording: place your blocks, then the water, break what has to go again and press Ctrl+R.");
        }

        private void save() {
            String error = WaterLayouts.this.add(this.name, this.cells());
            if (error != null) {
                message(error + " Still recording.");
                return;
            }
            cancelRecording();
            select(this.name);
            message("Saved " + this.name + ", and it's your layout now.");
        }

        private List<WaterLayout.Cell> cells() {
            int water = 0;
            while (water < this.actions.size() && this.actions.get(water).kind != WaterBuilder.WATER) water++;
            // Blocks that were gone again before the water don't count, nor do ones that never did anything after it.
            Map<BlockPos, Action> before = new LinkedHashMap<>(), gone = new LinkedHashMap<>();
            List<Action> after = new ArrayList<>();
            for (int i = 0; i < this.actions.size(); i++) {
                Action action = this.actions.get(i);
                if (i == water) continue;
                if (i < water) {
                    if (action.kind == WaterBuilder.PLACE) {
                        before.put(action.pos, action);
                        gone.remove(action.pos);
                    } else if (before.containsKey(action.pos)) {
                        gone.put(action.pos, before.remove(action.pos));
                    }
                    continue;
                }
                int last = after.size() - 1;
                while (last >= 0 && !after.get(last).pos.equals(action.pos)) last--;
                if (action.kind == WaterBuilder.BREAK && last >= 0) {
                    Action placed = after.get(last);
                    if (placed.kind == WaterBuilder.PLACE && !placed.wetLater && !action.wet) {
                        after.remove(last);
                        continue;
                    }
                }
                after.add(action);
            }
            // Unless the rest can't be placed without them: those go up and down again before the water.
            Set<BlockPos> all = new LinkedHashSet<>(before.keySet());
            all.addAll(gone.keySet());
            for (BlockPos pos : new ArrayList<>(gone.keySet())) {
                all.remove(pos);
                if (WaterLayout.connected(all)) gone.remove(pos);
                else all.add(pos);
            }
            List<WaterLayout.Cell> cells = new ArrayList<>();
            for (Action action : gone.values()) cells.add(this.cell(action, false));
            for (Action action : before.values()) cells.add(this.cell(action, action.wetLater));
            for (Action action : gone.values()) {
                WaterLayout.Cell cell = this.cell(action, false);
                cells.add(new WaterLayout.Cell(WaterBuilder.BREAK, cell.x, cell.y, cell.z, false));
            }
            if (water < this.actions.size()) cells.add(this.cell(this.actions.get(water), false));
            for (Action action : after) cells.add(this.cell(action, action.kind != WaterBuilder.WATER && action.wet));
            return cells;
        }

        private WaterLayout.Cell cell(Action action, boolean wet) {
            BlockPos foot = this.bed[0], head = this.bed[1];
            int fx = head.getX() - foot.getX(), fz = head.getZ() - foot.getZ();
            int dx = action.pos.getX() - foot.getX(), dz = action.pos.getZ() - foot.getZ();
            return new WaterLayout.Cell(
                    action.kind, dz * fx - dx * fz, action.pos.getY() - foot.getY(), dx * fx + dz * fz, wet);
        }

        @SubscribeEvent
        public void onRenderTick(RenderTickEvent event) {
            if (event.phase != Phase.END || this.world != mc.world) return;
            int blocks = 0;
            boolean water = false;
            for (Action action : this.standing.values()) {
                if (action.kind == WaterBuilder.WATER) water = true;
                else blocks++;
            }
            BedDefense.drawStatus(
                    this.bed == null
                            ? "Recording " + this.name + " - go up and press Ctrl+R to start"
                            : "Recording " + this.name + " - " + blocks + " blocks, "
                                    + (water ? "water placed" : "no water yet") + " | Ctrl+R to save",
                    0xFFFFBB55);
        }
    }
}
