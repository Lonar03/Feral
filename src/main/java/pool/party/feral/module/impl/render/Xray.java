package pool.party.feral.module.impl.render;

import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.BlockPos.Mutable;
import net.minecraft.world.World;
import net.minecraft.world.chunk.WorldChunkSection;
import net.minecraft.world.gen.WorldGeneratorType;
import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.Utils;

public class Xray extends Module {
    private SliderSetting range;
    private SliderSetting rate;
    private ButtonSetting iron;
    private ButtonSetting gold;
    private ButtonSetting diamond;
    private ButtonSetting emerald;
    private ButtonSetting lapis;
    private ButtonSetting redstone;
    private ButtonSetting coal;
    private ButtonSetting spawner;
    private ButtonSetting obsidian;
    private final Set<BlockPos> blocks = ConcurrentHashMap.newKeySet();
    private long lastCheck = 0L;
    private static final long SCAN_BUDGET_NS = 2_000_000L;
    private World scanWorld;
    private int scanX, scanZ, scanRange, minY, nextY = -1;

    public Xray() {
        super("Xray", Module.category.render);
        this.registerSetting(this.range = new SliderSetting("Range", 20.0, 5.0, 50.0, 1.0));
        this.registerSetting(this.rate = new SliderSetting("Rate", " second", 0.5, 0.1, 3.0, 0.1));
        this.registerSetting(this.coal = new ButtonSetting("Coal", true));
        this.registerSetting(this.diamond = new ButtonSetting("Diamond", true));
        this.registerSetting(this.emerald = new ButtonSetting("Emerald", true));
        this.registerSetting(this.gold = new ButtonSetting("Gold", true));
        this.registerSetting(this.iron = new ButtonSetting("Iron", true));
        this.registerSetting(this.lapis = new ButtonSetting("Lapis", true));
        this.registerSetting(this.obsidian = new ButtonSetting("Obsidian", true));
        this.registerSetting(this.redstone = new ButtonSetting("Redstone", true));
        this.registerSetting(this.spawner = new ButtonSetting("Spawner", true));
    }

    @Override
    public void onDisable() {
        this.resetScan();
    }

    private void resetScan() {
        this.blocks.clear();
        this.nextY = -1;
        this.scanWorld = null;
        this.lastCheck = 0L;
    }

    @Override
    public void onUpdate() {
        if (this.scanWorld != mc.world) this.resetScan();
        if (!Utils.nullCheck()) return;
        if (this.nextY < this.minY) {
            long now = System.currentTimeMillis();
            if (now - this.lastCheck < this.rate.getInput() * 1000.0) return;
            this.lastCheck = now;
            this.scanWorld = mc.world;
            this.scanRange = (int) this.range.getInput();
            this.scanX = (int) mc.player.x;
            this.scanZ = (int) mc.player.z;
            this.minY = Math.max(0, (int) mc.player.y - this.scanRange);
            this.nextY = Math.min(255, (int) mc.player.y + this.scanRange);
        }

        // Keep the original Y/X/Z order. Resume between planes rather than queuing world reads on workers.
        long start = System.nanoTime();
        boolean debug = this.scanWorld.getGeneratorType() == WorldGeneratorType.DEBUG_ALL_BLOCK_STATES;
        Mutable pos = new Mutable();
        while (this.nextY >= this.minY) {
            int y = this.nextY--;
            for (int x = this.scanX - this.scanRange; x <= this.scanX + this.scanRange; x++) {
                for (int z = this.scanZ - this.scanRange; z <= this.scanZ + this.scanRange; ) {
                    int end = Math.min(z | 15, this.scanZ + this.scanRange);
                    WorldChunkSection section =
                            this.scanWorld.getChunkAt(x >> 4, z >> 4).getSections()[y >> 4];
                    if (!debug && (section == null || section.isEmpty())) {
                        z = end + 1;
                        continue;
                    }
                    for (; z <= end; z++) {
                        Block block = debug
                                ? BlockUtils.getBlock(pos.set(x, y, z))
                                : section.getBlockState(x & 15, y & 15, z & 15).getBlock();
                        if (block != Blocks.AIR && this.canBreak(block) && !this.blocks.contains(pos.set(x, y, z))) {
                            this.blocks.add(new BlockPos(x, y, z));
                        }
                    }
                }
            }
            if (System.nanoTime() - start >= SCAN_BUDGET_NS) break;
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldUnload(ForgeEvents.WorldEvent.Unload event) {
        this.resetScan();
    }

    @ForgeEvents.SubscribeEvent
    public void onEntityJoin(ForgeEvents.EntityJoinWorldEvent e) {
        if (e.entity == mc.player) {
            this.resetScan();
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderWorld(ForgeEvents.RenderWorldLastEvent ev) {
        if (Utils.nullCheck()) {
            if (!this.blocks.isEmpty()) {
                Iterator<BlockPos> iterator = this.blocks.iterator();

                while (iterator.hasNext()) {
                    BlockPos blockPos = iterator.next();
                    Block block = BlockUtils.getBlock(blockPos);
                    if (block != null && this.canBreak(block)) {
                        int color = this.getColor(block);
                        if (color != 0) RenderUtils.renderBlock(blockPos, color, false, true);
                    } else {
                        iterator.remove();
                    }
                }
            }
        }
    }

    private int getColor(Block block) {
        if (block == Blocks.IRON_ORE) return 0xFFFFFFFF;
        if (block == Blocks.GOLD_ORE) return 0xFFFFFF00;
        if (block == Blocks.DIAMOND_ORE) return 0xFF00DCFF;
        if (block == Blocks.EMERALD_ORE) return 0xFF23FF00;
        if (block == Blocks.LAPIS_ORE) return 0xFF0032FF;
        if (block == Blocks.REDSTONE_ORE) return 0xFFFF0000;
        if (block == Blocks.MOB_SPAWNER) return 0xFF1E0087;
        return 0;
    }

    public boolean canBreak(Block block) {
        return this.iron.isToggled() && block.equals(Blocks.IRON_ORE)
                || this.gold.isToggled() && block.equals(Blocks.GOLD_ORE)
                || this.diamond.isToggled() && block.equals(Blocks.DIAMOND_ORE)
                || this.emerald.isToggled() && block.equals(Blocks.EMERALD_ORE)
                || this.lapis.isToggled() && block.equals(Blocks.LAPIS_ORE)
                || this.redstone.isToggled() && block.equals(Blocks.REDSTONE_ORE)
                || this.coal.isToggled() && block.equals(Blocks.COAL_ORE)
                || this.spawner.isToggled() && block.equals(Blocks.MOB_SPAWNER)
                || this.obsidian.isToggled() && block.equals(Blocks.OBSIDIAN);
    }
}
