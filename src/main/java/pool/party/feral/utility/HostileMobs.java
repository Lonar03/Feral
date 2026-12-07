package pool.party.feral.utility;

import static pool.party.feral.Feral.mc;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.attribute.EntityAttributeInstance;
import net.minecraft.entity.living.attribute.EntityAttributes;
import net.minecraft.entity.living.mob.IronGolemEntity;
import net.minecraft.entity.living.mob.MobEntity;
import net.minecraft.entity.living.mob.SnowGolemEntity;
import net.minecraft.entity.living.mob.monster.EndermanEntity;
import net.minecraft.entity.living.mob.monster.Monster;
import net.minecraft.entity.living.mob.monster.SpiderEntity;
import net.minecraft.entity.living.mob.monster.ZombiePigmanEntity;
import net.minecraft.entity.living.mob.monster.boss.EnderDragonEntity;
import net.minecraft.entity.living.mob.monster.boss.WitherEntity;
import net.minecraft.entity.living.mob.passive.animal.tameable.WolfEntity;
import net.minecraft.util.math.MathHelper;

/**
 * Which mobs count as hostile to us, client-side. Mob AI (and so "who is this mob targeting") only runs on the server,
 * so this works from what the client does see: synced anger flags, the angry pigman speed modifier, light level,
 * which mobs we hit, and mobs coming at us.
 *
 * <ul>
 *   <li>Hostile mobs ({@link Monster}: also slimes, magma cubes and ghasts): always, except the rules below.</li>
 *   <li>Pigmen: only when angry (speed modifier) and we hit one nearby, or it's coming at us.</li>
 *   <li>Endermen and wolves: only with their synced angry flag.</li>
 *   <li>Spiders: in the dark always, in daylight only when we hit it or it's coming at us.</li>
 *   <li>Iron golems: only when we hit it or it's coming at us (anger isn't synced).</li>
 *   <li>Snow golems, withers and the dragon: never (Hypixel uses invisible withers for boss bars).</li>
 * </ul>
 *
 * Game-mode rules (Zombies, Bed Wars teams, SkyWars) are applied by the caller before this.
 */
public final class HostileMobs {
    /** Added by vanilla to an angry pigman's movement speed; attributes are synced, the anger counter isn't. */
    private static final UUID PIGMAN_ANGER_SPEED = UUID.fromString("49455A49-7EC5-45BA-B886-3B90B23A1718");

    /** Pigman anger lasts 400-799 ticks; remember our hits a bit longer than that. */
    private static final long HIT_MEMORY_MS = 40_000L;

    /** Pigmen get angry as a group: a hit on one within this range counts for the others. */
    private static final double PIGMAN_GROUP_RANGE_SQ = 32.0 * 32.0;

    private static final double APPROACH_RANGE_SQ = 8.0 * 8.0;
    private static final double APPROACH_MIN_SPEED = 0.03;
    private static final float APPROACH_MAX_ANGLE = 45.0F;

    /** Spiders only attack when the light at them is below this (vanilla's rule). */
    private static final float SPIDER_HOSTILE_BRIGHTNESS = 0.5F;

    private final Map<Integer, Long> hitByUs = new HashMap<>();

    /** Call for every attack packet we send. */
    public void onAttack(int entityId) {
        this.hitByUs.put(entityId, System.currentTimeMillis());
    }

    public void clear() {
        this.hitByUs.clear();
    }

    /** Whether this kind of mob can be a target at all (cheap, no anger checks). */
    public static boolean isCandidate(MobEntity mob) {
        if (mob instanceof WitherEntity || mob instanceof EnderDragonEntity || mob instanceof SnowGolemEntity) {
            return false;
        }

        return mob instanceof Monster || mob instanceof IronGolemEntity || mob instanceof WolfEntity;
    }

    public boolean isHostile(MobEntity mob) {
        if (!isCandidate(mob)) {
            return false;
        }

        if (mob instanceof ZombiePigmanEntity) {
            return isAngryPigman(mob) && (this.pigmanHitNearby(mob) || isComingAtUs(mob));
        }

        if (mob instanceof EndermanEntity) {
            return ((EndermanEntity) mob).isAngry();
        }

        if (mob instanceof WolfEntity) {
            return ((WolfEntity) mob).isAngry();
        }

        if (mob instanceof SpiderEntity) {
            return mob.getBrightness(1.0F) < SPIDER_HOSTILE_BRIGHTNESS
                    || this.wasHitByUs(mob.getNetworkId())
                    || isComingAtUs(mob);
        }

        if (mob instanceof IronGolemEntity) {
            return this.wasHitByUs(mob.getNetworkId()) || isComingAtUs(mob);
        }

        return true;
    }

    private static boolean isAngryPigman(MobEntity pigman) {
        EntityAttributeInstance speed = pigman.getAttribute(EntityAttributes.MOVEMENT_SPEED);
        return speed != null && speed.getModifier(PIGMAN_ANGER_SPEED) != null;
    }

    private boolean pigmanHitNearby(MobEntity pigman) {
        long now = System.currentTimeMillis();
        this.hitByUs.values().removeIf(time -> now - time > HIT_MEMORY_MS);
        for (Integer id : this.hitByUs.keySet()) {
            Entity hit = mc.world.getEntity(id);
            if (hit instanceof ZombiePigmanEntity
                    && hit.squaredDistanceTo(pigman.x, pigman.y, pigman.z) <= PIGMAN_GROUP_RANGE_SQ) {
                return true;
            }
        }

        return false;
    }

    private boolean wasHitByUs(int entityId) {
        Long time = this.hitByUs.get(entityId);
        return time != null && System.currentTimeMillis() - time <= HIT_MEMORY_MS;
    }

    /** Close, moving toward us and facing us: what a mob chasing us looks like (wandering mobs rarely do all three). */
    private static boolean isComingAtUs(MobEntity mob) {
        double toX = mc.player.x - mob.x;
        double toZ = mc.player.z - mob.z;
        if (toX * toX + toZ * toZ > APPROACH_RANGE_SQ) {
            return false;
        }

        double moveX = mob.x - mob.prevX;
        double moveZ = mob.z - mob.prevZ;
        double speed = Math.sqrt(moveX * moveX + moveZ * moveZ);
        if (speed < APPROACH_MIN_SPEED || moveX * toX + moveZ * toZ <= 0.0) {
            return false;
        }

        float yawToUs = (float) Math.toDegrees(Math.atan2(toZ, toX)) - 90.0F;
        return Math.abs(MathHelper.wrapDegrees(yawToUs - mob.getHeadYaw())) <= APPROACH_MAX_ANGLE;
    }
}
