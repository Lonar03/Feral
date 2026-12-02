package pool.party.feral.module.impl.other;

import net.minecraft.text.LiteralText;
import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.utility.Utils;

public class FakeChat extends Module {
    public static String msg = "&eThis is a fake chat message.";
    public static final String command = "fakechat";
    public static final String c4 = "&cInvalid message.";

    public FakeChat() {
        super("Fake Chat", Module.category.other, 0);
        this.registerSetting(new DescriptionSetting("Command: '§efakechat [msg]§r'"));
    }

    @Override
    public void onEnable() {
        if (msg.contains("\\n")) {
            String[] split = msg.split("\\\\n");

            for (String s : split) {
                this.sm(s);
            }
        } else {
            this.sm(msg);
        }

        this.disable();
    }

    private void sm(String txt) {
        mc.player.sendMessage(new LiteralText(Utils.formatColor(txt)));
    }
}
