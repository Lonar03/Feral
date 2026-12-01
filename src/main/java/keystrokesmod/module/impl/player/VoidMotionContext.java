package keystrokesmod.module.impl.player;

import io.netty.buffer.Unpooled;
import java.util.Locale;
import java.util.Objects;
import keystrokesmod.event.GameTickEvent;
import keystrokesmod.event.GuiUpdateEvent;
import keystrokesmod.event.NoEventPacketEvent;
import keystrokesmod.event.PlayerTeleportEvent;
import keystrokesmod.event.PostUpdateEvent;
import keystrokesmod.event.ReceivePacketEvent;
import keystrokesmod.event.SendPacketEvent;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.platform.ornithe.ForgeEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.gui.screen.game.inventory.InventoryMenuScreen;
import net.minecraft.client.gui.screen.game.inventory.PlayerInventoryScreen;
import net.minecraft.client.network.handler.ClientPlayNetworkHandler;
import net.minecraft.client.options.ServerListEntry;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.ArmorStandEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.ClientStatusC2SPacket;
import net.minecraft.network.packet.c2s.play.CloseInventoryMenuC2SPacket;
import net.minecraft.network.packet.c2s.play.CustomPayloadC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.s2c.play.CloseInventoryMenuS2CPacket;
import net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket;
import net.minecraft.network.packet.s2c.play.LoginS2CPacket;
import net.minecraft.network.packet.s2c.play.OpenInventoryMenuS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerAbilitiesS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerMoveS2CPacket;
import net.minecraft.network.packet.s2c.play.ScoreboardObjectiveS2CPacket;
import net.minecraft.network.packet.s2c.play.TabListS2CPacket;
import net.minecraft.network.packet.s2c.play.TeamS2CPacket;
import net.minecraft.text.StringUtils;
import net.minecraft.world.World;

/** Connection and grounded position state needed even when Void Motion Stop is disabled. */
final class VoidMotionContext {
    static final VoidMotionContext INSTANCE = new VoidMotionContext();

    private VoidMotionContext() {}

    private enum Server {
        OTHER,
        HYPIXEL,
        REWOUND,
        MINEPLEX,
        MINEMEN
    }

    private static final Minecraft mc = Minecraft.getInstance();
    private Server server = Server.OTHER;
    private ServerListEntry serverEntry;
    private String address = "", serverIp, version, motd, game = "UNKNOWN_GAME";
    private Boolean lobby;
    private boolean allowFlying, mineplexLobby, mineplexInGame, inventoryOpen, serverGui, hadWorld;
    private boolean nearSpawn, inSpawn;
    private Integer spawnHeight;
    private int spawnMarker;
    private long locationAt, spawnAt;
    private LocalClientPlayerEntity groundPlayer;
    private World groundWorld;
    private double lastGroundY;

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.FIRST)
    public void onPlayerUpdate(PostUpdateEvent event) {
        if (this.groundPlayer != mc.player || this.groundWorld != mc.world) {
            this.groundPlayer = mc.player;
            this.groundWorld = mc.world;
            this.lastGroundY = 0;
        }
        if (mc.player != null && mc.player.onGround) this.lastGroundY = mc.player.y;
    }

    double lastGroundY(LocalClientPlayerEntity player) {
        return this.groundPlayer == player && this.groundWorld == mc.world ? this.lastGroundY : 0;
    }

    private void reset() {
        game = "UNKNOWN_GAME";
        lobby = null;
        allowFlying = mineplexLobby = mineplexInGame = inventoryOpen = serverGui = false;
        locationAt = spawnAt = System.currentTimeMillis();
        nearSpawn = false;
        inSpawn = true;
        spawnHeight = null;
        spawnMarker = -1;
    }

    private static boolean domain(String host, String domain) {
        int port = host.indexOf(':');
        if (port >= 0) host = host.substring(0, port);
        return host.equals(domain)
                || host.equals(domain + ".")
                || host.endsWith("." + domain)
                || host.endsWith("." + domain + ".");
    }

    private void connection() {
        ServerListEntry entry = mc.isSingleplayer() ? null : mc.getCurrentServerEntry();
        if (entry == serverEntry
                && (entry == null
                        || Objects.equals(entry.ip, serverIp)
                                && Objects.equals(entry.version, version)
                                && Objects.equals(entry.motd, motd))) return;
        serverEntry = entry;
        serverIp = entry == null ? null : entry.ip;
        version = entry == null ? null : entry.version;
        motd = entry == null ? null : entry.motd;
        String host = serverIp == null ? "" : serverIp.toLowerCase(Locale.ROOT);
        if (!host.equals(address)) {
            address = host;
            reset();
        }
        server = Server.OTHER;
        if (domain(host, "hypixel.net")
                || domain(host, "hypixel.io")
                || domain(host, "liquidproxy.net")
                        && version != null
                        && version.matches("Requires MC 1\\.8 / 1\\.\\d{2}")) server = Server.HYPIXEL;
        else if (domain(host, "rewound.cc")) server = Server.REWOUND;
        else if (domain(host, "mineplex.com")) server = Server.MINEPLEX;
        else if (domain(host, "minemen.club")
                || domain(host, "mineman.club")
                || domain(host, "liquidproxy.net")
                        && motd != null
                        && motd.trim().startsWith("§d§lMinemen Club")) server = Server.MINEMEN;
    }

    synchronized boolean antiVoidTrackerIgnore() {
        return server == Server.HYPIXEL
                        && "THE_HYPIXEL_PIT".equals(game)
                        && (nearSpawn || System.currentTimeMillis() - locationAt < 1500)
                || server == Server.REWOUND && (Boolean.TRUE.equals(lobby) || allowFlying);
    }

    synchronized boolean antiVoidFeatureAllowed() {
        connection();
        if (server == Server.HYPIXEL) return lobby == null || "HOUSING".equals(game);
        if (server == Server.MINEPLEX) return mineplexLobby;
        return server != Server.MINEMEN;
    }

    synchronized boolean isServerGui() {
        return serverGui && !(ModuleManager.invmove != null && ModuleManager.invmove.canInteractInServerGui());
    }

    @ForgeEvents.SubscribeEvent
    public synchronized void onGuiSample(GuiUpdateEvent.Sample event) {
        serverGui = inventoryOpen
                || event.screen instanceof InventoryMenuScreen && !(event.screen instanceof PlayerInventoryScreen);
    }

    @ForgeEvents.SubscribeEvent
    public synchronized void onGuiUpdate(GuiUpdateEvent event) {
        if (!event.opened) serverGui = false;
    }

    @ForgeEvents.SubscribeEvent
    public synchronized void onCorrection(PlayerTeleportEvent.Applying event) {
        if (!event.terrainReady) inventoryOpen = false;
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldUnload(ForgeEvents.WorldEvent.Unload event) {
        if (event.world == this.groundWorld) {
            this.groundPlayer = null;
            this.groundWorld = null;
        }
    }

    @ForgeEvents.SubscribeEvent
    public synchronized void onDisconnect(ForgeEvents.FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        reset();
        serverEntry = null;
        address = "";
        server = Server.OTHER;
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.FIRST)
    public synchronized void onTick(GameTickEvent event) {
        connection();
        if (hadWorld && mc.world == null) reset();
        hadWorld = mc.world != null;
        if (!hadWorld || mc.player == null) inventoryOpen = serverGui = false;
    }

    private void findSpawn() {
        if (spawnHeight != null) return;
        for (Entity entity : mc.world.entities) {
            if (!(entity instanceof ArmorStandEntity) || !entity.getName().startsWith("§2§l")) continue;
            for (PlayerEntity player : mc.world.players) {
                if (player.x == entity.x && player.z == entity.z && player.y - entity.y == -.28125) {
                    spawnMarker = entity.getNetworkId();
                    spawnHeight = (int) entity.y - 1;
                    return;
                }
            }
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LAST)
    public void onSend(SendPacketEvent event) {
        outbound(event.getPacket());
    }

    @ForgeEvents.SubscribeEvent
    public void onSendNoEvent(NoEventPacketEvent event) {
        outbound(event.getPacket());
    }

    private synchronized void outbound(Packet<?> packet) {
        connection();
        if (packet instanceof ClientStatusC2SPacket
                && ((ClientStatusC2SPacket) packet).getStatus()
                        == ClientStatusC2SPacket.Status.OPEN_INVENTORY_ACHIEVEMENT) inventoryOpen = true;
        else if (packet instanceof CloseInventoryMenuC2SPacket) inventoryOpen = false;
        if (server == Server.HYPIXEL
                && "THE_HYPIXEL_PIT".equals(game)
                && packet instanceof PlayerMoveC2SPacket
                && ((PlayerMoveC2SPacket) packet).hasPos()
                && inSpawn
                && mc.world != null
                && mc.player != null) {
            findSpawn();
            if (spawnHeight != null
                    && System.currentTimeMillis() - spawnAt >= 1200
                    && ((PlayerMoveC2SPacket) packet).getMinY() <= spawnHeight - 7) inSpawn = false;
            Entity marker = mc.world.getEntity(spawnMarker);
            nearSpawn = inSpawn && marker != null && mc.player.squaredDistanceTo(marker) <= 4096;
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.FIRST, receiveCanceled = true)
    public void onReceive(ReceivePacketEvent event) {
        boolean registerRewound = false;
        synchronized (this) {
            connection();
            Packet<?> packet = event.getPacket();
            if (packet instanceof LoginS2CPacket) {
                reset();
                return;
            }
            if (packet instanceof OpenInventoryMenuS2CPacket || packet instanceof CloseInventoryMenuS2CPacket)
                inventoryOpen = false;
            if (server == Server.HYPIXEL) hypixelPacket(packet);
            else if (server == Server.REWOUND) {
                registerRewound = packet instanceof CustomPayloadS2CPacket
                        && "rewound:hello".equals(((CustomPayloadS2CPacket) packet).getChannel());
                rewoundPacket(packet);
            } else if (server == Server.MINEPLEX && packet instanceof TabListS2CPacket && !mineplexInGame) {
                TabListS2CPacket tab = (TabListS2CPacket) packet;
                if (tab.getHeader() == null) return;
                String title =
                        StringUtils.stripFormatting(tab.getHeader().getString()).trim();
                mineplexLobby = title.startsWith("Mineplex Network") || "Lobby".equalsIgnoreCase(title);
                if (!mineplexLobby
                        && ("|block hunt|cake wars|castle siege|champions|dragons|dragon escape|evolution|jump rope|micro battle|mine-strike|one in the quiver|skywars|snake|speed builders|spleef|super paintball|survival games|the bridges|turf wars|")
                                .contains("|" + title.toLowerCase(Locale.ROOT) + "|")) mineplexInGame = true;
            }
        }
        if (registerRewound) {
            ClientPlayNetworkHandler handler = mc.getNetworkHandler();
            mc.executeTask(() -> {
                if (handler == null || mc.getNetworkHandler() != handler) return;
                PacketByteBuf out = new PacketByteBuf(Unpooled.buffer());
                out.writeByte(1);
                out.writeVarInt(4);
                for (String channel : new String[] {
                    "rewound:location", "rewound:game_start", "rewound:game_finish", "rewound:game_rejoin"
                }) {
                    out.writeString(channel);
                    out.writeVarInt(1);
                }
                handler.sendPacket(new CustomPayloadC2SPacket("rewound:register", out));
            });
        }
    }

    @ForgeEvents.SubscribeEvent
    public synchronized void onInventoryApplied(ReceivePacketEvent.InventoryApplied event) {
        if (server != Server.HYPIXEL
                || lobby != null
                || event.packet.getMenuId() != 0
                || mc.player == null
                || !("MEGA_WALLS".equals(game) || "THE_TNT_GAMES".equals(game) || "DUELS".equals(game))) return;
        for (int slot = 0; slot < 9; slot++) {
            ItemStack stack = mc.player.inventory.getItem(slot);
            if (stack != null && !stack.getHoverName().contains("§")
                    || slot == 0 && (stack == null || stack.getItem() != Items.COMPASS)
                    || slot == 1 && (stack == null || stack.getItem() != Items.SKULL)
                    || slot == 7 && (stack == null || stack.getItem() != Items.DYE)
                    || slot == 8 && (stack == null || stack.getItem() != Items.NETHER_STAR)) {
                lobby = false;
                return;
            }
        }
        lobby = true;
    }

    private void hypixelPacket(Packet<?> packet) {
        if (packet instanceof ScoreboardObjectiveS2CPacket && ("UNKNOWN_GAME".equals(game) || "DUELS".equals(game))) {
            String title = ((ScoreboardObjectiveS2CPacket) packet).getDisplayName();
            if (title == null) return;
            String next = StringUtils.stripFormatting(title).replace(' ', '_');
            if ("PLOTTING".equalsIgnoreCase(next)) next = "HOUSING";
            if (("|BUILD_BATTLE|UHC_CHAMPIONS|HOUSING|WOOL_WARS|BLITZ_SG|MURDER_MYSTERY|SKYWARS|BED_WARS|"
                            + "BED_WARS_PRACTICE|REPLAY|ATLAS|CAPTURE_THE_WOOL|THE_HYPIXEL_PIT|DUELS|GRINCH_SIMULATOR|"
                            + "HALLOWEEN_SIMULATOR|EASTER_SIMULATOR|SCUBA_SIMULATOR|TNT_TAG|TNT_RUN|THE_TNT_GAMES|"
                            + "MINI_WALLS|MEGA_WALLS|SHEEP_WARS|SKYBLOCK|FARM_HUNT|PIXEL_PARTY|WARLORDS|GUESS_THE_BUILD|"
                            + "PROTOTYPE|ZOMBIES|HIDE_AND_SEEK|SPEED_BUILDERS|COPS_AND_CRIMS|DISASTERS|MAIN_LOBBY|")
                    .contains("|" + next + "|")) {
                if (!game.equals(next)) {
                    game = next;
                    locationAt = spawnAt = System.currentTimeMillis();
                    spawnHeight = null;
                    spawnMarker = -1;
                    nearSpawn = false;
                    inSpawn = true;
                    if ("THE_HYPIXEL_PIT".equals(next) || "CAPTURE_THE_WOOL".equals(next)) lobby = false;
                }
            }
        } else if (packet instanceof TeamS2CPacket && lobby == null) {
            TeamS2CPacket team = (TeamS2CPacket) packet;
            if (team.getColor() == 15
                    && team.getFlags() == 3
                    && (team.getMembers() == null || team.getMembers().isEmpty())
                    && team.getName().startsWith("team_")) {
                String prefix = team.getPrefix().trim();
                if ((prefix.contains("/24 ")
                                || prefix.contains("/25 ")
                                || prefix.contains("/26 ")
                                || prefix.contains("/27 "))
                        && prefix.chars().filter(c -> c == '/').count() >= 2) {
                    String id = StringUtils.stripFormatting(prefix.substring(prefix.lastIndexOf(' ') + 1));
                    if (!id.isEmpty()) lobby = id.charAt(0) == 'L';
                }
            }
        } else if (packet instanceof PlayerMoveS2CPacket && "THE_HYPIXEL_PIT".equals(game)) {
            PlayerMoveS2CPacket move = (PlayerMoveS2CPacket) packet;
            if (move.getRelativeArgs().contains(PlayerMoveS2CPacket.Argument.Y)) return;
            if (mc.world != null && mc.player != null) findSpawn();
            if (spawnHeight != null && move.getY() >= spawnHeight - 5 && move.getY() <= spawnHeight + 4.5) {
                nearSpawn = inSpawn = true;
                spawnAt = System.currentTimeMillis();
            }
        }
    }

    private void rewoundPacket(Packet<?> packet) {
        if (packet instanceof PlayerAbilitiesS2CPacket && Boolean.FALSE.equals(lobby)) {
            allowFlying = ((PlayerAbilitiesS2CPacket) packet).allowsFlying();
        } else if (packet instanceof CustomPayloadS2CPacket) {
            CustomPayloadS2CPacket payload = (CustomPayloadS2CPacket) packet;
            if ("rewound:hello".equals(payload.getChannel())) {
                game = "UNKNOWN_GAME";
                lobby = null;
                allowFlying = false;
            } else if ("rewound:location".equals(payload.getChannel())) {
                PacketByteBuf data = payload.getData();
                int index = data.readerIndex();
                try {
                    if (!data.readBoolean() || data.readVarInt() != 1) return;
                    data.readString(32767);
                    String next = optional(data), lobbyName = optional(data), mode = optional(data);
                    optional(data);
                    String normalized = next == null
                            ? "UNKNOWN_GAME"
                            : StringUtils.stripFormatting(next)
                                    .replace(' ', '_')
                                    .toUpperCase(Locale.ROOT);
                    if ("BLITZ".equalsIgnoreCase(next)) normalized = "SURVIVAL_GAMES";
                    if (!("|MAIN|SKYWARS|BEDWARS|PIT|DUELS|SURVIVAL_GAMES|REPLAY|").contains("|" + normalized + "|"))
                        normalized = "UNKNOWN_GAME";
                    if (!game.equals(normalized)) {
                        game = normalized;
                        allowFlying = false;
                        if ("MAIN".equals(game)) lobby = true;
                        else if ("PIT".equals(game) || "REPLAY".equals(game)) lobby = false;
                    }
                    if (mode != null) lobby = false;
                    else if (lobbyName != null) lobby = true;
                } catch (RuntimeException ignored) {
                    // Malformed payloads must not disrupt packet handling.
                } finally {
                    data.readerIndex(index);
                }
            }
        }
    }

    private static String optional(PacketByteBuf data) {
        return data.readBoolean() ? data.readString(32767) : null;
    }
}
