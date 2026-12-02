package pool.party.feral.utility;

/** How many files a reload (fonts, capes, skins) loaded and how many failed. */
public final class ReloadResult {
    private final int loaded;
    private final int failed;

    public ReloadResult(int loaded, int failed) {
        this.loaded = loaded;
        this.failed = failed;
    }

    public int getLoaded() {
        return this.loaded;
    }

    public int getFailed() {
        return this.failed;
    }
}
