package com.jiangzairan.rsiv.client.gui;

import com.jiangzairan.rsiv.binding.StationKind;
import com.jiangzairan.rsiv.craft.CraftService;
import com.jiangzairan.rsiv.craft.CraftTiming;
import com.jiangzairan.rsiv.craft.OutputDestination;
import com.jiangzairan.rsiv.network.RsiPayloads;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Crafting plan screen opened by the "+" button on JEI recipes.
 * Shows required materials (need / stock), crafting steps and lets the player pick how many
 * crafts to perform and where the result should go.
 */
public final class CraftPlanScreen extends Screen {
    private static final int PANEL_W = 344;
    private static final int PANEL_H = 262;
    private static final int MAX_ROWS = 6;
    private static final int ROW_H = 18;

    private static final int COL_BG = 0xF0101216;
    private static final int COL_BORDER_LIGHT = 0xFF8B8B8B;
    private static final int COL_BORDER_DARK = 0xFF2A2A2A;
    private static final int COL_HEADER = 0xFFFFD37A;
    private static final int COL_TEXT = 0xFFE6E6E6;
    private static final int COL_DIM = 0xFF9A9A9A;
    private static final int COL_OK = 0xFF7CFC7C;
    private static final int COL_BAD = 0xFFFF7070;
    private static final int COL_WARN = 0xFFFFD866;

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static CraftPlanScreen active;

    private final Identifier recipeId;
    private final Identifier categoryId;
    private final List<ItemStack> extras;
    private final ItemStack hint;
    private final Screen previousScreen;

    private int desiredCrafts = 1;
    private int pendingSeq = -1;
    private int dirtyTicks = -1;
    private boolean updatingBox;
    private RsiPayloads.PlanResponse response;
    private OutputDestination destination = OutputDestination.PLAYER_INVENTORY;

    private EditBox countBox;
    private Button minusButton;
    private Button plusButton;
    private Button maxButton;
    private Button destButton;
    private Button confirmButton;
    private Button cancelButton;
    private int px;
    private int py;

    public CraftPlanScreen(Identifier recipeId, Identifier categoryId, List<ItemStack> extras, ItemStack hint,
                           Screen previousScreen) {
        super(Component.translatable("rsi_vanilla.plan.screen_title"));
        this.recipeId = recipeId;
        this.categoryId = categoryId;
        this.extras = List.copyOf(extras);
        this.hint = hint == null ? ItemStack.EMPTY : hint.copyWithCount(1);
        this.previousScreen = previousScreen;
    }

    public static void deliver(RsiPayloads.PlanResponse payload) {
        CraftPlanScreen screen = active;
        if (screen != null) {
            screen.onPlanResponse(payload);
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
        boolean firstInit = pendingSeq < 0 && response == null;
        px = (width - PANEL_W) / 2;
        py = (height - PANEL_H) / 2;

        int countY = py + 42;
        minusButton = addRenderableWidget(Button.builder(Component.literal("-"), b -> adjustCount(-1))
                .bounds(px + 42, countY, 18, 18).build());
        countBox = new EditBox(this.font, px + 62, countY, 44, 18, Component.translatable("rsi_vanilla.plan.count"));
        countBox.setMaxLength(9);
        countBox.setResponder(this::onCountEdited);
        updatingBox = true;
        countBox.setValue(String.valueOf(desiredCrafts));
        updatingBox = false;
        addRenderableWidget(countBox);
        plusButton = addRenderableWidget(Button.builder(Component.literal("+"), b -> adjustCount(1))
                .bounds(px + 108, countY, 18, 18).build());
        maxButton = addRenderableWidget(Button.builder(Component.translatable("rsi_vanilla.plan.max_button"), b -> {
            if (response != null && response.maxCrafts() > 0) {
                setCount(response.maxCrafts(), true);
            }
        }).bounds(px + 128, countY, 46, 18).build());

        int destY = py + 66;
        destButton = addRenderableWidget(Button.builder(destinationLabel(), b -> {
            destination = destination == OutputDestination.PLAYER_INVENTORY
                    ? OutputDestination.SHULKER_BOX : OutputDestination.PLAYER_INVENTORY;
            b.setMessage(destinationLabel());
        }).bounds(px + 68, destY, 112, 18).build());

        int buttonY = py + PANEL_H - 26;
        confirmButton = addRenderableWidget(Button.builder(Component.translatable("rsi_vanilla.plan.confirm"), b -> {
            if (canConfirm()) {
                int crafts = desiredCrafts;
                ClientPlayNetworking.send(new RsiPayloads.CraftRequest(recipeId, categoryId, extras, crafts,
                        hint, destination.ordinal()));
                closeTo(null);
            }
        }).bounds(px + PANEL_W - 12 - 72, buttonY, 72, 18).build());
        cancelButton = addRenderableWidget(Button.builder(Component.translatable("rsi_vanilla.plan.cancel"),
                b -> closeTo(previousScreen)).bounds(px + PANEL_W - 12 - 72 - 6 - 56, buttonY, 56, 18).build());

        refreshWidgets();
        if (firstInit) {
            sendRequest();
        }
    }

    private Component destinationLabel() {
        return Component.translatable("rsi_vanilla.plan.dest." + destination.name().toLowerCase());
    }

    private boolean canConfirm() {
        return response != null && response.ok() && response.crafts() == desiredCrafts;
    }

    private void adjustCount(int delta) {
        setCount(desiredCrafts + delta, true);
    }

    private void setCount(int value, boolean immediate) {
        int clamped = Math.max(1, Math.min(CraftService.MAX_UI_CRAFTS, value));
        if (clamped == desiredCrafts) {
            return;
        }
        desiredCrafts = clamped;
        if (countBox != null) {
            updatingBox = true;
            countBox.setValue(String.valueOf(clamped));
            updatingBox = false;
        }
        if (immediate) {
            dirtyTicks = -1;
            sendRequest();
        } else {
            dirtyTicks = 4;
        }
        refreshWidgets();
    }

    private void onCountEdited(String text) {
        if (updatingBox) {
            return;
        }
        if (text == null || text.isEmpty() || text.length() > 9) {
            return;
        }
        int value;
        try {
            value = Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return;
        }
        if (value < 1) {
            return;
        }
        int clamped = Math.min(CraftService.MAX_UI_CRAFTS, value);
        if (clamped != value) {
            updatingBox = true;
            countBox.setValue(String.valueOf(clamped));
            updatingBox = false;
        }
        if (clamped == desiredCrafts) {
            return;
        }
        desiredCrafts = clamped;
        dirtyTicks = 4;
        refreshWidgets();
    }

    private void refreshWidgets() {
        if (confirmButton != null) {
            confirmButton.active = canConfirm();
        }
        if (minusButton != null) {
            minusButton.active = desiredCrafts > 1;
        }
        if (plusButton != null) {
            plusButton.active = desiredCrafts < CraftService.MAX_UI_CRAFTS;
        }
        if (maxButton != null) {
            maxButton.active = response != null && response.maxCrafts() > 0
                    && desiredCrafts != response.maxCrafts();
        }
        if (destButton != null) {
            destButton.setMessage(destinationLabel());
        }
    }

    private void sendRequest() {
        pendingSeq = SEQ.incrementAndGet();
        ClientPlayNetworking.send(new RsiPayloads.PlanRequest(pendingSeq, recipeId, categoryId, extras,
                desiredCrafts, hint));
    }

    private void onPlanResponse(RsiPayloads.PlanResponse payload) {
        if (payload.seq() != pendingSeq) {
            return;
        }
        this.response = payload;
        refreshWidgets();
    }

    @Override
    public void tick() {
        super.tick();
        if (dirtyTicks > 0) {
            dirtyTicks--;
            if (dirtyTicks == 0) {
                sendRequest();
            }
        }
    }

    /** Closes this screen and returns to the previous screen (or the game when null). */
    private void closeTo(Screen target) {
        if (this.minecraft == null) {
            return;
        }
        if (target == null) {
            this.minecraft.gui.setScreen(null);
        } else {
            this.minecraft.setScreenAndShow(target);
        }
    }

    @Override
    public void onClose() {
        closeTo(previousScreen);
    }

    // ------------------------------------------------------------------
    // Test helpers (used by the optional client self check)
    // ------------------------------------------------------------------

    public boolean debugCanConfirm() {
        return canConfirm();
    }

    public int debugCrafts() {
        return desiredCrafts;
    }

    public long debugTotalCount() {
        return response != null ? response.totalCrafts() : 0L;
    }

    public int debugMaxCrafts() {
        return response != null ? response.maxCrafts() : 0;
    }

    public int debugShulkerCount() {
        return response != null ? response.shulkerCount() : -1;
    }

    public OutputDestination debugDestination() {
        return destination;
    }

    public void debugSetCount(int value) {
        setCount(value, true);
    }

    public void debugToggleDestination() {
        destination = destination == OutputDestination.PLAYER_INVENTORY
                ? OutputDestination.SHULKER_BOX : OutputDestination.PLAYER_INVENTORY;
        if (destButton != null) {
            destButton.setMessage(destinationLabel());
        }
    }

    public void debugConfirm() {
        if (canConfirm()) {
            ClientPlayNetworking.send(new RsiPayloads.CraftRequest(recipeId, categoryId, extras, desiredCrafts,
                    hint, destination.ordinal()));
            closeTo(null);
        }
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
        // frame
        g.fill(px - 1, py - 1, px + PANEL_W + 1, py + PANEL_H + 1, COL_BORDER_DARK);
        g.fill(px, py, px + PANEL_W, py + PANEL_H, COL_BG);
        g.fill(px, py, px + PANEL_W, py + 1, COL_BORDER_LIGHT);
        g.fill(px, py + PANEL_H - 1, px + PANEL_W, py + PANEL_H, COL_BORDER_LIGHT);
        g.fill(px, py, px + 1, py + PANEL_H, COL_BORDER_LIGHT);
        g.fill(px + PANEL_W - 1, py, px + PANEL_W, py + PANEL_H, COL_BORDER_LIGHT);

        ItemStack resultIcon = resultIcon();
        Component resultName = resultIcon.isEmpty()
                ? Component.translatable("rsi_vanilla.plan.unknown_item") : resultIcon.getHoverName();
        // title
        text(g, Component.translatable("rsi_vanilla.plan.title", resultName), px + 12, py + 8, COL_HEADER);

        // result row
        g.item(resultIcon, px + 12, py + 21);
        Component summary;
        if (response != null && response.ok() && response.crafts() == desiredCrafts) {
            summary = Component.translatable("rsi_vanilla.plan.output", resultName, response.totalCrafts());
        } else {
            summary = Component.translatable("rsi_vanilla.plan.output.pending", resultName, desiredCrafts);
        }
        text(g, summary, px + 32, py + 25, COL_TEXT);

        // count row labels
        text(g, Component.translatable("rsi_vanilla.plan.count"), px + 12, py + 47, COL_TEXT);
        String maxText = response == null ? "..."
                : Component.translatable("rsi_vanilla.plan.max", response.maxCrafts()).getString();
        text(g, Component.literal(maxText), px + 178, py + 47, COL_DIM);

        // destination row
        text(g, Component.translatable("rsi_vanilla.plan.destination"), px + 12, py + 71, COL_TEXT);
        drawDestinationHint(g, px + 186, py + 71);

        // divider
        g.fill(px + 10, py + 90, px + PANEL_W - 10, py + 91, 0xFF4A4A4A);

        // headers
        text(g, Component.translatable("rsi_vanilla.plan.materials"), px + 12, py + 96, COL_HEADER);
        text(g, Component.translatable("rsi_vanilla.plan.steps"), px + 182, py + 96, COL_HEADER);

        drawMaterials(g, px + 12, py + 110, 160);
        drawSteps(g, px + 182, py + 110, 150);

        // status line
        drawStatus(g, px + 12, py + PANEL_H - 36, PANEL_W - 24);
    }

    private void drawDestinationHint(GuiGraphicsExtractor g, int x, int y) {
        if (response == null) {
            return;
        }
        Component hintText;
        int color;
        if (response.shulkerCount() == 0) {
            hintText = Component.translatable("rsi_vanilla.plan.dest.no_shulker");
            color = COL_WARN;
        } else if (!response.shulkerCanAccept()) {
            hintText = Component.translatable("rsi_vanilla.plan.dest.shulker_full");
            color = COL_WARN;
        } else {
            hintText = Component.translatable("rsi_vanilla.plan.dest.shulker_ok", response.shulkerCount());
            color = COL_OK;
        }
        text(g, trim(Component.literal(hintText.getString()), px + PANEL_W - 12 - x), x, y, color);
    }

    private void drawMaterials(GuiGraphicsExtractor g, int x, int y, int colWidth) {
        if (response == null) {
            text(g, Component.translatable("rsi_vanilla.plan.calculating"), x, y + 2, COL_DIM);
            return;
        }
        if (!response.ok()) {
            text(g, Component.translatable("rsi_vanilla.plan.none"), x, y + 2, COL_DIM);
            return;
        }
        List<RsiPayloads.MaterialInfo> materials = response.materials();
        if (materials.isEmpty()) {
            text(g, Component.translatable("rsi_vanilla.plan.none"), x, y + 2, COL_DIM);
            return;
        }
        int shown = materials.size() <= MAX_ROWS ? materials.size() : MAX_ROWS - 1;
        for (int i = 0; i < shown; i++) {
            RsiPayloads.MaterialInfo info = materials.get(i);
            int rowY = y + i * ROW_H;
            g.item(info.stack(), x, rowY);
            boolean enough = info.have() >= info.needed();
            int color = enough ? COL_OK : COL_BAD;
            String amount = info.needed() + "/" + info.have();
            int amountW = this.font.width(amount);
            int nameW = colWidth - 20 - amountW - 6;
            text(g, trim(info.stack().getHoverName(), nameW), x + 20, rowY + 4, COL_TEXT);
            text(g, Component.literal(amount), x + colWidth - amountW, rowY + 4, color);
        }
        if (materials.size() > shown) {
            text(g, Component.translatable("rsi_vanilla.plan.more", materials.size() - shown),
                    x, y + shown * ROW_H + 4, COL_DIM);
        }
    }

    private void drawSteps(GuiGraphicsExtractor g, int x, int y, int colWidth) {
        if (response == null || !response.ok()) {
            return;
        }
        List<RsiPayloads.StepInfo> steps = response.steps();
        if (steps.isEmpty()) {
            return;
        }
        int shown = steps.size() <= MAX_ROWS ? steps.size() : MAX_ROWS - 1;
        for (int i = 0; i < shown; i++) {
            RsiPayloads.StepInfo step = steps.get(i);
            int rowY = y + i * ROW_H;
            int textX = x;
            StationKind station = stationOf(step.station());
            if (station != null) {
                g.item(station.iconStack(), x, rowY);
                textX = x + 19;
            }
            g.item(step.result(), textX, rowY);
            textX += 19;
            int total = step.result().getCount() * step.crafts();
            String amount = "x" + total;
            int amountW = this.font.width(amount);
            int nameW = colWidth - (textX - x) - amountW - 4;
            if (nameW > 8) {
                text(g, trim(step.result().getHoverName(), nameW), textX, rowY + 4, COL_TEXT);
            }
            text(g, Component.literal(amount), x + colWidth - amountW, rowY + 4, COL_HEADER);
        }
        if (steps.size() > shown) {
            text(g, Component.translatable("rsi_vanilla.plan.more_steps", steps.size() - shown),
                    x, y + shown * ROW_H + 4, COL_DIM);
        }
    }

    private void drawStatus(GuiGraphicsExtractor g, int x, int y, int maxWidth) {
        Component status;
        int color;
        if (response == null) {
            status = Component.translatable("rsi_vanilla.plan.calculating");
            color = COL_DIM;
        } else if (!response.ok()) {
            status = Component.translatable("rsi_vanilla.plan.failed", failureText(response));
            color = COL_BAD;
        } else if (response.crafts() != desiredCrafts) {
            status = Component.translatable("rsi_vanilla.plan.calculating");
            color = COL_DIM;
        } else if (response.estimatedTicks() > 0L) {
            status = Component.translatable("rsi_vanilla.plan.ready_eta",
                    CraftTiming.secondsText(response.estimatedTicks()));
            color = COL_OK;
        } else {
            status = Component.translatable("rsi_vanilla.plan.ready");
            color = COL_OK;
        }
        text(g, trim(status, maxWidth), x, y, color);
    }

    private Component failureText(RsiPayloads.PlanResponse r) {
        return switch (r.failType()) {
            case RsiPayloads.PlanResponse.FAIL_NO_STORAGE ->
                    Component.translatable("rsi_vanilla.error.no_storage");
            case RsiPayloads.PlanResponse.FAIL_NO_STATION ->
                    Component.translatable("rsi_vanilla.error.no_station", stationName(r.failStation()));
            case RsiPayloads.PlanResponse.FAIL_MISSING -> r.failItem() != null && !r.failItem().isEmpty()
                    ? Component.translatable("rsi_vanilla.error.missing_material", r.failItem().getHoverName())
                    : Component.translatable("rsi_vanilla.error.missing_unknown");
            case RsiPayloads.PlanResponse.FAIL_NO_FUEL ->
                    Component.translatable("rsi_vanilla.error.missing_fuel");
            case RsiPayloads.PlanResponse.FAIL_TOO_COMPLEX ->
                    Component.translatable("rsi_vanilla.error.too_complex");
            case RsiPayloads.PlanResponse.FAIL_UNSUPPORTED ->
                    Component.translatable("rsi_vanilla.error.unsupported_recipe");
            default -> Component.translatable("rsi_vanilla.error.recipe_not_found");
        };
    }

    private static StationKind stationOf(int ordinal) {
        StationKind[] values = StationKind.values();
        return ordinal >= 0 && ordinal < values.length ? values[ordinal] : null;
    }

    private static Component stationName(int ordinal) {
        StationKind station = stationOf(ordinal);
        return station != null ? station.displayName() : Component.literal("?");
    }

    private ItemStack resultIcon() {
        if (response != null && response.result() != null && !response.result().isEmpty()) {
            return response.result();
        }
        return hint;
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
}
