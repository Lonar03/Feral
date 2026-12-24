package pool.party.feral.module;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import pool.party.feral.Feral;
import pool.party.feral.event.ClientRotationEvent;
import pool.party.feral.event.PostPlayerInputEvent;
import pool.party.feral.event.PreMotionEvent;
import pool.party.feral.event.PrePlayerInteractEvent;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.module.impl.client.ChatCommands;
import pool.party.feral.module.impl.client.Dial;
import pool.party.feral.module.impl.client.Gui;
import pool.party.feral.module.impl.client.Relationships;
import pool.party.feral.module.impl.client.Settings;
import pool.party.feral.module.impl.combat.AimAssist;
import pool.party.feral.module.impl.combat.AntiKnockback;
import pool.party.feral.module.impl.combat.AutoBlockAdjust;
import pool.party.feral.module.impl.combat.AutoClicker;
import pool.party.feral.module.impl.combat.Autoblock;
import pool.party.feral.module.impl.combat.ClickAssist;
import pool.party.feral.module.impl.combat.Displace;
import pool.party.feral.module.impl.combat.HitBox;
import pool.party.feral.module.impl.combat.HitSelect;
import pool.party.feral.module.impl.combat.JumpReset;
import pool.party.feral.module.impl.combat.KillAura;
import pool.party.feral.module.impl.combat.KnockbackDelay;
import pool.party.feral.module.impl.combat.Piercing;
import pool.party.feral.module.impl.combat.ProjectileAimbot;
import pool.party.feral.module.impl.combat.RawInput;
import pool.party.feral.module.impl.combat.Reach;
import pool.party.feral.module.impl.combat.Reduce;
import pool.party.feral.module.impl.combat.RodAimbot;
import pool.party.feral.module.impl.combat.SprintReset;
import pool.party.feral.module.impl.combat.TPAura;
import pool.party.feral.module.impl.combat.Velocity;
import pool.party.feral.module.impl.minigames.AutoGG;
import pool.party.feral.module.impl.minigames.AutoRequeue;
import pool.party.feral.module.impl.minigames.AutoWho;
import pool.party.feral.module.impl.minigames.BedWars;
import pool.party.feral.module.impl.minigames.BridgeInfo;
import pool.party.feral.module.impl.minigames.DuelsStats;
import pool.party.feral.module.impl.minigames.MurderMystery;
import pool.party.feral.module.impl.minigames.SkyWars;
import pool.party.feral.module.impl.minigames.SpeedBuilders;
import pool.party.feral.module.impl.minigames.SumoFences;
import pool.party.feral.module.impl.minigames.WoolWars;
import pool.party.feral.module.impl.movement.AutoStairs;
import pool.party.feral.module.impl.movement.BHop;
import pool.party.feral.module.impl.movement.Boost;
import pool.party.feral.module.impl.movement.Dolphin;
import pool.party.feral.module.impl.movement.Fly;
import pool.party.feral.module.impl.movement.InstantStop;
import pool.party.feral.module.impl.movement.InvWalk;
import pool.party.feral.module.impl.movement.Jump45;
import pool.party.feral.module.impl.movement.KeepSprint;
import pool.party.feral.module.impl.movement.LongJump;
import pool.party.feral.module.impl.movement.MovementFix;
import pool.party.feral.module.impl.movement.NoSlow;
import pool.party.feral.module.impl.movement.NullMove;
import pool.party.feral.module.impl.movement.Speed;
import pool.party.feral.module.impl.movement.Sprint;
import pool.party.feral.module.impl.movement.Stasis;
import pool.party.feral.module.impl.movement.Step;
import pool.party.feral.module.impl.movement.StopMotion;
import pool.party.feral.module.impl.movement.TargetStrafe;
import pool.party.feral.module.impl.movement.Teleport;
import pool.party.feral.module.impl.movement.Timer;
import pool.party.feral.module.impl.movement.VClip;
import pool.party.feral.module.impl.network.Backtrack;
import pool.party.feral.module.impl.network.Blink;
import pool.party.feral.module.impl.network.FakeLag;
import pool.party.feral.module.impl.network.Freeze;
import pool.party.feral.module.impl.network.LagRange;
import pool.party.feral.module.impl.network.Limbo;
import pool.party.feral.module.impl.other.AccountHider;
import pool.party.feral.module.impl.other.Anticheat;
import pool.party.feral.module.impl.other.AutoChannel;
import pool.party.feral.module.impl.other.ChatBypass;
import pool.party.feral.module.impl.other.Debug;
import pool.party.feral.module.impl.other.FakeChat;
import pool.party.feral.module.impl.other.HitParticles;
import pool.party.feral.module.impl.other.LatencyAlerts;
import pool.party.feral.module.impl.other.NickBot;
import pool.party.feral.module.impl.other.Unscramble;
import pool.party.feral.module.impl.other.ViewPackets;
import pool.party.feral.module.impl.player.AntiAFK;
import pool.party.feral.module.impl.player.AntiFireball;
import pool.party.feral.module.impl.player.AntiVoid;
import pool.party.feral.module.impl.player.AutoBlockin;
import pool.party.feral.module.impl.player.AutoJump;
import pool.party.feral.module.impl.player.AutoLadder;
import pool.party.feral.module.impl.player.AutoSwap;
import pool.party.feral.module.impl.player.AutoTool;
import pool.party.feral.module.impl.player.AutoToss;
import pool.party.feral.module.impl.player.BedAura;
import pool.party.feral.module.impl.player.BedDefense;
import pool.party.feral.module.impl.player.BridgeAssist;
import pool.party.feral.module.impl.player.ChestManager;
import pool.party.feral.module.impl.player.Clutch;
import pool.party.feral.module.impl.player.Cobweb;
import pool.party.feral.module.impl.player.DelayRemover;
import pool.party.feral.module.impl.player.FastMine;
import pool.party.feral.module.impl.player.FastPlace;
import pool.party.feral.module.impl.player.Freecam;
import pool.party.feral.module.impl.player.GhostHand;
import pool.party.feral.module.impl.player.GodBridge;
import pool.party.feral.module.impl.player.HeadHitter;
import pool.party.feral.module.impl.player.HideWindow;
import pool.party.feral.module.impl.player.IgnoreBlock;
import pool.party.feral.module.impl.player.InvManager;
import pool.party.feral.module.impl.player.KeepInventory;
import pool.party.feral.module.impl.player.NoFall;
import pool.party.feral.module.impl.player.NoRotate;
import pool.party.feral.module.impl.player.SafeWalk;
import pool.party.feral.module.impl.player.Scaffold;
import pool.party.feral.module.impl.player.ScaffoldAdjust;
import pool.party.feral.module.impl.player.Tower;
import pool.party.feral.module.impl.player.WaterBucket;
import pool.party.feral.module.impl.player.WaterDrain;
import pool.party.feral.module.impl.player.WaterHelper;
import pool.party.feral.module.impl.render.AntiDebuff;
import pool.party.feral.module.impl.render.AntiInvis;
import pool.party.feral.module.impl.render.Arrows;
import pool.party.feral.module.impl.render.BarrierVis;
import pool.party.feral.module.impl.render.BedESP;
import pool.party.feral.module.impl.render.BlockESP;
import pool.party.feral.module.impl.render.BlockOverlay;
import pool.party.feral.module.impl.render.BreakProgress;
import pool.party.feral.module.impl.render.Chams;
import pool.party.feral.module.impl.render.ChestESP;
import pool.party.feral.module.impl.render.DamageTags;
import pool.party.feral.module.impl.render.DamageTint;
import pool.party.feral.module.impl.render.ExtendCamera;
import pool.party.feral.module.impl.render.ExtraBobbing;
import pool.party.feral.module.impl.render.FallView;
import pool.party.feral.module.impl.render.Freelook;
import pool.party.feral.module.impl.render.HUD;
import pool.party.feral.module.impl.render.Holdlook;
import pool.party.feral.module.impl.render.HoloVis;
import pool.party.feral.module.impl.render.Indicators;
import pool.party.feral.module.impl.render.ItemESP;
import pool.party.feral.module.impl.render.ItemPhysics;
import pool.party.feral.module.impl.render.MobESP;
import pool.party.feral.module.impl.render.Nametags;
import pool.party.feral.module.impl.render.NoCameraClip;
import pool.party.feral.module.impl.render.NoHurtCam;
import pool.party.feral.module.impl.render.NoRender;
import pool.party.feral.module.impl.render.PlayerESP;
import pool.party.feral.module.impl.render.PotionHUD;
import pool.party.feral.module.impl.render.Radar;
import pool.party.feral.module.impl.render.Saturation;
import pool.party.feral.module.impl.render.TNTTimer;
import pool.party.feral.module.impl.render.TargetHUD;
import pool.party.feral.module.impl.render.TeamHUD;
import pool.party.feral.module.impl.render.Tracers;
import pool.party.feral.module.impl.render.Trajectories;
import pool.party.feral.module.impl.render.Xray;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.module.impl.world.GhostBlock;
import pool.party.feral.module.impl.world.Weather;
import pool.party.feral.module.impl.zombies.AutoWrath;
import pool.party.feral.module.impl.zombies.BossTracker;
import pool.party.feral.module.impl.zombies.EasterEggs;
import pool.party.feral.module.impl.zombies.EasyRevive;
import pool.party.feral.module.impl.zombies.FivePlayerLobby;
import pool.party.feral.module.impl.zombies.GBMap;
import pool.party.feral.module.impl.zombies.GunAimbot;
import pool.party.feral.module.impl.zombies.NoReload;
import pool.party.feral.module.impl.zombies.QuickSwitch;
import pool.party.feral.script.Manager;
import pool.party.feral.utility.font.FeralFontRenderer;

public class ModuleManager {
    public static List<Module> modules = new ArrayList<>();
    public static List<Module> organizedModules = Collections.synchronizedList(new ArrayList<>());
    private static final Map<String, Module> modulesByName = new HashMap<>();
    private static final Map<String, Module> modulesByNormalizedName = new HashMap<>();
    private static final Map<Class<?>, Module> modulesByClass = new HashMap<>();
    public static AccountHider accountHider;
    public static NickBot nickBot;
    public static FastPlace fastPlace;
    public static MurderMystery murderMystery;
    public static InvWalk invWalk;
    public static SkyWars skyWars;
    public static AntiFireball antiFireball;
    public static AntiVoid antiVoid;
    public static AutoToss autoToss;
    public static ProjectileAimbot projectileAimbot;
    public static BedAura bedAura;
    public static BedDefense bedDefense;
    public static WaterHelper waterHelper;
    public static GodBridge godBridge;
    public static ScaffoldAdjust scaffoldAdjust;
    public static FastMine fastMine;
    public static Unscramble unscramble;
    public static BarrierVis barrierVis;
    public static HoloVis holoVis;
    public static NoRender noRender;
    public static IgnoreBlock ignoreBlock;
    public static KeepInventory keepInventory;
    public static GhostBlock ghostBlock;
    public static GunAimbot gunAimbot;
    public static AutoWrath autoWrath;
    public static BossTracker bossTracker;
    public static EasyRevive easyRevive;
    public static FivePlayerLobby fivePlayerLobby;
    public static GBMap gbMap;
    public static NoReload noReload;
    public static QuickSwitch quickSwitch;
    public static AimAssist aimAssist;
    public static MovementFix movementFix;
    public static LongJump longJump;
    public static Speed speed;
    public static AntiBot antiBot;
    public static NoSlow noSlow;
    public static KillAura killAura;
    public static AutoClicker autoClicker;
    public static HitSelect hitSelect;
    public static KnockbackDelay knockbackDelay;
    public static HitBox hitBox;
    public static Reach reach;
    public static NoRotate noRotate;
    public static BlockESP blockESP;
    public static BedESP bedESP;
    public static Blink blink;
    public static Freeze freeze;
    public static Chams chams;
    public static HUD hud;
    public static PotionHUD potionHUD;
    public static Timer timer;
    public static Fly fly;
    public static SprintReset sprintReset;
    public static AutoBlockAdjust autoBlockAdjust;
    public static Velocity velocity;
    public static AntiDebuff antiDebuff;
    public static TargetHUD targetHUD;
    public static NoFall noFall;
    public static PlayerESP playerESP;
    public static MobESP mobESP;
    public static Reduce reduce;
    public static SafeWalk safeWalk;
    public static KeepSprint keepSprint;
    public static Piercing piercing;
    public static GhostHand ghostHand;
    public static AntiKnockback antiKnockback;
    public static ExtendCamera extendCamera;
    public static Freelook freelook;
    public static Manager scriptManager;
    public static InvManager inventory;
    public static NoCameraClip noCameraClip;
    public static BedWars bedwars;
    public static BHop bHop;
    public static Step step;
    public static NoHurtCam noHurtCam;
    public static AutoTool autoTool;
    public static Backtrack backtrack;
    public static AutoSwap autoSwap;
    public static Sprint sprint;
    public static TargetStrafe targetStrafe;
    public static Weather weather;
    public static ChatCommands chatCommands;
    public static Dial dial;
    public static AutoBlockin autoBlockin;
    public static Relationships relationships;
    public static HideWindow hideWindow;
    public static Displace displace;
    public static Debug debug;

    public void register() {
        this.addModule(chatCommands = new ChatCommands());
        this.addModule(new Gui());
        this.addModule(new Settings());
        this.addModule(dial = new Dial());
        this.addModule(relationships = new Relationships());
        if (Feral.playerRelationsManager == null || Feral.playerRelationsManager.isActive()) {
            relationships.enable();
        }

        this.addModule(aimAssist = new AimAssist());
        this.addModule(projectileAimbot = new ProjectileAimbot());
        this.addModule(antiKnockback = new AntiKnockback());
        this.addModule(autoClicker = new AutoClicker());
        this.addModule(new Autoblock());
        this.addModule(autoBlockAdjust = new AutoBlockAdjust());
        this.addModule(autoBlockin = new AutoBlockin());
        this.addModule(new ClickAssist());
        this.addModule(displace = new Displace());
        this.addModule(hitSelect = new HitSelect());
        this.addModule(hitBox = new HitBox());
        this.addModule(new JumpReset());
        this.addModule(killAura = new KillAura());
        this.addModule(knockbackDelay = new KnockbackDelay());
        this.addModule(new LagRange());
        this.addModule(piercing = new Piercing());
        this.addModule(ghostHand = new GhostHand());
        this.addModule(new RawInput());
        this.addModule(reach = new Reach());
        this.addModule(reduce = new Reduce());
        this.addModule(new RodAimbot());
        this.addModule(sprintReset = new SprintReset());
        this.addModule(new TPAura());
        this.addModule(velocity = new Velocity());
        this.addModule(new Limbo());
        this.addModule(backtrack = new Backtrack());
        this.addModule(new ExtraBobbing());
        this.addModule(new AutoRequeue());
        this.addModule(new AutoWho());
        this.addModule(bedwars = new BedWars());
        this.addModule(new BridgeInfo());
        this.addModule(new DuelsStats());
        this.addModule(murderMystery = new MurderMystery());
        this.addModule(skyWars = new SkyWars());
        this.addModule(new SpeedBuilders());
        this.addModule(new SumoFences());
        this.addModule(new WoolWars());
        this.addModule(new AutoStairs());
        this.addModule(bHop = new BHop());
        this.addModule(step = new Step());
        this.addModule(movementFix = new MovementFix());
        this.addModule(new Boost());
        this.addModule(new Dolphin());
        this.addModule(fly = new Fly());
        this.addModule(invWalk = new InvWalk());
        this.addModule(keepSprint = new KeepSprint());
        this.addModule(longJump = new LongJump());
        this.addModule(noSlow = new NoSlow());
        this.addModule(new NullMove());
        this.addModule(speed = new Speed());
        this.addModule(sprint = new Sprint());
        this.addModule(new Stasis());
        this.addModule(new StopMotion());
        this.addModule(new InstantStop());
        this.addModule(targetStrafe = new TargetStrafe());
        this.addModule(new Teleport());
        this.addModule(timer = new Timer());
        this.addModule(new VClip());
        this.addModule(new Anticheat());
        this.addModule(new ChatBypass());
        this.addModule(new FakeChat());
        this.addModule(new LatencyAlerts());
        this.addModule(debug = new Debug());
        this.addModule(accountHider = new AccountHider());
        this.addModule(new AutoChannel());
        this.addModule(nickBot = new NickBot());
        this.addModule(new AutoGG());
        this.addModule(new AntiInvis());
        this.addModule(new ViewPackets());
        this.addModule(new AntiAFK());
        this.addModule(antiFireball = new AntiFireball());
        this.addModule(antiVoid = new AntiVoid());
        this.addModule(new WaterDrain());
        this.addModule(waterHelper = new WaterHelper());
        this.addModule(new AutoJump());
        this.addModule(new AutoLadder());
        this.addModule(autoSwap = new AutoSwap());
        this.addModule(new BridgeAssist());
        this.addModule(godBridge = new GodBridge());
        this.addModule(new ChestManager());
        this.addModule(new Clutch());
        this.addModule(autoTool = new AutoTool());
        this.addModule(bedAura = new BedAura());
        this.addModule(blink = new Blink());
        this.addModule(new DelayRemover());
        this.addModule(fastMine = new FastMine());
        this.addModule(fastPlace = new FastPlace());
        this.addModule(new FakeLag());
        this.addModule(freeze = new Freeze());
        this.addModule(new Freecam());
        this.addModule(hideWindow = new HideWindow());
        this.addModule(inventory = new InvManager());
        this.addModule(noFall = new NoFall());
        this.addModule(autoToss = new AutoToss());
        this.addModule(noRotate = new NoRotate());
        this.addModule(new Jump45());
        this.addModule(safeWalk = new SafeWalk());
        this.addModule(new WaterBucket());
        this.addModule(new pool.party.feral.utility.profile.Manager());
        this.addModule(antiDebuff = new AntiDebuff());
        this.addModule(unscramble = new Unscramble());
        this.addModule(new Arrows());
        this.addModule(bedESP = new BedESP());
        this.addModule(blockESP = new BlockESP());
        this.addModule(new BlockOverlay());
        this.addModule(new BreakProgress());
        this.addModule(chams = new Chams());
        this.addModule(new DamageTint());
        this.addModule(new DamageTags());
        this.addModule(new HitParticles());
        this.addModule(new ChestESP());
        this.addModule(extendCamera = new ExtendCamera());
        this.addModule(freelook = new Freelook());
        this.addModule(new FallView());
        this.addModule(new Holdlook());
        this.addModule(hud = new HUD());
        this.addModule(new Indicators());
        this.addModule(new ItemESP());
        this.addModule(new ItemPhysics());
        this.addModule(mobESP = new MobESP());
        this.addModule(new Tower());
        this.addModule(new Scaffold());
        this.addModule(scaffoldAdjust = new ScaffoldAdjust());
        this.addModule(new HeadHitter());
        this.addModule(bedDefense = new BedDefense());
        this.addModule(new Cobweb());
        this.addModule(new Nametags());
        this.addModule(noCameraClip = new NoCameraClip());
        this.addModule(noHurtCam = new NoHurtCam());
        this.addModule(playerESP = new PlayerESP());
        this.addModule(potionHUD = new PotionHUD());
        this.addModule(new Radar());
        this.addModule(new Saturation());
        this.addModule(targetHUD = new TargetHUD());
        this.addModule(new TeamHUD());
        this.addModule(new Trajectories());
        this.addModule(new TNTTimer());
        this.addModule(new Tracers());
        this.addModule(new Xray());
        this.addModule(antiBot = new AntiBot());
        this.addModule(weather = new Weather());
        this.addModule(scriptManager = new Manager());
        this.addModule(barrierVis = new BarrierVis());
        this.addModule(holoVis = new HoloVis());
        this.addModule(noRender = new NoRender());
        this.addModule(ignoreBlock = new IgnoreBlock());
        this.addModule(keepInventory = new KeepInventory());
        this.addModule(ghostBlock = new GhostBlock());
        this.addModule(new pool.party.feral.module.impl.client.Keystrokes());
        this.addModule(gunAimbot = new GunAimbot());
        this.addModule(autoWrath = new AutoWrath());
        this.addModule(bossTracker = new BossTracker());
        this.addModule(easyRevive = new EasyRevive());
        // FivePlayerLobby is a work in progress; re-enable registration when it is ready.
        // this.addModule(fivePlayerLobby = new FivePlayerLobby());
        this.addModule(gbMap = new GBMap());
        this.addModule(new EasterEggs());
        this.addModule(noReload = new NoReload());
        this.addModule(quickSwitch = new QuickSwitch());
        movementFix.enable();
        antiBot.enable();
        modules.sort(Comparator.comparing(Module::getName));
    }

    public void addModule(Module module) {
        modules.add(module);
        modulesByName.put(module.getName(), module);
        modulesByNormalizedName.put(normalizeModuleName(module.getName()), module);
        modulesByClass.put(module.getClass(), module);
    }

    public List<Module> getModules() {
        return modules;
    }

    public List<Module> inCategory(Module.category category) {
        ArrayList<Module> categoryModules = new ArrayList<>();

        for (Module module : this.getModules()) {
            if (module.moduleCategory().equals(category)) {
                categoryModules.add(module);
            }
        }

        return categoryModules;
    }

    public static boolean antiVoidUsingItems() {
        return antiVoid != null && antiVoid.usingItems();
    }

    // Resolve once at registration. Only pause actions that can skip a whole callback;
    // modules that need to release a target or reset a queued placement still run.
    public static BooleanSupplier pauseCondition(Object owner, Class<?> event) {
        boolean competes;
        if (event == PrePlayerInteractEvent.class) {
            // AutoSwap still handles cleanup while disabled.
            if (owner instanceof AutoSwap) return () -> antiVoidUsingItems() && ((AutoSwap) owner).isEnabled();
            competes = owner instanceof AutoTool;
        } else if (event == PreUpdateEvent.class) {
            competes = owner instanceof AntiAFK || owner instanceof WaterBucket || owner instanceof Scaffold;
        } else if (event == ClientRotationEvent.class) {
            competes = owner instanceof BedAura || owner instanceof WaterBucket;
        } else {
            competes =
                    owner instanceof Scaffold && (event == PostPlayerInputEvent.class || event == PreMotionEvent.class);
        }
        return competes ? ModuleManager::antiVoidUsingItems : null;
    }

    public static boolean automationOwnsInventory() {
        return autoToss != null && autoToss.ownsInventory()
                || antiVoid != null && antiVoid.ownsInventory()
                || noReload != null && noReload.ownsInventory();
    }

    public static Module getModule(String moduleName) {
        Module module = modulesByName.get(moduleName);
        if (module == null) {
            String normalized = normalizeModuleName(moduleName);
            module = modulesByNormalizedName.get(RENAMED_MODULES.getOrDefault(normalized, normalized));
        }
        return module;
    }

    /** Old module names (normalized) to their current ones, so saved profiles, Dial slices and scripts keep working. */
    private static final Map<String, String> RENAMED_MODULES = new HashMap<>();

    static {
        RENAMED_MODULES.put("autoaim", "projectileaimbot");
        RENAMED_MODULES.put("aimbot", "gunaimbot");
    }

    public static Module getModule(Class<?> clazz) {
        return modulesByClass.get(clazz);
    }

    public static void sort() {
        if (HUD.alphabeticalSort.isToggled()) {
            organizedModules.sort(Comparator.comparing(Module::getNameInHud));
        } else {
            FeralFontRenderer hudFont = HUD.getHudFontRenderer();
            // Measure every module once instead of on every comparison.
            Map<Module, Integer> widths = new HashMap<>();
            organizedModules.sort((o1, o2) -> Integer.compare(
                    widths.computeIfAbsent(o2, module -> hudFont.getStringWidth(HUD.getHudRenderText(module))),
                    widths.computeIfAbsent(o1, module -> hudFont.getStringWidth(HUD.getHudRenderText(module)))));
        }
    }

    private static String normalizeModuleName(String moduleName) {
        if (moduleName == null) {
            return "";
        }

        StringBuilder normalized = new StringBuilder(moduleName.length());

        for (int i = 0; i < moduleName.length(); i++) {
            char character = moduleName.charAt(i);
            if (Character.isLetterOrDigit(character)) {
                normalized.append(Character.toLowerCase(character));
            }
        }

        return normalized.toString();
    }
}
