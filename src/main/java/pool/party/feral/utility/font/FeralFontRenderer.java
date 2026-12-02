package pool.party.feral.utility.font;

public interface FeralFontRenderer {
    int drawString(String var1, float var2, float var3, int var4, boolean var5);

    int drawGlyphString(String var1, float var2, float var3, FeralFontRenderer.GlyphColorProvider var4, boolean var5);

    default int drawString(String text, float x, float y, int color) {
        return this.drawString(text, x, y, color, false);
    }

    default int drawGlyphString(String text, float x, float y, FeralFontRenderer.GlyphColorProvider colorProvider) {
        return this.drawGlyphString(text, x, y, colorProvider, false);
    }

    default int drawStringWithShadow(String text, float x, float y, int color) {
        return this.drawString(text, x, y, color, true);
    }

    int getStringWidth(String var1);

    default String fit(String text, float width) {
        if (text == null || width <= 0f) return "";
        if (this.getStringWidth(text) <= width) return text;
        String suffix = "..";
        if (this.getStringWidth(suffix) > width) return "";
        int end = text.length();
        while (end > 0) {
            end = text.offsetByCodePoints(end, -1);
            if (end > 0 && text.charAt(end - 1) == '\u00a7') end--;
            String shortened = text.substring(0, end) + suffix;
            if (this.getStringWidth(shortened) <= width) return shortened;
        }
        return suffix;
    }

    int getFontHeight();

    default int getLineHeight() {
        return this.getFontHeight();
    }

    default int getTextTopOffset() {
        return 0;
    }

    default int getTextBottomOffset() {
        return this.getFontHeight();
    }

    default void destroy() {}

    @FunctionalInterface
    interface GlyphColorProvider {
        int colorForGlyph(char var1, float var2, float var3, Integer var4);
    }
}
