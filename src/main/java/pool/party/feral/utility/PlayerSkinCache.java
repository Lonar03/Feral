package pool.party.feral.utility;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.mojang.authlib.Agent;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.GameProfileRepository;
import com.mojang.authlib.ProfileLookupCallback;
import com.mojang.authlib.minecraft.MinecraftProfileTexture;
import com.mojang.authlib.minecraft.MinecraftProfileTexture.Type;
import com.mojang.authlib.yggdrasil.YggdrasilAuthenticationService;
import java.net.Proxy;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.PlayerInfo;
import net.minecraft.client.resource.skin.DefaultSkinUtils;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.resource.Identifier;
import pool.party.feral.Feral;

public class PlayerSkinCache {
    private static final int MAX_ENTRIES = 1024;
    private static final int MAX_PENDING = 64;
    private static final Cache<String, Identifier> SKINS =
            CacheBuilder.newBuilder().maximumSize(MAX_ENTRIES).build();
    private static final Cache<String, UUID> UUIDS =
            CacheBuilder.newBuilder().maximumSize(MAX_ENTRIES).build();
    private static final Cache<String, Boolean> LOOKUP_FAILED = CacheBuilder.newBuilder()
            .maximumSize(MAX_ENTRIES)
            .expireAfterWrite(30, TimeUnit.MINUTES)
            .build();
    private static final Set<String> LOOKUP_IN_FLIGHT = new HashSet<>();
    private static final GameProfileRepository PROFILE_REPOSITORY =
            new YggdrasilAuthenticationService(Proxy.NO_PROXY, UUID.randomUUID().toString()).createProfileRepository();
    private static final ExecutorService LOOKUP_EXECUTOR = Executors.newFixedThreadPool(3);

    private PlayerSkinCache() {}

    public static Identifier getSkin(String username, PlayerInfo playerInfo) {
        String normalized = username == null ? "" : username.trim().toLowerCase();
        if (normalized.isEmpty()) {
            return DefaultSkinUtils.getDefaultSkin(PlayerEntity.getUuidForOffline("Steve"));
        }

        if (playerInfo != null && playerInfo.getProfile() != null) {
            rememberProfile(normalized, playerInfo.getProfile());
            Identifier location = playerInfo.getSkinTexture();
            if (location != null) {
                SKINS.put(normalized, location);
                return location;
            }
        }

        Identifier cached = SKINS.getIfPresent(normalized);
        if (cached != null) return cached;

        // Both admission and completion run on the client thread. Full queues retry on a later frame.
        if (LOOKUP_IN_FLIGHT.size() < MAX_PENDING
                && LOOKUP_FAILED.getIfPresent(normalized) == null
                && LOOKUP_IN_FLIGHT.add(normalized)) {
            LOOKUP_EXECUTOR.execute(() -> requestSkin(normalized, username));
        }

        UUID fallbackUuid = UUIDS.getIfPresent(normalized);
        if (fallbackUuid == null) {
            fallbackUuid = PlayerEntity.getUuidForOffline(username);
            UUIDS.put(normalized, fallbackUuid);
        }
        return DefaultSkinUtils.getDefaultSkin(fallbackUuid);
    }

    private static void rememberProfile(String normalized, GameProfile profile) {
        if (profile.getId() != null) UUIDS.put(normalized, profile.getId());
        if (profile.getName() != null && Feral.playerRelationsManager != null) {
            Feral.playerRelationsManager.refreshDisplayName(profile.getName());
        }
    }

    private static void requestSkin(String normalized, String username) {
        Minecraft minecraft = Minecraft.getInstance();
        try {
            final GameProfile[] holder = new GameProfile[1];
            PROFILE_REPOSITORY.findProfilesByNames(
                    new String[] {username}, Agent.MINECRAFT, new ProfileLookupCallback() {
                        public void onProfileLookupSucceeded(GameProfile profile) {
                            holder[0] = profile;
                        }

                        public void onProfileLookupFailed(GameProfile profile, Exception exception) {}
                    });
            GameProfile profile =
                    holder[0] == null ? null : minecraft.getSessionService().fillProfileProperties(holder[0], false);
            Map<Type, MinecraftProfileTexture> textures =
                    profile == null ? null : minecraft.getSkinManager().getTextures(profile);
            MinecraftProfileTexture skin = textures == null ? null : textures.get(Type.SKIN);
            minecraft.executeTask(() -> finishLookup(normalized, profile, skin));
        } catch (Exception ignored) {
            minecraft.executeTask(() -> finishLookup(normalized, null, null));
        }
    }

    private static void finishLookup(String normalized, GameProfile profile, MinecraftProfileTexture texture) {
        try {
            if (profile != null) rememberProfile(normalized, profile);
            Identifier location = texture == null
                    ? null
                    : Minecraft.getInstance().getSkinManager().register(texture, Type.SKIN);
            if (location != null) {
                SKINS.put(normalized, location);
            } else {
                LOOKUP_FAILED.put(normalized, true);
            }
        } finally {
            LOOKUP_IN_FLIGHT.remove(normalized);
        }
    }
}
