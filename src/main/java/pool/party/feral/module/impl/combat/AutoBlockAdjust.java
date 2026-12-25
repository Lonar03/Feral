// Ported from Adjust (openadjust, github.com/yxzeroo/openadjust), modified for Feral
// Source: module/impl/combat/autoblock/* (AutoBlockModule, FullAutoBlockMode, PredictiveAutoBlockMode).
// The outbound "Lag" part is left out (patched on Hypixel, flags/bans).
package pool.party.feral.module.impl.combat;

import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.client.options.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.ArmorStandEntity;
import net.minecraft.entity.living.LivingEntity;
import net.minecraft.entity.living.mob.IronGolemEntity;
import net.minecraft.entity.living.mob.monster.MonsterEntity;
import net.minecraft.entity.living.mob.monster.SlimeEntity;
import net.minecraft.entity.living.mob.passive.VillagerEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.projectile.EnderPearlEntity;
import net.minecraft.entity.projectile.FireballEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.SwordItem;
import net.minecraft.network.packet.s2c.play.EntityEventS2CPacket;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import org.lwjgl.input.Mouse;
import pool.party.feral.event.PrePlayerInteractEvent;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.helper.PingHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityArrow;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents.EventPriority;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.WorldEvent;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.ProjectileTrajectoryRenderer;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.WorldEntityScan;

public class AutoBlockAdjust extends Module {
    private static final String[] MODES = new String[] {"Full", "Predictive"};
    private static final String[] PING_MODES = new String[] {"Automatic", "Static"};

    private final SliderSetting mode;
    private final SliderSetting range;
    private final ButtonSetting targetPlayers;
    private final ButtonSetting targetHostile;
    private final ButtonSetting targetTeammates;
    private final ButtonSetting targetInvisibles;
    private final ButtonSetting projFireballs;
    private final ButtonSetting projArrows;
    private final ButtonSetting projPearls;
    private final SliderSetting pingMode;
    private final SliderSetting staticPing;
    private final SliderSetting maxHoldTime;
    private final ButtonSetting fakeBlockVisual;
    private final ButtonSetting blockAgainImmediately;
    private final ButtonSetting holdAttack;
    private final ButtonSetting holdBlock;
    private final ButtonSetting onlyWhenHurt;

    private volatile long lastHurt;

    // Predictive
    private boolean blocking;
    private boolean threat;
    private long blockStart;
    private int nextBlockTick;
    // Full
    private int fullHoldTicks;
    // true while this module owns the use key (and the physical right mouse button is ignored)
    private boolean controlling;

    public AutoBlockAdjust() {
        super("Auto Block (Adjust)", Module.category.combat);
        this.registerSetting(new DescriptionSetting("Adjust's autoblock, no lag (patched on Hypixel)"));
        this.registerSetting(this.mode = new SliderSetting("Mode", 1, MODES));
        this.registerSetting(this.range = new SliderSetting("Range", " blocks", 6.0, 3.0, 12.0, 0.1));
        GroupSetting targets = new GroupSetting("Targets");
        this.registerSetting(targets);
        this.registerSetting(this.targetPlayers = new ButtonSetting(targets, "Players", true));
        this.registerSetting(this.targetHostile = new ButtonSetting(targets, "Hostile", false));
        this.registerSetting(this.targetTeammates = new ButtonSetting(targets, "Teammates", false));
        this.registerSetting(this.targetInvisibles = new ButtonSetting(targets, "Invisibles", true));
        GroupSetting projectiles = new GroupSetting("Projectiles");
        this.registerSetting(projectiles);
        this.registerSetting(this.projFireballs = new ButtonSetting(projectiles, "Fireballs", true));
        this.registerSetting(this.projArrows = new ButtonSetting(projectiles, "Arrows", true));
        this.registerSetting(this.projPearls = new ButtonSetting(projectiles, "Ender pearls", true));
        GroupSetting ping = new GroupSetting("Ping");
        this.registerSetting(ping);
        this.registerSetting(this.pingMode = new SliderSetting(ping, "Mode", 0, PING_MODES));
        this.registerSetting(this.staticPing = new SliderSetting(ping, "Ping", "ms", 50.0, 0.0, 1000.0, 5.0));
        this.registerSetting(this.maxHoldTime = new SliderSetting("Max hold time", "ms", 50.0, 50.0, 500.0, 1.0));
        this.registerSetting(this.fakeBlockVisual = new ButtonSetting("Fake block visual", false));
        this.registerSetting(this.blockAgainImmediately = new ButtonSetting("Block again immediately", false));
        this.registerSetting(this.holdAttack = new ButtonSetting("Hold attack", true));
        this.registerSetting(this.holdBlock = new ButtonSetting("Hold block", true));
        this.registerSetting(this.onlyWhenHurt = new ButtonSetting("Only when hurt", false));
        this.closetModule = true;
    }

    @Override
    public String getInfo() {
        return MODES[(int) this.mode.getInput()];
    }

    @Override
    public void guiUpdate() {
        boolean predictive = this.isPredictive();
        this.maxHoldTime.setVisible(predictive, this);
        this.fakeBlockVisual.setVisible(predictive, this);
        this.blockAgainImmediately.setVisible(predictive, this);
        this.holdAttack.setVisible(predictive, this);
        this.holdBlock.setVisible(predictive, this);
        this.onlyWhenHurt.setVisible(predictive, this);
        this.staticPing.setVisible(this.pingMode.getInput() == 1.0, this);
    }

    @Override
    public void onEnable() {
        this.reset();
    }

    @Override
    public void onDisable() {
        this.reset();
    }

    @SubscribeEvent
    public void onUnload(WorldEvent.Unload event) {
        this.reset();
    }

    private WorldEntityScan shots;
    private boolean deflecting;
    private int guardUntil;

    public boolean showFakeBlock() {
        return isEnabled()
                && !this.deflecting
                && this.isPredictive()
                && this.fakeBlockVisual.isToggled()
                && (this.holdAttack.isToggled() || this.holdBlock.isToggled() || this.threat)
                && mc.screen == null
                && Utils.nullCheck()
                && this.hasSword()
                && this.hasRequiredButtons();
    }

    private boolean isPredictive() {
        return this.mode.getInput() == 1.0;
    }

    private void reset() {
        this.guardUntil = 0;
        this.shots = null;
        this.deflecting = false;
        this.threat = false;
        this.blocking = false;
        this.blockStart = this.lastHurt = 0L;
        this.nextBlockTick = 0;
        this.fullHoldTicks = 0;
        this.releaseControl();
    }

    // ---------------------------------------------------------------- packets

    @SubscribeEvent
    public void onReceivePacket(ReceivePacketEvent e) {
        if (e.getPacket() instanceof EntityEventS2CPacket) {
            EntityEventS2CPacket packet = (EntityEventS2CPacket) e.getPacket();
            if (packet.getEvent() == 2
                    && mc.world != null
                    && mc.player != null
                    && packet.getEntity(mc.world) == mc.player) {
                this.lastHurt = System.currentTimeMillis();
            }
        }
    }

    // ---------------------------------------------------------------- tick

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onPreInteract(PrePlayerInteractEvent e) {
        this.threat = false;
        this.deflecting = false;
        if (!Utils.nullCheck()
                || mc.player.removed
                || !mc.player.isAlive()
                || mc.player.isSpectator()
                || mc.screen != null) {
            this.reset();
            return;
        }
        if (!this.hasSword()) {
            this.guardUntil = 0;
            this.shots = null;
            this.blocking = false;
            this.fullHoldTicks = 0;
            this.releaseControl();
            return;
        }
        if (this.pingMode.is(0) && mc.player.ticks >= 40 && PingHelper.canRefresh()) {
            PingHelper.refreshIfNeeded();
        }
        if (ModuleManager.antiFireball != null && ModuleManager.antiFireball.needsSwordReleased()) {
            this.guardUntil = 0;
            this.deflecting = true;
            this.blocking = false;
            this.fullHoldTicks = 0;
            this.applyUse(false);
            return;
        }
        if (!this.manualInteraction() && this.canBlock() && this.incomingHit()) {
            this.threat = true;
            this.blocking = false;
            this.fullHoldTicks = 0;
            this.applyUse(true);
            return;
        }
        if (this.isPredictive()) {
            this.tickPredictive();
        } else {
            this.tickFull();
        }
    }

    private void tickPredictive() {
        this.fullHoldTicks = 0;
        if (!this.hasRequiredButtons() || this.manualInteraction()) {
            this.blocking = false;
            this.releaseControl();
            return;
        }
        int ping = this.getPing();
        this.threat = this.canBlock() && this.hasThreat(true, ping);
        long now = System.currentTimeMillis();
        long sinceHurt = now - this.lastHurt;
        boolean invulnerable = sinceHurt < 450L - (int) (ping * 1.5F);
        if (invulnerable) this.nextBlockTick = 0;
        // Keep ownership while the combo is held. Restoring RMB here starts vanilla blocking again.
        if (!this.threat || invulnerable || this.onlyWhenHurt.isToggled() && sinceHurt >= 500L) {
            this.blocking = false;
            this.applyUse(false);
            return;
        }
        if (!this.blocking && (this.blockAgainImmediately.isToggled() || mc.player.ticks >= this.nextBlockTick)) {
            this.blocking = true;
            this.nextBlockTick = mc.player.ticks + 10;
            this.blockStart = now;
        }
        if (now - this.blockStart >= (long) this.maxHoldTime.getInput()) this.blocking = false;
        this.applyUse(this.blocking);
    }

    private void tickFull() {
        this.blocking = false;
        if (!this.manualInteraction() && this.canBlock()) {
            if (this.hasThreat(false, 0)) {
                if (this.fullHoldTicks == 0)
                    this.fullHoldTicks = ThreadLocalRandom.current().nextInt(2, 4);
                this.applyUse(true);
                return;
            }
            if (this.fullHoldTicks > 0 && --this.fullHoldTicks > 0) return;
        }
        this.fullHoldTicks = 0;
        this.releaseControl();
    }

    // ---------------------------------------------------------------- use key

    private void applyUse(boolean down) {
        KeyBinding use = mc.options.useKey;
        int keyCode = use.getKeyCode();
        this.controlling = true;
        KeyBinding.set(keyCode, down);
        while (use.consumeClick()) {}
        if (down && !mc.player.hasItemInUse()) KeyBinding.click(keyCode);
    }

    private void releaseControl() {
        if (!this.controlling) {
            return;
        }
        this.controlling = false;
        int keyCode = mc.options.useKey.getKeyCode();
        boolean physical = mc.screen == null && Utils.isBindDown(mc.options.useKey);
        KeyBinding.set(keyCode, physical);
    }

    // ---------------------------------------------------------------- checks

    private boolean hasRequiredButtons() {
        if (this.holdAttack.isToggled() && !(Mouse.isCreated() && Mouse.isButtonDown(0))) {
            return false;
        }
        return !this.holdBlock.isToggled() || Mouse.isCreated() && Mouse.isButtonDown(1);
    }

    private boolean hasSword() {
        ItemStack stack = mc.player.getDisplayItemInHand();
        return stack != null && stack.getItem() != null && stack.getItem().getClass() == SwordItem.class;
    }

    private boolean manualInteraction() {
        HitResult hit = mc.crosshairTarget;
        if (hit == null) return false;
        if (hit.type == HitResult.Type.ENTITY)
            return hit.entity instanceof VillagerEntity || hit.entity instanceof ArmorStandEntity;
        return hit.type == HitResult.Type.BLOCK && !mc.player.isSneaking() && BlockUtils.isInteractable(hit);
    }

    private boolean canBlock() {
        return !mc.interactionManager.isMiningBlock()
                && !(ModuleManager.bedAura != null && ModuleManager.bedAura.isActivelyMining())
                && !(mc.options.attackKey.isPressed()
                        && mc.crosshairTarget != null
                        && mc.crosshairTarget.type == HitResult.Type.BLOCK);
    }

    private boolean isValidTarget(LivingEntity entity) {
        if (entity.removed || entity.deathTicks > 0 || entity.getHealth() <= 0.0F) {
            return false;
        }
        if (entity instanceof ArmorStandEntity) {
            return false;
        }
        if (entity.isInvisible() && !this.targetInvisibles.isToggled()) {
            return false;
        }
        if (entity instanceof PlayerEntity) {
            PlayerEntity player = (PlayerEntity) entity;
            if (!this.targetPlayers.isToggled() || AntiBot.isBot(player) || Utils.isFriended(player)) {
                return false;
            }
            return this.targetTeammates.isToggled() || !Utils.isTeammate(player);
        }
        boolean hostile =
                entity instanceof MonsterEntity || entity instanceof IronGolemEntity || entity instanceof SlimeEntity;
        return hostile && this.targetHostile.isToggled();
    }

    // Check the attacker's head ray against our hitbox now and over a short latency window.
    private static boolean canHit(PlayerEntity enemy, Box body, int lead) {
        Vec3d eye = enemy.getEyePosition(1);
        Vec3d look = Utils.getLookVec(enemy.getHeadYaw(), enemy.pitch);
        double dx = enemy.x - enemy.lastX, dy = enemy.y - enemy.lastY, dz = enemy.z - enemy.lastZ;
        double vx = mc.player.x - mc.player.lastX,
                vy = mc.player.y - mc.player.lastY,
                vz = mc.player.z - mc.player.lastZ;
        if (dx == 0 && dy == 0 && dz == 0 && vx == 0 && vy == 0 && vz == 0) lead = 0;
        for (int i = 0; i <= lead; i++) {
            Vec3d from = i == 0 ? eye : eye.add(dx * i, dy * i, dz * i);
            Box box = i == 0 ? body : body.moved(vx * i, vy * i, vz * i);
            if (distanceSq(from, box) > 9.00001) continue;
            if (box.contains(from)) return true;
            HitResult hit = box.clip(from, from.add(look.x * 3, look.y * 3, look.z * 3));
            if (hit != null && mc.world.rayTrace(from, hit.facePos) == null) return true;
        }
        return false;
    }

    private static double distanceSq(Vec3d point, Box box) {
        double x = point.x - MathHelper.clamp(point.x, box.minX, box.maxX);
        double y = point.y - MathHelper.clamp(point.y, box.minY, box.maxY);
        double z = point.z - MathHelper.clamp(point.z, box.minZ, box.maxZ);
        return x * x + y * y + z * z;
    }

    private boolean hasThreat(boolean predictive, int ping) {
        Vec3d feet = mc.player.getCommandSourcePos();
        double range = this.range.getInput(), rangeSq = range * range;
        int lead = Math.min(3, 1 + ping / 50);
        Box body = null;
        // Any attacker can trigger the same block. Never lock onto just the closest one.
        for (Entity entity : mc.world.entities) {
            if (entity instanceof LivingEntity) {
                if (entity == mc.player || entity.ticks < 3) continue;
                double distSq = distanceSq(feet, entity.getShape());
                if (distSq > rangeSq || !this.isValidTarget((LivingEntity) entity)) continue;
                if (predictive && entity instanceof PlayerEntity) {
                    if (body == null) {
                        Box pick = mc.player.getShape().grown(.1, .1, .1);
                        // Add 7.5% on each side of the normal pick box, for prediction only.
                        body = pick.grown(
                                (pick.maxX - pick.minX) * .075,
                                (pick.maxY - pick.minY) * .075,
                                (pick.maxZ - pick.minZ) * .075);
                    }
                    if (canHit((PlayerEntity) entity, body, lead)) return true;
                } else if (distSq <= rangeSq * 0.5 || mc.player.canSee(entity)) return true;
            } else if (entity instanceof EnderPearlEntity && this.projPearls.isToggled()) {
                if (this.isPearlDangerous((EnderPearlEntity) entity, feet, rangeSq)) return true;
            }
        }
        return false;
    }

    private boolean incomingHit() {
        if (!this.projFireballs.isToggled() && !this.projArrows.isToggled()) return false;
        WorldEntityScan.Kind kind = WorldEntityScan.Kind.THROWN_PROJECTILES;
        this.shots = WorldEntityScan.refresh(this.shots, mc.world, kind.bit());
        ProjectileTrajectoryRenderer.Incoming path = null;
        int ticks = Math.min(6, 2 + (this.getPing() + 49) / 50);
        for (Entity shot : this.shots == null ? mc.world.entities : this.shots.candidates(kind)) {
            if (shot.removed) continue;
            Entity shooter;
            if (shot instanceof ArrowEntity && this.projArrows.isToggled()) {
                if (((IAccessorEntityArrow) shot).getInGround()) continue;
                shooter = ((ArrowEntity) shot).shooter;
            } else if (shot instanceof FireballEntity && this.projFireballs.isToggled()) {
                if (!ProjectileTrajectoryRenderer.validMotion((FireballEntity) shot)) continue;
                shooter = ((FireballEntity) shot).shooter;
            } else continue;
            if (shooter == mc.player) continue;
            double speed = Math.sqrt(shot.velocityX * shot.velocityX
                    + shot.velocityY * shot.velocityY
                    + shot.velocityZ * shot.velocityZ);
            double limit = 2 + ticks * (speed + 1);
            if (!Double.isFinite(speed) || mc.player.squaredDistanceTo(shot) > limit * limit) continue;
            if (shot.ticks > 0
                    && mc.world.rayTrace(
                                    new Vec3d(shot.prevX, shot.prevY, shot.prevZ),
                                    shot.getCommandSourcePos(),
                                    false,
                                    true,
                                    false)
                            != null) continue;
            if (path == null) path = new ProjectileTrajectoryRenderer.Incoming(ticks);
            if (path.hits(shot, shooter)) {
                // Keep the sword up through the server damage tick even if the client despawns first.
                this.guardUntil = mc.player.ticks + 3;
                return true;
            }
        }
        return mc.player.ticks < this.guardUntil;
    }

    // Simulates the pearl until it hits a block and checks if it lands within range.
    private boolean isPearlDangerous(EnderPearlEntity pearl, Vec3d feet, double rangeSq) {
        if (pearl.getThrower() == mc.player) {
            return false;
        }
        double x = pearl.x;
        double y = pearl.y;
        double z = pearl.z;
        double mx = pearl.velocityX;
        double my = pearl.velocityY;
        double mz = pearl.velocityZ;
        for (int i = 0; i < 100; i++) {
            Vec3d from = new Vec3d(x, y, z);
            Vec3d to = new Vec3d(x + mx, y + my, z + mz);
            HitResult hit = mc.world.rayTrace(from, to);
            if (hit != null && hit.facePos != null) {
                return feet.squaredDistanceTo(hit.facePos) <= rangeSq;
            }
            x += mx;
            y += my;
            z += mz;
            mx *= 0.99;
            my *= 0.99;
            mz *= 0.99;
            my -= 0.03;
            if (y < 0.0) {
                return false;
            }
        }
        return false;
    }

    private int getPing() {
        double fallback = this.staticPing.getInput();
        return (int) (this.pingMode.is(0) ? PingHelper.recentPingOr(fallback) : fallback);
    }
}
