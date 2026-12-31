package com.jiangzairan.rsiv.client.gui;

import com.jiangzairan.rsiv.craft.CraftTiming;
import com.jiangzairan.rsiv.network.RsiPayloads;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Resonant Crafting Center opened with the N key.
 * Tab 1 lists every bound storage container and workstation block (the old chat list moved into a
 * GUI); tab 2 shows the crafting jobs that are currently being processed by the bound machines.
 */
public final class ControlCenterScreen extends Screen {
    private static final int PANEL_W = 344;
    private static final int PANEL_H = 248;
    private static final int CONTENT_TOP = 56;
    private static final int CONTENT_BOTTOM = 214;
    private static final int ROW_H = 18;
    private static final int HEADER_H = 16;
    private static final int JOB_ROW_H = 32;
    private static final int REFRESH_TICKS = 10;

    private static final int COL_BG = 0xF0101216;
    private static final int COL_BORDER_LIGHT = 0xFF8B8B8B;
    private static final int COL_BORDER_DARK = 0xFF2A2A2A;
    private static final int COL_HEADER = 0xFFFFD37A;
    private static final int COL_TEXT = 0xFFE6E6E6;
    private static final int COL_DIM = 0xFF9A9A9A;
    private static final int COL_OK = 0xFF7CFC7C;
    private static final int COL_BAR_BG = 0xFF2B2F36;
    private static final int COL_BAR_FILL = 0xFF4FC3F7;
    private static final int COL_SECTION_STORAGE = 0xFFFFC857;
    private static final int COL_SECTION_STATION = 0xFF9FD8FF;

    private static ControlCenterScreen active;

    private RsiPayloads.UiData data;
    private int tab;
    private int scrollPx;
    private int refreshTimer = REFRESH_TICKS;
    private boolean requested;

    private Button bindingsTab;
    private Button jobsTab;
    private Button refreshButton;
    private Button closeButton;
    private int px;
    private int py;

    public ControlCenterScreen() {
        super(Component.translatable("rsi_vanilla.ui.title"));
    }

    public static void deliver(RsiPayloads.UiData payload) {
        ControlCenterScreen screen = active;
        if (screen != null) {
            screen.onData(payload);
        }
    }

    @Override
    public void added() {
        active = this;
    }

    @Override
    public void removed() {
        if (active == this) {
            active = null;
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g) {
        this.extractTransparentBackground(g);
    }

    @Override
    protected void init() {
        px = (width - PANEL_W) / 2;
        py = (height - PANEL_H) / 2;

        bindingsTab = addRenderableWidget(Button.builder(tabLabel(0), b -> switchTab(0))
                .bounds(px + 12, py + 28, 112, 18).build());
        jobsTab = addRenderableWidget(Button.builder(tabLabel(1), b -> switchTab(1))
                .bounds(px + 128, py + 28, 112, 18).build());

        int buttonY = py + PANEL_H - 24;
        closeButton = addRenderableWidget(Button.builder(Component.translatable("rsi_vanilla.ui.close"),
                b -> closeScreen()).bounds(px + PANEL_W - 12 - 56, buttonY, 56, 18).build());
        refreshButton = addRenderableWidget(Button.builder(Component.translatable("rsi_vanilla.ui.refresh"), b -> {
            sendRequest();
            refreshTimer = REFRESH_TICKS;
        }).bounds(px + PANEL_W - 12 - 56 - 6 - 52, buttonY, 52, 18).build());

        refreshTabLabels();
        if (!requested) {
            requested = true;
            sendRequest();
        }
    }

    private void closeScreen() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(null);
        }
    }

    private void sendRequest() {
        ClientPlayNetworking.send(new RsiPayloads.UiRequest());
    }

    private void switchTab(int target) {
        if (target == tab) {
            return;
        }
        tab = target;
        scrollPx = 0;
        refreshTabLabels();
        sendRequest();
    }

    private void onData(RsiPayloads.UiData payload) {
        this.data = payload;
        refreshTabLabels();
        scrollPx = Math.max(0, Math.min(scrollPx, maxScroll()));
    }

    private Component tabLabel(int which) {
        RsiPayloads.UiData d = data;
        int bindings = d == null ? 0 : d.bindings().size();
        int jobs = d == null ? 0 : d.jobs().size();
        return which == 0
                ? Component.translatable("rsi_vanilla.ui.tab.bindings", bindings)
                : Component.translatable("rsi_vanilla.ui.tab.jobs", jobs);
    }

    private void refreshTabLabels() {
        if (bindingsTab != null) {
            bindingsTab.setMessage(tabLabel(0));
        }
        if (jobsTab != null) {
            jobsTab.setMessage(tabLabel(1));
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (--refreshTimer <= 0) {
            refreshTimer = REFRESH_TICKS;
            if (this.minecraft != null && this.minecraft.player != null) {
                sendRequest();
            }
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (mouseX >= px && mouseX <= px + PANEL_W && mouseY >= py + CONTENT_TOP && mouseY <= py + CONTENT_BOTTOM) {
            int max = maxScroll();
            if (max > 0) {
                scrollPx = Math.max(0, Math.min(max, scrollPx - (int) Math.round(scrollY * ROW_H)));
            }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    // ------------------------------------------------------------------
    // Layout helpers
    // ------------------------------------------------------------------

    private record BindingRow(int kind, String title, RsiPayloads.UiBinding binding, int height) {
    }

    private List<BindingRow> bindingRows() {
        List<BindingRow> rows = new ArrayList<>();
        if (data == null) {
            return rows;
        }
        List<RsiPayloads.UiBinding> storages = new ArrayList<>();
        List<RsiPayloads.UiBinding> stations = new ArrayList<>();
        for (RsiPayloads.UiBinding b : data.bindings()) {
            if (b.station() < 0) {
                storages.add(b);
            } else {
                stations.add(b);
            }
        }
        if (!storages.isEmpty()) {
            rows.add(new BindingRow(0, Component.translatable("rsi_vanilla.ui.bindings.storage_header",
                    storages.size()).getString(), null, HEADER_H));
            for (RsiPayloads.UiBinding b : storages) {
                rows.add(new BindingRow(1, "", b, ROW_H));
            }
        }
        if (!stations.isEmpty()) {
            rows.add(new BindingRow(2, Component.translatable("rsi_vanilla.ui.bindings.station_header",
                    stations.size()).getString(), null, HEADER_H));
            for (RsiPayloads.UiBinding b : stations) {
                rows.add(new BindingRow(1, "", b, ROW_H));
            }
        }
        return rows;
    }

    private int contentHeight() {
        if (data == null) {
            return 0;
        }
        if (tab == 0) {
            int h = 0;
            for (BindingRow row : bindingRows()) {
                h += row.height();
            }
            return h;
        }
        return data.jobs().size() * JOB_ROW_H;
    }

    private int maxScroll() {
        int view = CONTENT_BOTTOM - CONTENT_TOP;
        return Math.max(0, contentHeight() - view);
    }

    private static int distinctStations(RsiPayloads.UiData d) {
        if (d == null) {
            return 0;
        }
        Set<Integer> kinds = new LinkedHashSet<>();
        for (RsiPayloads.UiBinding b : d.bindings()) {
            if (b.station() >= 0) {
                kinds.add(b.station());
            }
        }
        return kinds.size();
    }

    private static int storageCount(RsiPayloads.UiData d) {
        if (d == null) {
            return 0;
        }
        int n = 0;
        for (RsiPayloads.UiBinding b : d.bindings()) {
            if (b.station() < 0) {
                n++;
            }
        }
        return n;
    }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    @Override
    public void extractRenderState(GuiGraphicsExtractor g) {
        drawPanel(g);
        super.extractRenderState(g);
    }

    private void drawPanel(GuiGraphicsExtractor g) {
        g.fill(px - 1, py - 1, px + PANEL_W + 1, py + PANEL_H + 1, COL_BORDER_DARK);
        g.fill(px, py, px + PANEL_W, py + PANEL_H, COL_BG);
        g.fill(px, py, px + PANEL_W, py + 1, COL_BORDER_LIGHT);
        g.fill(px, py + PANEL_H - 1, px + PANEL_W, py + PANEL_H, COL_BORDER_LIGHT);
        g.fill(px, py, px + 1, py + PANEL_H, COL_BORDER_LIGHT);
        g.fill(px + PANEL_W - 1, py, px + PANEL_W, py + PANEL_H, COL_BORDER_LIGHT);

        text(g, Component.translatable("rsi_vanilla.ui.title"), px + 12, py + 10, COL_HEADER);
        ItemStack chestIcon = new ItemStack(net.minecraft.world.item.Items.CHEST);
        g.item(chestIcon, px + PANEL_W - 28, py + 6);
        if (data != null) {
            Component summary = Component.translatable("rsi_vanilla.ui.summary", storageCount(data),
                    distinctStations(data), data.jobs().size());
            text(g, trim(summary, PANEL_W - 56), px + 12, py + 20, COL_DIM);
        }

        // active tab underline
        int underlineX = tab == 0 ? px + 12 : px + 128;
        g.fill(underlineX, py + 46, underlineX + 112, py + 48, COL_HEADER);
        g.fill(px + 10, py + 48, px + PANEL_W - 10, py + 49, 0xFF4A4A4A);

        int contentX = px + 10;
        int contentW = PANEL_W - 20;
        g.enableScissor(contentX, py + CONTENT_TOP, px + PANEL_W - 10, py + CONTENT_BOTTOM);
        if (tab == 0) {
            drawBindings(g, contentX, contentW);
        } else {
            drawJobs(g, contentX, contentW);
        }
        g.disableScissor();
        drawScrollbar(g);
        drawFooter(g);
    }

    private void drawBindings(GuiGraphicsExtractor g, int x, int w) {
        if (data == null) {
            text(g, Component.translatable("rsi_vanilla.plan.calculating"), x + 4, py + CONTENT_TOP + 6, COL_DIM);
            return;
        }
        List<BindingRow> rows = bindingRows();
        if (rows.isEmpty()) {
            text(g, Component.translatable("rsi_vanilla.ui.bindings.empty"), x + 4, py + CONTENT_TOP + 6, COL_DIM);
            return;
        }
        int y = py + CONTENT_TOP - scrollPx;
        int bottom = py + CONTENT_BOTTOM;
        for (BindingRow row : rows) {
            int h = row.height();
            if (y + h > py + CONTENT_TOP && y < bottom) {
                if (row.kind() != 1) {
                    int color = row.kind() == 0 ? COL_SECTION_STORAGE : COL_SECTION_STATION;
                    text(g, Component.literal(row.title()), x + 4, y + 3, color);
                    g.fill(x + 4 + this.font.width(row.title()) + 6, y + 8, x + w - 4, y + 9, 0xFF3A3F47);
                } else {
                    RsiPayloads.UiBinding b = row.binding();
                    ItemStack icon = b.icon() == null ? ItemStack.EMPTY : b.icon();
                    if (!icon.isEmpty()) {
                        g.item(icon, x + 8, y + 1);
                    }
                    Component name = icon.isEmpty() ? Component.literal("?") : icon.getHoverName();
                    Component coords = Component.translatable("rsi_vanilla.ui.coords", b.x(), b.y(), b.z());
                    int coordsW = this.font.width(coords);
                    int statusW = 0;
                    Component status = null;
                    int statusColor = COL_DIM;
                    if (b.station() >= 0 && this.minecraft != null && this.minecraft.level != null) {
                        net.minecraft.world.level.block.state.BlockState state =
                                this.minecraft.level.getBlockState(new net.minecraft.core.BlockPos(b.x(), b.y(), b.z()));
                        if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT)) {
                            boolean lit = state.getValue(
                                    net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT);
                            status = Component.translatable(lit ? "rsi_vanilla.ui.status.lit"
                                    : "rsi_vanilla.ui.status.idle");
                            statusColor = lit ? COL_OK : COL_DIM;
                            statusW = this.font.width(status) + 6;
                        }
                    }
                    int nameW = w - 28 - coordsW - 8 - statusW;
                    if (nameW > 12) {
                        text(g, trim(name, nameW), x + 28, y + 5, COL_TEXT);
                    }
                    if (status != null) {
                        text(g, status, x + w - coordsW - 8 - this.font.width(status), y + 5, statusColor);
                    }
                    text(g, coords, x + w - coordsW - 2, y + 5, COL_DIM);
                }
            }
            y += h;
            if (y >= bottom) {
                break;
            }
        }
    }

    private void drawJobs(GuiGraphicsExtractor g, int x, int w) {
        if (data == null) {
            text(g, Component.translatable("rsi_vanilla.plan.calculating"), x + 4, py + CONTENT_TOP + 6, COL_DIM);
            return;
        }
        List<RsiPayloads.UiJob> jobs = data.jobs();
        if (jobs.isEmpty()) {
            text(g, Component.translatable("rsi_vanilla.ui.jobs.empty"), x + 4, py + CONTENT_TOP + 6, COL_DIM);
            return;
        }
        int y = py + CONTENT_TOP - scrollPx;
        int bottom = py + CONTENT_BOTTOM;
        for (RsiPayloads.UiJob job : jobs) {
            if (y + JOB_ROW_H > py + CONTENT_TOP && y < bottom) {
                ItemStack icon = job.result() == null ? ItemStack.EMPTY : job.result();
                if (!icon.isEmpty()) {
                    g.item(icon, x + 6, y + 3);
                }
                Component name = icon.isEmpty() ? Component.literal("?") : icon.getHoverName();
                Component label = Component.translatable("rsi_vanilla.ui.job.count", name, job.totalCount());
                int percent = Math.max(0, Math.min(100, job.percent()));
                String percentText = percent + "%";
                int percentW = this.font.width(percentText);
                int nameW = w - 26 - percentW - 8;
                if (nameW > 12) {
                    text(g, trim(label, nameW), x + 24, y + 2, COL_TEXT);
                }
                text(g, Component.literal(percentText), x + w - percentW - 2, y + 2, COL_OK);

                int barX = x + 24;
                int barY = y + 13;
                int barW = w - 26;
                int barH = 6;
                g.fill(barX, barY, barX + barW, barY + barH, COL_BAR_BG);
                int fill = barW * percent / 100;
                if (fill > 0) {
                    g.fill(barX, barY, barX + fill, barY + barH, COL_BAR_FILL);
                }

                Component remaining = Component.translatable("rsi_vanilla.ui.job.remaining",
                        CraftTiming.secondsText(Math.max(0L, job.remainingTicks())), percent);
                Component line = job.owner() == null || job.owner().isEmpty() ? remaining
                        : remaining.copy().append(Component.literal(" · " + job.owner()).withStyle(
                        net.minecraft.ChatFormatting.DARK_GRAY));
                text(g, trim(line, w - 26), x + 24, y + 21, COL_DIM);
            }
            y += JOB_ROW_H;
            if (y >= bottom) {
                break;
            }
        }
    }

    private void drawScrollbar(GuiGraphicsExtractor g) {
        int max = maxScroll();
        if (max <= 0) {
            return;
        }
        int viewH = CONTENT_BOTTOM - CONTENT_TOP;
        int total = Math.max(1, contentHeight());
        int trackX = px + PANEL_W - 9;
        int trackTop = py + CONTENT_TOP;
        g.fill(trackX, trackTop, trackX + 3, trackTop + viewH, 0x40FFFFFF);
        int thumbH = Math.max(16, viewH * viewH / total);
        int thumbY = trackTop + (viewH - thumbH) * scrollPx / max;
        g.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, COL_BORDER_LIGHT);
    }

    private void drawFooter(GuiGraphicsExtractor g) {
        int y = py + PANEL_H - 35;
        Component hint = maxScroll() > 0
                ? Component.translatable("rsi_vanilla.ui.scroll_hint")
                : Component.translatable("rsi_vanilla.ui.footer_hint");
        text(g, hint, px + 12, y + 5, COL_DIM);
    }

    private void text(GuiGraphicsExtractor g, Component component, int x, int y, int color) {
        g.text(this.font, component, x, y, color | 0xFF000000, false);
    }

    private Component trim(Component component, int maxWidth) {
        String text = component.getString();
        if (this.font.width(text) <= maxWidth) {
            return component;
        }
        String ellipsis = "...";
        int ellipsisWidth = this.font.width(ellipsis);
        StringBuilder sb = new StringBuilder();
        int width = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int charW = this.font.width(String.valueOf(c));
            if (width + charW + ellipsisWidth > maxWidth) {
                break;
            }
            sb.append(c);
            width += charW;
        }
        return Component.literal(sb + ellipsis);
    }

    // ------------------------------------------------------------------
    // Test helpers (used by the optional client self check)
    // ------------------------------------------------------------------

    public int debugTab() {
        return tab;
    }

    public boolean debugHasData() {
        return data != null;
    }

    public int debugBindingCount() {
        return data == null ? -1 : data.bindings().size();
    }

    public int debugJobCount() {
        return data == null ? -1 : data.jobs().size();
    }

    public void debugSwitchTab(int target) {
        switchTab(target);
    }
}
