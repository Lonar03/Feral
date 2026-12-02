package pool.party.feral.script;

import pool.party.feral.platform.ClientPlatform;

public final class ScriptClassNames {
    private ScriptClassNames() {}

    public static String simpleName(Class<?> type) {
        return ClientPlatform.className(type);
    }
}
