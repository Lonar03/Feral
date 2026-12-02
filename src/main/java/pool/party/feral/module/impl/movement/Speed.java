package pool.party.feral.module.impl.movement;

import java.util.Iterator;
import net.minecraft.block.Block;
import net.minecraft.block.CarpetBlock;
import net.minecraft.block.SnowLayerBlock;
import net.minecraft.entity.living.effect.StatusEffectInstance;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import pool.party.feral.event.PreMotionEvent;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.player.SafeWalk;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.ModuleUtils;
import pool.party.feral.utility.SimulatedPlayer;
import pool.party.feral.utility.Utils;

public class Speed extends Module {
    public SliderSetting speed;
    public static SliderSetting multiplier;
    private ButtonSetting onlyForward;
    private ButtonSetting onlyStrafe;
    private static final int MODE_VANILLA = 0;
    private static final int MODE_FLOAT = 1;
    private String[] speedOptions = new String[] {"Vanilla", "Float"};
    private boolean canFloat;
    private boolean requireJump;
    private static final double[] FLOAT_SPEEDS = {0.2, 0.22, 0.28, 0.29, 0.3};

    public Speed() {
        super("Speed", Module.category.movement, 0);
        this.registerSetting(this.speed = new SliderSetting("Speed", 0, this.speedOptions));
        this.registerSetting(multiplier = new SliderSetting("Multiplier", "x", 1.2, 1.0, 1.5, 0.01));
        this.registerSetting(this.onlyForward = new ButtonSetting("Only forward", false));
        this.registerSetting(this.onlyStrafe = new ButtonSetting("Only strafe", false));
    }

    @ForgeEvents.SubscribeEvent
    public void onPreMotion(PreMotionEvent e) {
        double horizontalSpeed = Utils.getHorizontalSpeed();
        if (horizontalSpeed != 0.0) {
            if (mc.player.onGround && !mc.player.abilities.flying) {
                if (mc.player.damagedTimer != mc.player.damagedTime || mc.player.damagedTime <= 0) {
                    if (!Utils.jumpDown()) {
                        if (this.settingsMet()) {
                            if (this.speed.is(MODE_VANILLA)) {
                                double val = multiplier.getInput() - (multiplier.getInput() - 1.0) * 0.5;
                                Utils.setSpeed(horizontalSpeed * val, true);
                            } else if (this.speed.is(MODE_FLOAT)) {
                                if (ModuleUtils.groundTicks <= 8 || this.floatConditions()) {
                                    this.canFloat = true;
                                }

                                if (!this.floatConditions()) {
                                    this.canFloat = false;
                                }

                                if (!mc.player.onGround) {
                                    this.requireJump = false;
                                }

                                if (this.canFloat && this.floatConditions() && !this.requireJump) {
                                    e.setPosY(e.getPosY() + ModuleUtils.offsetValue);
                                    if (Utils.isMoving())
                                        Utils.setSpeed(floatSpeed(
                                                speedLevel(mc.player.getStatusEffects()),
                                                mc.player.forwardSpeed,
                                                mc.player.sidewaysSpeed));
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    public boolean settingsMet() {
        return this.onlyForward.isToggled() && !Utils.isBindDown(mc.options.forwardKey)
                ? false
                : !this.onlyStrafe.isToggled() || mc.player.sidewaysSpeed != 0.0F;
    }

    /** A detached snapshot for post-physics movement previews. */
    public Prediction prediction() {
        return new Prediction(
                (int) this.speed.getInput(),
                multiplier.getInput(),
                this.onlyForward.isToggled(),
                this.onlyStrafe.isToggled(),
                this.requireJump);
    }

    public static final class Prediction {
        private final int mode;
        private final double multiplier;
        private final boolean onlyForward, onlyStrafe;
        private final boolean jump = Utils.jumpDown();
        private final boolean forward = Utils.isBindDown(mc.options.forwardKey);
        private final boolean sneak = Utils.isBindDown(mc.options.sneakKey);
        private final boolean safeWalk = SafeWalk.hasEdgeProtection();
        private final boolean bhop = ModuleManager.bHop != null && ModuleManager.bHop.isEnabled();
        private final boolean longJump = LongJump.function;
        private final int maxHurtTime = mc.player.damagedTimer;
        private boolean requireJump;
        private int stillTicks = ModuleUtils.stillTicks;
        private int hurtTime = mc.player.damagedTime;

        Prediction(int mode, double multiplier, boolean onlyForward, boolean onlyStrafe, boolean requireJump) {
            this.mode = mode;
            this.multiplier = multiplier;
            this.onlyForward = onlyForward;
            this.onlyStrafe = onlyStrafe;
            this.requireJump = requireJump;
        }

        public void tick(SimulatedPlayer sim) {
            if (hurtTime > 0) --hurtTime;
            sim.tick();
            float f = sim.getMoveForward(), s = sim.getMoveStrafing();
            boolean moving = f != 0 || s != 0;
            stillTicks = moving ? 0 : stillTicks + 1;
            double horizontal = Math.sqrt(sim.motionX * sim.motionX + sim.motionZ * sim.motionZ);
            if (horizontal == 0
                    || !sim.onGround
                    || sim.isFlying()
                    || hurtTime == maxHurtTime && maxHurtTime > 0
                    || jump
                    || onlyForward && !forward
                    || onlyStrafe && s == 0) return;
            double value;
            if (mode == 0) {
                if (!moving) return;
                value = horizontal * (multiplier - (multiplier - 1) * .5);
            } else if (mode == 1) {
                // Hard sets the latch on every valid tick and clears it on every invalid one.
                if (!floatConditions(sim) || requireJump || !moving) return;
                value = floatSpeed(speedLevel(sim.getActivePotionEffects()), f, s);
                f = sim.movementInput.movementForward;
                s = sim.movementInput.movementSideways;
            } else return;
            float direction = Utils.ae(sim.rotationYaw, f, s);
            sim.motionX = -Math.sin(direction) * value;
            sim.motionZ = Math.cos(direction) * value;
        }

        private boolean floatConditions(SimulatedPlayer sim) {
            Vec3d pos = sim.getPos();
            if (stillTicks > 20
                    || safeWalk
                    || bhop
                    || pos.y % 1 != 0
                            && Math.round(pos.y % 1 * 100) >= 10
                            && !allowedBlock(BlockUtils.getBlock(new BlockPos(pos.x, pos.y, pos.z)))) {
                requireJump = true;
                return false;
            }
            return !longJump && !sneak;
        }
    }

    private boolean floatConditions() {
        int edgeY = (int) Math.round(mc.player.y % 1.0 * 100.0);
        if (ModuleUtils.stillTicks > 20) {
            this.requireJump = true;
            return false;
        } else if (mc.player.y % 1.0 != 0.0 && edgeY >= 10 && !this.allowedBlocks()) {
            this.requireJump = true;
            return false;
        } else if (SafeWalk.hasEdgeProtection()) {
            this.requireJump = true;
            return false;
        } else if (ModuleManager.bHop.isEnabled()) {
            this.requireJump = true;
            return false;
        } else if (!mc.player.onGround) {
            return false;
        } else if (Utils.jumpDown()) {
            return false;
        } else {
            return LongJump.function ? false : !Utils.isBindDown(mc.options.sneakKey);
        }
    }

    private boolean allowedBlocks() {
        return allowedBlock(BlockUtils.getBlock(new BlockPos(mc.player.x, mc.player.y, mc.player.z)));
    }

    private static boolean allowedBlock(Block block) {
        return block instanceof SnowLayerBlock || block instanceof CarpetBlock;
    }

    private static double floatSpeed(int level, float forward, float strafe) {
        return FLOAT_SPEEDS[Math.max(level, 0)] - (forward != 0 && strafe != 0 ? .003 : 0);
    }

    private static int speedLevel(Iterable<StatusEffectInstance> effects) {
        Iterator<StatusEffectInstance> it = effects.iterator();
        if (!it.hasNext()) return 0;
        StatusEffectInstance effect = it.next();
        return "potion.moveSpeed".equals(effect.getName()) ? effect.getAmplifier() + 1 : 0;
    }
}
