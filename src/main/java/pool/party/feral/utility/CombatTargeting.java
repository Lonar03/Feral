package pool.party.feral.utility;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.world.HitResult;
import pool.party.feral.module.impl.world.AntiBot;

public final class CombatTargeting implements IMinecraftInstance {
    private CombatTargeting() {}

    public static PlayerEntity findTarget(double maxDistanceSq) {
        return findTarget(maxDistanceSq, true);
    }

    public static PlayerEntity findTarget(double maxDistanceSq, boolean ignoreTeammates) {
        PlayerEntity mouseOverTarget = getMouseOverTarget(maxDistanceSq, ignoreTeammates);
        return mouseOverTarget != null ? mouseOverTarget : findClosestTarget(maxDistanceSq, ignoreTeammates);
    }

    public static PlayerEntity findClosestTarget(double maxDistanceSq) {
        return findClosestTarget(maxDistanceSq, true);
    }

    public static PlayerEntity findClosestTarget(double maxDistanceSq, boolean ignoreTeammates) {
        if (mc != null && mc.world != null) {
            PlayerEntity closest = null;
            double closestDistanceSq = Double.MAX_VALUE;

            for (PlayerEntity player : mc.world.players) {
                if (isValidPlayer(player, maxDistanceSq, ignoreTeammates)) {
                    double distanceSq = RotationUtils.distanceSqFromEyeToClosestOnAABB(player);
                    if (distanceSq < closestDistanceSq) {
                        closestDistanceSq = distanceSq;
                        closest = player;
                    }
                }
            }

            return closest;
        } else {
            return null;
        }
    }

    public static PlayerEntity getMouseOverTarget(double maxDistanceSq) {
        return getMouseOverTarget(maxDistanceSq, true);
    }

    public static PlayerEntity getMouseOverTarget(double maxDistanceSq, boolean ignoreTeammates) {
        if (mc != null && mc.crosshairTarget != null) {
            HitResult objectMouseOver = mc.crosshairTarget;
            return asValidPlayer(objectMouseOver.entity, maxDistanceSq, ignoreTeammates);
        } else {
            return null;
        }
    }

    public static PlayerEntity asValidPlayer(Entity entity, double maxDistanceSq) {
        return asValidPlayer(entity, maxDistanceSq, true);
    }

    public static PlayerEntity asValidPlayer(Entity entity, double maxDistanceSq, boolean ignoreTeammates) {
        if (!(entity instanceof PlayerEntity)) {
            return null;
        }

        PlayerEntity player = (PlayerEntity) entity;
        return isValidPlayer(player, maxDistanceSq, ignoreTeammates) ? player : null;
    }

    public static boolean isValidPlayer(PlayerEntity player, double maxDistanceSq) {
        return isValidPlayer(player, maxDistanceSq, true);
    }

    public static boolean isValidPlayer(PlayerEntity player, double maxDistanceSq, boolean ignoreTeammates) {
        return isTrackablePlayer(player, ignoreTeammates) && isWithinRange(player, maxDistanceSq);
    }

    public static boolean isTrackablePlayer(PlayerEntity player) {
        return isTrackablePlayer(player, true);
    }

    public static boolean isTrackablePlayer(PlayerEntity player, boolean ignoreTeammates) {
        if (!Utils.nullCheck() || player == null || player == mc.player || player.removed || player.deathTicks != 0) {
            return false;
        } else {
            return Utils.isFriended(player) || AntiBot.isBot(player)
                    ? false
                    : !ignoreTeammates || !Utils.isTeammate(player);
        }
    }

    /** Filter before choosing the newest entity for each UUID so a duplicate can't hide a valid player. */
    public static void collectLivingPlayers(Map<UUID, PlayerEntity> players, Predicate<PlayerEntity> include) {
        players.clear();
        for (PlayerEntity player : mc.world.players) {
            if (player == null || !player.isAlive() || player.isSpectator() || !include.test(player)) continue;
            PlayerEntity existing = players.get(player.getUuid());
            if (existing == null
                    || player.ticks < existing.ticks
                    || player.ticks == existing.ticks && player.getNetworkId() > existing.getNetworkId()) {
                players.put(player.getUuid(), player);
            }
        }
    }

    /** Up to {@code players} living, non-spectator enemies, nearest first by {@code distance}. */
    public static List<PlayerEntity> closestEnemies(int players, ToDoubleFunction<PlayerEntity> distance) {
        Map<UUID, PlayerEntity> enemiesById = new LinkedHashMap<>();
        collectLivingPlayers(enemiesById, CombatTargeting::isTrackablePlayer);
        List<PlayerEntity> enemies = new ArrayList<>(enemiesById.values());
        enemies.sort(Comparator.comparingDouble(distance));
        return new ArrayList<>(enemies.subList(0, Math.min(Math.max(players, 0), enemies.size())));
    }

    public static boolean isWithinRange(PlayerEntity player, double maxDistanceSq) {
        return player == null ? false : RotationUtils.distanceSqFromEyeToClosestOnAABB(player) <= maxDistanceSq;
    }
}
