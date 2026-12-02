package pool.party.feral.clickgui.components.impl;

import java.util.List;
import pool.party.feral.clickgui.animation.ScrollOffsetAnimation;
import pool.party.feral.module.impl.client.Gui;
import pool.party.feral.utility.RenderUtils;

/**
 * A text field with a scrollable list of added entries under it, each with a close icon. Subclasses say where the
 * entries come from and how one row looks.
 */
public abstract class AbstractEntryListComponent<T> extends AbstractTextInputComponent {
    private static final int MAX_VISIBLE_ROWS = 7;
    private static final float LIST_GAP = 4.0F;
    private final ScrollOffsetAnimation selectedScrollAnim = new ScrollOffsetAnimation(200L);
    private float lastMouseX;
    private float lastMouseY;

    protected AbstractEntryListComponent(ModuleComponent moduleComponent, float o, String placeholder, int maxLength) {
        super(moduleComponent, o, placeholder, maxLength);
    }

    protected abstract String getSettingName();

    protected abstract List<T> getEntries();

    /** Adds what was typed; true when it was added. */
    protected abstract boolean addEntry(String typed);

    protected abstract void removeEntry(T entry);

    protected abstract void renderEntryRow(T entry, float left, float right, float rowTop, int bgColor);

    /** Runs once per frame before the visible rows are drawn. */
    protected void beforeRenderRows() {}

    @Override
    public void render() {
        AbstractTextInputComponent.Layout layout = this.layout(false);
        this.renderLabel(layout, this.getSettingName());
        this.renderTextField(layout);
        this.renderSelectedEntries(layout);
    }

    @Override
    public void drawScreen(int mouseX, int mouseY) {
        super.drawScreen(mouseX, mouseY);
        this.lastMouseX = mouseX;
        this.lastMouseY = mouseY;
        this.clampSelectedScroll();
    }

    @Override
    public boolean onClick(int mouseX, int mouseY, int button) {
        if (!this.moduleComponent.isOpened || !this.moduleComponent.isVisible(this)) {
            return false;
        }

        AbstractTextInputComponent.Layout layout = this.layout(true);
        if (button == 0 && this.isTextFieldClicked(mouseX, mouseY, layout)) {
            this.setTextFieldFocused(true);
            return true;
        }

        if (button == 0 && this.handleSelectedEntryClick(mouseX, mouseY, layout)) {
            return true;
        }

        if (this.isTextFieldFocused()) {
            this.getTextField().setText("");
            this.setTextFieldFocused(false);
        }

        return false;
    }

    @Override
    public void keyTyped(char typedChar, int keyCode) {
        if (this.moduleComponent.isOpened && this.isTextFieldFocused()) {
            if (keyCode == 1) {
                this.getTextField().setText("");
                this.setTextFieldFocused(false);
            } else if (keyCode != 28 && keyCode != 156) {
                this.getTextField().textboxKeyTyped(typedChar, keyCode);
            } else {
                this.submitText();
                this.setTextFieldFocused(false);
            }
        }
    }

    @Override
    public void onScroll(int scroll) {
        if (this.moduleComponent.isOpened
                && this.moduleComponent.isVisible(this)
                && this.capturesCategoryScroll(this.lastMouseX, this.lastMouseY)) {
            float scrollSpeed = (float) Gui.scrollSpeed.getInput();
            float delta = scrollSpeed * (scroll / 120.0F);
            if (delta != 0.0F) {
                this.selectedScrollAnim.extend(-delta);
            }

            this.clampSelectedScroll();
        }
    }

    @Override
    public void onGuiClosed() {
        super.onGuiClosed();
        this.getTextField().setText("");
        this.selectedScrollAnim.reset(0.0F);
    }

    @Override
    public float getHeightF() {
        int count = this.getEntries().size();
        float selectedHeight = count == 0 ? 0.0F : LIST_GAP + this.getSelectedVisibleHeight(count);
        return 24.0F + selectedHeight;
    }

    public boolean capturesCategoryScroll(float mouseX, float mouseY) {
        return this.getEntries().size() > MAX_VISIBLE_ROWS && this.isMouseOverSelectedList(mouseX, mouseY);
    }

    @Override
    public boolean containsClick(int mouseX, int mouseY) {
        AbstractTextInputComponent.Layout layout = this.layout(true);
        return this.isTextFieldClicked(mouseX, mouseY, layout) || this.isMouseOverSelectedList(mouseX, mouseY);
    }

    protected final void clampSelectedScroll() {
        int count = this.getEntries().size();
        float maxScrollPx = Math.max(0.0F, (count - MAX_VISIBLE_ROWS) * ROW_HEIGHT);
        this.selectedScrollAnim.clampTarget(0.0F, maxScrollPx);
        if (this.selectedScrollAnim.getValue() > maxScrollPx) {
            this.selectedScrollAnim.reset(maxScrollPx);
        }
    }

    private void submitText() {
        String typed = this.getTextField().getText();
        if (typed != null && !typed.trim().isEmpty()) {
            if (this.addEntry(typed)) {
                this.getTextField().setText("");
            }

            this.moduleComponent.updateSettingPositions();
            this.clampSelectedScroll();
        }
    }

    private void renderSelectedEntries(AbstractTextInputComponent.Layout layout) {
        List<T> entries = this.getEntries();
        if (entries.isEmpty()) {
            return;
        }

        float selectedTop = this.getSelectedTop(layout);
        float selectedHeight = this.getSelectedVisibleHeight(entries.size());
        float scrollOffset = this.moduleComponent.categoryComponent.getModuleY() - layout.cy;
        RenderUtils.scissorPushGui(layout.left, selectedTop + scrollOffset, layout.right - layout.left, selectedHeight);
        float offsetPx = this.selectedScrollAnim.getValue();
        int firstRow = (int) (offsetPx / ROW_HEIGHT);
        int end = Math.min(firstRow + MAX_VISIBLE_ROWS + 1, entries.size());
        this.beforeRenderRows();

        for (int i = firstRow; i < end; i++) {
            float rowTop = selectedTop - offsetPx + i * ROW_HEIGHT;
            int bg = i % 2 == 0 ? -15066582 : -14803410;
            this.renderEntryRow(entries.get(i), layout.left, layout.right, rowTop, bg);
        }

        RenderUtils.scissorPop();
    }

    private boolean handleSelectedEntryClick(int mouseX, int mouseY, AbstractTextInputComponent.Layout layout) {
        List<T> entries = this.getEntries();
        float offsetPx = this.selectedScrollAnim.getValue();

        for (int i = 0; i < entries.size(); i++) {
            float rowTop = this.getSelectedTop(layout) - offsetPx + i * ROW_HEIGHT;
            if (isOverCloseIcon(mouseX, mouseY, layout.right, rowTop)) {
                this.removeEntry(entries.get(i));
                this.moduleComponent.updateSettingPositions();
                this.clampSelectedScroll();
                return true;
            }
        }

        return false;
    }

    private boolean isMouseOverSelectedList(float mouseX, float mouseY) {
        List<T> entries = this.getEntries();
        if (entries.isEmpty()) {
            return false;
        }

        AbstractTextInputComponent.Layout layout = this.layout(true);
        float selectedTop = this.getSelectedTop(layout);
        float selectedHeight = this.getSelectedVisibleHeight(entries.size());
        return mouseX >= layout.left
                && mouseX <= layout.right
                && mouseY >= selectedTop
                && mouseY < selectedTop + selectedHeight;
    }

    private float getSelectedTop(AbstractTextInputComponent.Layout layout) {
        return layout.contentTop + LIST_GAP;
    }

    private float getSelectedVisibleHeight(int count) {
        return Math.min(MAX_VISIBLE_ROWS, count) * ROW_HEIGHT;
    }
}
