package pool.party.feral.module.impl.render;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map.Entry;
import java.util.Set;
import net.minecraft.block.material.MapColor;
import net.minecraft.block.state.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.BlockListSetting;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.SharedBlockHighlightCache;
import pool.party.feral.utility.Utils;

public class BlockESP extends Module {
    private final BlockListSetting blockList;
    private final ButtonSetting outline;
    private final ButtonSetting shade;
    private final SliderSetting range;
    private final SliderSetting maxRenders;
    private final SliderSetting scanSpeed;
    private final List<String> indexedBlocks = new ArrayList<>();

    public BlockESP() {
        super("BlockESP", Module.category.render);
        this.registerSetting(this.blockList = new BlockListSetting("Blocks"));
        this.registerSetting(this.outline = new ButtonSetting("Outline", true));
        this.registerSetting(this.shade = new ButtonSetting("Shade", false));
        this.registerSetting(this.range = new SliderSetting("Range", 64.0, 8.0, 256.0, 8.0));
        this.registerSetting(this.maxRenders = new SliderSetting("Max renders", 2048.0, 128.0, 8192.0, 128.0));
        this.registerSetting(this.scanSpeed = new SliderSetting("Scan speed", 8.0, 1.0, 32.0, 1.0));
    }

    @Override
    public void onEnable() {
        SharedBlockHighlightCache cache = SharedBlockHighlightCache.get();
        cache.attachBlockList(this.blockList);
        this.indexedBlocks.clear();
        this.indexedBlocks.addAll(this.blockList.getBlocks());
        if (!this.blockList.getBlocks().isEmpty()) {
            cache.enqueueLoadedChunks();
        }
    }

    @Override
    public void onDisable() {
        SharedBlockHighlightCache.get().detachBlockList();
    }

    @Override
    public void onUpdate() {
        List<String> blocks = this.blockList.getBlocks();
        if (Utils.nullCheck() && !this.indexedBlocks.equals(blocks)) {
            this.indexedBlocks.clear();
            this.indexedBlocks.addAll(blocks);
            SharedBlockHighlightCache.get().onBlockListSettingsChanged();
        }
    }

    public int getScanSpeedBudget() {
        return this.isEnabled() && !this.blockList.getBlocks().isEmpty() ? (int) this.scanSpeed.getInput() : 0;
    }

    @Override
    public String getInfo() {
        int total = SharedBlockHighlightCache.get().totalBlockList();
        return total > 0 ? String.valueOf(total) : "";
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderWorld(ForgeEvents.RenderWorldLastEvent ev) {
        SharedBlockHighlightCache cache = SharedBlockHighlightCache.get();
        if (cache.anyConsumerActive() && Utils.nullCheck()) {
            double rangeSq = this.range.getInput() * this.range.getInput();
            double px = mc.player.x;
            double py = mc.player.y;
            double pz = mc.player.z;
            boolean doOutline = this.outline.isToggled();
            boolean doShade = this.shade.isToggled();
            int max = (int) this.maxRenders.getInput();
            int rendered = 0;
            BlockPos.Mutable neighbor = new BlockPos.Mutable();

            for (Entry<Long, Set<BlockPos>> entry : cache.entriesBlockList()) {
                if (rendered >= max) {
                    break;
                }

                long chunkKey = entry.getKey();
                double minX = ((int) (chunkKey >> 32) << 4) + 0.5;
                double minZ = ((int) chunkKey << 4) + 0.5;
                double chunkDx = Math.max(0.0, Math.max(minX - px, px - (minX + 15.0)));
                double chunkDz = Math.max(0.0, Math.max(minZ - pz, pz - (minZ + 15.0)));
                if (chunkDx * chunkDx + chunkDz * chunkDz > rangeSq) continue;

                for (BlockPos pos : SharedBlockHighlightCache.renderPositions(entry.getValue())) {
                    if (rendered >= max) {
                        break;
                    }

                    double dx = pos.getX() + 0.5 - px;
                    double dy = pos.getY() + 0.5 - py;
                    double dz = pos.getZ() + 0.5 - pz;
                    if (!(dx * dx + dy * dy + dz * dz > rangeSq)) {
                        EnumSet<Direction> visibleFaces = null;
                        for (Direction f : Direction.ALL) {
                            neighbor.set(
                                    pos.getX() + f.getOffsetX(),
                                    pos.getY() + f.getOffsetY(),
                                    pos.getZ() + f.getOffsetZ());
                            if (!cache.containsBlockList(neighbor)) {
                                if (visibleFaces == null) visibleFaces = EnumSet.noneOf(Direction.class);
                                visibleFaces.add(f);
                            }
                        }
                        if (visibleFaces != null) {
                            Box box = BlockUtils.getBlockSelectionBox(pos);
                            if (box == null || RenderUtils.isInViewFrustum(box)) {
                                BlockState state = mc.world.getBlockState(pos);
                                MapColor mapColor = state.getBlock().getMapColor(state);
                                int rgb = mapColor != null ? 0xFF000000 | mapColor.color : -65536;
                                RenderUtils.renderBlockShape(pos, state, rgb, doOutline, doShade, visibleFaces);
                                rendered++;
                            }
                        }
                    }
                }
            }
        }
    }
}
