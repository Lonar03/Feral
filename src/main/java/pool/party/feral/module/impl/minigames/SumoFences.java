package pool.party.feral.module.impl.minigames;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.block.Blocks;
import net.minecraft.block.state.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.HitResult;
import net.minecraft.world.HitResult.Type;
import net.minecraft.world.World;
import org.lwjgl.input.Mouse;
import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.Utils;

public class SumoFences extends Module {
    private static final int BLOCK_TYPE_OAK_FENCE = 0;
    private static final int BLOCK_TYPE_LEAVES = 1;
    private static final int BLOCK_TYPE_GLASS = 2;
    private static final int BLOCK_TYPE_BARRIER = 3;
    public SliderSetting fenceHeight;
    public SliderSetting blockType;
    private long nextRefresh;
    private WeakReference<World> fenceWorld = new WeakReference<>(null);
    private final Map<BlockPos, BlockState> placed = new HashMap<>();
    private final List<String> MAPS = Arrays.asList("Sumo", "Space Mine", "White Crystal", "Fort");
    private BlockState fenceState;
    private final List<BlockPos> f_p = Arrays.asList(
            new BlockPos(9, 65, -2),
            new BlockPos(9, 65, -1),
            new BlockPos(9, 65, 0),
            new BlockPos(9, 65, 1),
            new BlockPos(9, 65, 2),
            new BlockPos(9, 65, 3),
            new BlockPos(8, 65, 3),
            new BlockPos(8, 65, 4),
            new BlockPos(8, 65, 5),
            new BlockPos(7, 65, 5),
            new BlockPos(7, 65, 6),
            new BlockPos(7, 65, 7),
            new BlockPos(6, 65, 7),
            new BlockPos(5, 65, 7),
            new BlockPos(5, 65, 8),
            new BlockPos(4, 65, 8),
            new BlockPos(3, 65, 8),
            new BlockPos(3, 65, 9),
            new BlockPos(2, 65, 9),
            new BlockPos(1, 65, 9),
            new BlockPos(0, 65, 9),
            new BlockPos(-1, 65, 9),
            new BlockPos(-2, 65, 9),
            new BlockPos(-3, 65, 9),
            new BlockPos(-3, 65, 8),
            new BlockPos(-4, 65, 8),
            new BlockPos(-5, 65, 8),
            new BlockPos(-5, 65, 7),
            new BlockPos(-6, 65, 7),
            new BlockPos(-7, 65, 7),
            new BlockPos(-7, 65, 6),
            new BlockPos(-7, 65, 5),
            new BlockPos(-8, 65, 5),
            new BlockPos(-8, 65, 4),
            new BlockPos(-8, 65, 3),
            new BlockPos(-9, 65, 3),
            new BlockPos(-9, 65, 2),
            new BlockPos(-9, 65, 1),
            new BlockPos(-9, 65, 0),
            new BlockPos(-9, 65, -1),
            new BlockPos(-9, 65, -2),
            new BlockPos(-9, 65, -3),
            new BlockPos(-8, 65, -3),
            new BlockPos(-8, 65, -4),
            new BlockPos(-8, 65, -5),
            new BlockPos(-7, 65, -5),
            new BlockPos(-7, 65, -6),
            new BlockPos(-7, 65, -7),
            new BlockPos(-6, 65, -7),
            new BlockPos(-5, 65, -7),
            new BlockPos(-5, 65, -8),
            new BlockPos(-4, 65, -8),
            new BlockPos(-3, 65, -8),
            new BlockPos(-3, 65, -9),
            new BlockPos(-2, 65, -9),
            new BlockPos(-1, 65, -9),
            new BlockPos(0, 65, -9),
            new BlockPos(1, 65, -9),
            new BlockPos(2, 65, -9),
            new BlockPos(3, 65, -9),
            new BlockPos(3, 65, -8),
            new BlockPos(4, 65, -8),
            new BlockPos(5, 65, -8),
            new BlockPos(5, 65, -7),
            new BlockPos(6, 65, -7),
            new BlockPos(7, 65, -7),
            new BlockPos(7, 65, -6),
            new BlockPos(7, 65, -5),
            new BlockPos(8, 65, -5),
            new BlockPos(8, 65, -4),
            new BlockPos(8, 65, -3),
            new BlockPos(9, 65, -3));
    private final String[] blockTypes = new String[] {"Oak fence", "Leaves", "Glass", "Barrier"};

    public SumoFences() {
        super("Sumo Fences", Module.category.minigames, 0);
        this.fenceState = Blocks.FENCE.defaultState();
        this.registerSetting(new DescriptionSetting("Fences for Hypixel sumo."));
        this.registerSetting(this.fenceHeight = new SliderSetting("Fence height", 4.0, 1.0, 6.0, 1.0));
        this.registerSetting(this.blockType = new SliderSetting("Block type", 0, this.blockTypes));
    }

    @Override
    public void onEnable() {
        this.nextRefresh = 0L;
    }

    @Override
    public void onDisable() {
        if (mc.world != null && mc.world == this.fenceWorld.get()) {
            for (Map.Entry<BlockPos, BlockState> entry : this.placed.entrySet()) {
                if (mc.world.getBlockState(entry.getKey()).equals(entry.getValue())) {
                    mc.world.setBlockState(entry.getKey(), Blocks.AIR.defaultState());
                }
            }
        }
        this.placed.clear();
        this.fenceWorld = new WeakReference<>(null);
    }

    @ForgeEvents.SubscribeEvent
    public void onMouse(ForgeEvents.MouseEvent e) {
        if (e.buttonstate && (e.button == 0 || e.button == 1) && Utils.nullCheck() && this.isSumo()) {
            HitResult over = mc.crosshairTarget;
            if (over != null && over.type == Type.BLOCK) {
                int x = over.getPos().getX();
                int z = over.getPos().getZ();

                for (BlockPos pos : this.f_p) {
                    if (pos.getX() == x && pos.getZ() == z) {
                        e.setCanceled(true);
                        if (e.button == 0) {
                            Utils.setSwinging();
                        }

                        Mouse.poll();
                        break;
                    }
                }
            }
        }
    }

    @Override
    public void onUpdate() {
        if (mc.world != this.fenceWorld.get()) {
            this.placed.clear();
            this.fenceWorld = new WeakReference<>(mc.world);
            this.nextRefresh = 0L;
        }
        long now = System.currentTimeMillis();
        if (!Utils.nullCheck() || now < this.nextRefresh) return;
        this.nextRefresh = now + 500L;
        if (this.isSumo()) {
            for (BlockPos p : this.f_p) {
                for (int i = 0; i < this.fenceHeight.getInput(); i++) {
                    BlockPos p2 = new BlockPos(p.getX(), p.getY() + i, p.getZ());
                    if (mc.world.getBlockState(p2).getBlock() == Blocks.AIR) {
                        mc.world.setBlockState(p2, this.fenceState);
                        this.placed.put(p2, this.fenceState);
                    }
                }
            }
        }
    }

    private boolean isSumo() {
        if (Utils.isHypixel()) {
            for (String l : Utils.getScoreBoardOld()) {
                String s = Utils.stripColor(l);
                if (s.startsWith("Map: ")) {
                    if (this.MAPS.contains(s.substring(5))) {
                        return true;
                    }
                } else if (s.equals("Mode: Sumo Duel")) {
                    return true;
                }
            }
        }

        return false;
    }

    @Override
    public void guiUpdate() {
        switch ((int) this.blockType.getInput()) {
            case BLOCK_TYPE_OAK_FENCE:
                this.fenceState = Blocks.FENCE.defaultState();
                break;
            case BLOCK_TYPE_LEAVES:
                this.fenceState = Blocks.LEAVES.defaultState();
                break;
            case BLOCK_TYPE_GLASS:
                this.fenceState = Blocks.GLASS.defaultState();
                break;
            case BLOCK_TYPE_BARRIER:
                this.fenceState = Blocks.BARRIER.defaultState();
        }
    }
}
