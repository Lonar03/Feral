package pool.party.feral.command.impl;

import pool.party.feral.command.Command;
import pool.party.feral.command.CommandInput;

public class Help extends Command {
    public Help() {
        super("help", "?");
    }

    @Override
    public void execute(CommandInput input) {
        String prefix = this.prefixed("");
        this.replyTagged(input, "&7Commands - &dGeneral");
        this.reply(" &b" + prefix + "help/? &7List chat commands.");
        this.reply(" &b" + prefix + "clear &7Clears the chat.");
        this.reply(" &b" + prefix + "ign/name &7Copy your username.");
        this.reply(" &b" + prefix + "enemy/e (name/clear) &7Manage enemies.");
        this.reply(" &b" + prefix + "fakechat (text) &7Print fake messages.");
        this.reply(" &b" + prefix + "fps &7Check your framerate.");
        this.reply(" &b" + prefix + "friend/f (name/clear) &7Manage friends.");
        this.reply(" &b" + prefix + "ping &7Estimate your ping.");
        this.reply(" &b" + prefix + "time [time] &7Set world time.");
        this.reply(" &b" + prefix + "track [name] &7Highlight a player.");
        this.reply(" &b" + prefix + "rotate [yaw] [pitch] &7Set rotations.");
        this.reply(" &b" + prefix + "prefix [char] &7Change the chat command prefix.");
        this.replyTagged(input, "&7Commands - &dModules");
        this.reply(" &b" + prefix + "accounthider [name] &7Set account hider name.");
        this.reply(" &b" + prefix + "autogg/autogl [add/remove/list] &7Edit AutoGG messages.");
        this.reply(" &b" + prefix + "nickbot [start/stop/add/remove/list] &7Run NickBot.");
        this.reply(" &b" + prefix + "binds (key) &7List module binds.");
        this.reply(" &b" + prefix + "bind/b [module] [key] &7Bind a module.");
        this.reply(" &b" + prefix + "dial &7Edit the Dial (shows examples).");
        this.reply(" &b" + prefix + "find [module] &7Find a module in GUI.");
        this.reply(" &b" + prefix + "limbo &7Sends you to Hypixel limbo.");
        this.reply(" &b" + prefix + "panic &7Disable all modules.");
        this.reply(" &b" + prefix + "resetgui &7Reset GUI positions.");
        this.reply(" &b" + prefix + "toggle/t [module] &7Toggle a module.");
        this.reply(" &b" + prefix + "unbind/ub [module] &7Remove module bind.");
        this.reply(" &b" + prefix + "show [module/all] &7Show a module (or all) in HUD.");
        this.reply(" &b" + prefix + "hide [module/all] &7Hide a module (or all) from HUD.");
        this.reply(" &b" + prefix + "duels [player] &7Look up Duels stats.");
        this.reply(" &b" + prefix + "duels key [key]/nick [name/reset] &7Set API key / your nick.");
        this.reply(" &b" + prefix + "setminbuild/setmaxbuild [y/reset/list] &7Save the Bed Wars map's build limits.");
        this.reply(" &b" + prefix + "setspeed [fly/bhop/speed] [value] &7Set speed past the slider (0-100).");
        this.reply(" &b" + prefix + "setvelocity [h/v] [value] &7Set velocity past the slider (-100-300).");
        this.reply(" &b" + prefix + "timer [set/reset/value] (value) &7Manage timer speed.");
        this.reply(" &b" + prefix + "script load &7Reload scripts.");
        this.reply(" &b" + prefix + "debug (mixin/background) &7Toggle debug output.");
        this.replyTagged(input, "&7Commands - &dProfiles");
        this.reply(" &b" + prefix + "profiles/profile/p &7List loaded profiles.");
        this.reply(" &b" + prefix + "profiles save (name) &7Save current settings as a profile.");
        this.reply(" &b" + prefix + "profiles load [name] &7Load a profile.");
        this.reply(" &b" + prefix + "profiles delete [name] &7Delete a profile.");
        this.reply(" &b" + prefix + "profiles rename [oldname] [newname] &7Rename a profile.");
    }
}
