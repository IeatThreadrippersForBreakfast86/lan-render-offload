package dev.lanrender.client;

import dev.lanrender.chunky.ChunkyAutoPregen;
import dev.lanrender.chunky.ChunkyAutoState;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Full-screen cover shown while Chunky pre-generates a new world. It is not a
 * pause screen, so the integrated server keeps ticking and Chunky keeps
 * working. All keyboard, mouse and scroll input is consumed. Esc does not close
 * it. It closes only after Chunky reports completion (or if the task stops).
 */
public final class ChunkyCoverScreen extends Screen {
    private static final int BG_TOP = 0xFF0B141A;
    private static final int BG_BOTTOM = 0xFF05090C;
    private static final int PANEL_BG = 0xFF0F1A21;
    private static final int PANEL_BORDER = 0xFF223640;
    private static final int ACCENT = 0xFF55D6B8;
    private static final int ACCENT_DARK = 0xFF2AA88F;
    private static final int TEXT = 0xFFF2F7F9;
    private static final int TEXT_SOFT = 0xFFB5C6CE;
    private static final int TEXT_DIM = 0xFF7E939D;
    private static final int BAR_BG = 0xFF17252E;
    private static final int BAR_BORDER = 0xFF2D4653;
    private static final int BASE_PANEL_HEIGHT = 262;
    private static final long DONE_HOLD_MS = 650L;

    private long doneAtMs;

    public ChunkyCoverScreen() {
        super(Component.literal("Preparing world"));
    }

    @Override
    public void tick() {
        ChunkyAutoPregen.Snapshot snapshot = ChunkyAutoPregen.snapshot();
        if (snapshot.phase() == ChunkyAutoPregen.Phase.DONE) {
            if (this.doneAtMs == 0L) {
                this.doneAtMs = System.currentTimeMillis();
            }
            if (System.currentTimeMillis() - this.doneAtMs >= DONE_HOLD_MS) {
                ChunkyAutoPregen.acknowledgeDone();
                if (this.minecraft != null) {
                    this.minecraft.setScreen(null);
                }
            }
        } else if (snapshot.phase() != ChunkyAutoPregen.Phase.PREPARING) {
            if (this.minecraft != null) {
                this.minecraft.setScreen(null);
            }
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return true;
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        return true;
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        return true;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        return true;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        return true;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        return true;
    }

    @Override
    public void renderBackground(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        // The opaque cover is drawn in render().
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        guiGraphics.fillGradient(0, 0, this.width, this.height, BG_TOP, BG_BOTTOM);

        ChunkyAutoPregen.Snapshot snapshot = ChunkyAutoPregen.snapshot();
        boolean done = snapshot.phase() == ChunkyAutoPregen.Phase.DONE;
        int panelWidth = Math.min(430, this.width - 24);
        int panelHeight = Math.min(BASE_PANEL_HEIGHT, this.height - 20);
        int panelX = (this.width - panelWidth) / 2;
        int panelY = (this.height - panelHeight) / 2;
        int centerX = this.width / 2;

        guiGraphics.fill(panelX, panelY, panelX + panelWidth, panelY + panelHeight, PANEL_BG);
        guiGraphics.renderOutline(panelX, panelY, panelWidth, panelHeight, PANEL_BORDER);
        guiGraphics.fillGradient(panelX + 1, panelY + 1, panelX + panelWidth - 1, panelY + 4, ACCENT_DARK, ACCENT);

        String label = done ? "CHUNKY PRE-GENERATION COMPLETE" : "CHUNKY PRE-GENERATION";
        guiGraphics.drawCenteredString(this.font, label, centerX, yAt(panelY, panelHeight, 20), ACCENT);

        String title = done ? "World ready" : "Preparing your world";
        drawScaledCentered(guiGraphics, title, centerX, yAt(panelY, panelHeight, 40), 2.0f, TEXT);

        String subtitle = done
                ? "Chunk pre-generation is complete."
                : "Chunky is generating chunks around spawn.";
        guiGraphics.drawCenteredString(this.font, subtitle, centerX, yAt(panelY, panelHeight, 80), TEXT_SOFT);

        int barWidth = panelWidth - 72;
        int barX = centerX - barWidth / 2;
        int barY = yAt(panelY, panelHeight, 120);
        int barHeight = 14;

        guiGraphics.fill(barX - 1, barY - 1, barX + barWidth + 1, barY + barHeight + 1, BAR_BORDER);
        guiGraphics.fill(barX, barY, barX + barWidth, barY + barHeight, BAR_BG);
        float progress = done ? 1f : (snapshot.phase() == ChunkyAutoPregen.Phase.PREPARING
                ? Math.max(0f, Math.min(1f, snapshot.progress())) : 0f);
        int fillWidth = Math.round(barWidth * progress);
        if (fillWidth > 0) {
            guiGraphics.fillGradient(barX, barY, barX + fillWidth, barY + barHeight, ACCENT_DARK, ACCENT);
            if (fillWidth > 2) {
                guiGraphics.fill(barX, barY, barX + fillWidth, barY + 1, 0x55FFFFFF);
            }
        }

        String progressLabel = done ? "Complete" : (snapshot.hasProgress() ? "Progress" : "Starting Chunky...");
        guiGraphics.drawString(this.font, progressLabel, barX, barY - 11, TEXT_SOFT, false);
        String percent = ChunkyAutoState.formatPercent(progress, done);
        guiGraphics.drawString(this.font, percent, barX + barWidth - this.font.width(percent), barY - 11, TEXT, false);

        String eta;
        if (done) {
            eta = "Opening your world...";
        } else if (!snapshot.hasProgress() || snapshot.etaSeconds() < 0L || snapshot.etaSeconds() > 315_360_000L) {
            eta = "Time left: estimating...";
        } else {
            eta = "Time left: " + ChunkyAutoState.formatEta(snapshot.etaSeconds());
        }
        guiGraphics.drawCenteredString(this.font, eta, centerX, yAt(panelY, panelHeight, 150), done ? ACCENT : TEXT);

        String stats;
        if (done) {
            stats = ChunkyAutoState.formatNumber(snapshot.chunks()) + " chunks generated";
        } else if (snapshot.hasProgress()) {
            long total = ChunkyAutoState.estimateTotalChunks(snapshot.chunks(), snapshot.progress());
            stats = ChunkyAutoState.formatNumber(snapshot.chunks())
                    + (total > snapshot.chunks() ? " of about " + ChunkyAutoState.formatNumber(total) : "")
                    + " chunks  ·  " + ChunkyAutoState.formatRate(snapshot.rate()) + " chunks/s";
        } else {
            stats = "Waiting for the first chunk...";
        }
        guiGraphics.drawCenteredString(this.font, stats, centerX, yAt(panelY, panelHeight, 170), TEXT_SOFT);

        String info = snapshot.radius() > 0
                ? "Radius " + snapshot.radius() + " blocks around spawn"
                : "Preparing the world";
        guiGraphics.drawCenteredString(this.font, info, centerX, yAt(panelY, panelHeight, 188), TEXT_DIM);

        int dividerY = yAt(panelY, panelHeight, 206);
        guiGraphics.fill(panelX + 24, dividerY, panelX + panelWidth - 24, dividerY + 1, PANEL_BORDER);
        String footer = done ? "Opening the world now." : "The world opens when generation finishes.";
        guiGraphics.drawCenteredString(this.font, footer, centerX, yAt(panelY, panelHeight, 220), TEXT_SOFT);
        if (!done) {
            guiGraphics.drawCenteredString(this.font, "Keep the game open. Do not close it.", centerX,
                    yAt(panelY, panelHeight, 236), TEXT_DIM);
        }
    }

    private void drawScaledCentered(GuiGraphics guiGraphics, String text, int centerX, int y, float scale, int color) {
        float textWidth = this.font.width(text) * scale;
        var pose = guiGraphics.pose();
        pose.pushPose();
        pose.translate(centerX - textWidth / 2f, y, 0f);
        pose.scale(scale, scale, 1f);
        guiGraphics.drawString(this.font, text, 0, 0, color, false);
        pose.popPose();
    }

    private static int yAt(int panelY, int panelHeight, int offset) {
        return panelY + Math.round(offset * (panelHeight / (float) BASE_PANEL_HEIGHT));
    }
}
