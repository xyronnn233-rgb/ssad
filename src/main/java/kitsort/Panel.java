package kitsort;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

class Panel extends Screen {
    private static final int W = 220, H = 166;
    private static final int PURPLE = 0x5B4BC4, ACCENT = 0x6A5AD8, WHITE = 0xFFFFFF, GRAY = 0x8A8892;

    private final KitSort mod;
    private long last = System.nanoTime();
    private float open, check, botCheck, alpha;
    private final float[] hover = new float[5];
    private boolean closing;
    private int waiting = -1; // какой бинд ждёт клавишу: 0, 1 или 2

    Panel(KitSort mod) {
        super(Component.literal("modforcliend"));
        this.mod = mod;
        check = mod.enabled ? 1 : 0;
        botCheck = mod.bot ? 1 : 0;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float partial) {
        // без стандартного затемнения: только панель
    }

    @Override
    public void onClose() {
        closing = true; // сначала анимация закрытия
    }

    private int left() {
        return (width - W) / 2;
    }

    private int top() {
        return (height - H) / 2;
    }

    private int row(int mx, int my) {
        int i = Math.floorDiv(my - top() - 32, 22);
        return mx >= left() + 8 && mx < left() + W - 8 && i >= 0 && i < 5 ? i : -1;
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float partial) {
        long now = System.nanoTime();
        float dt = Math.min((now - last) / 1e9f, 0.05f);
        last = now;
        // плавность не зависит от FPS
        float k = 1 - (float) Math.exp(-14 * dt);
        open += ((closing ? 0 : 1) - open) * k;
        if (closing && open < 0.04f) {
            super.onClose();
            return;
        }
        check += ((mod.enabled ? 1 : 0) - check) * k;
        botCheck += ((mod.bot ? 1 : 0) - botCheck) * k;
        alpha = open;
        int hovered = row(mx, my), x = left(), y = top();
        for (int i = 0; i < 5; i++) hover[i] += ((i == hovered ? 1 : 0) - hover[i]) * k;

        float scale = 0.9f + 0.1f * open; // вырастает из центра
        g.pose().pushMatrix();
        g.pose().translate(width / 2f, height / 2f + (1 - open) * 12);
        g.pose().scale(scale, scale);
        g.pose().translate(-width / 2f, -height / 2f);

        round(g, x, y, W, H, 6, color(0x1B1A20, 0.93f));
        text(g, "modforcliend", x + 12, y + 11, WHITE);
        text(g, " by atalass", x + 12 + font.width("modforcliend"), y + 11, ACCENT);
        g.fill(x + 12, y + 26, x + W - 12, y + 27, color(GRAY, 0.3f));

        for (int i = 0; i < 5; i++) {
            if (hover[i] > 0.02f) round(g, x + 8, y + 32 + i * 22, W - 16, 20, 3, color(WHITE, 0.06f * hover[i]));
        }

        text(g, "Авто сортировка", x + 12, y + 38, WHITE);
        box(g, y + 35, check);
        text(g, "Авто", x + 12, y + 60, WHITE);
        box(g, y + 57, botCheck);

        bindRow(g, 0, "Бинд сортировки", mod.toggleCode, y + 82);
        bindRow(g, 1, "Бинд авто", mod.botCode, y + 104);
        bindRow(g, 2, "Бинд отметки сундука", mod.markCode, y + 126);
        text(g, waiting >= 0 ? "Нажми клавишу   Del: убрать" : "Esc: закрыть", x + 12, y + H - 15, GRAY);

        g.pose().popMatrix();
    }

    private void box(GuiGraphics g, int y, float on) {
        int x = left() + W - 26;
        round(g, x, y, 14, 14, 3, color(0x2C2B33, 1));
        if (on > 0.02f) {
            // фиолетовая заливка растёт из центра
            int size = Math.max(2, Math.round(14 * on)), off = (14 - size) / 2;
            round(g, x + off, y + off, size, size, 3, color(PURPLE, on));
            if (on > 0.5f) text(g, "✔", x + 3, y + 3, color(WHITE, on));
        }
    }

    private void bindRow(GuiGraphics g, int id, String label, int code, int y) {
        String name = waiting == id ? "..." : code <= 0 ? "нет"
                : InputConstants.Type.KEYSYM.getOrCreate(code).getDisplayName().getString();
        int w = Math.max(44, font.width(name) + 12), x = left() + W - 12 - w;
        text(g, label, left() + 12, y, WHITE);
        round(g, x, y - 4, w, 16, 3, color(waiting == id ? PURPLE : 0x2C2B33, 1));
        text(g, name, x + (w - font.width(name)) / 2, y, code <= 0 && waiting != id ? GRAY : WHITE);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() != 0 || closing) return false;
        int i = row((int) event.x(), (int) event.y());
        if (i == 0) mod.setSort(!mod.enabled);
        if (i == 1) mod.setBot(!mod.bot);
        waiting = i > 1 ? i - 2 : -1;
        return i >= 0;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (waiting < 0) return super.keyPressed(event);
        int key = event.key();
        if (key != GLFW.GLFW_KEY_ESCAPE) {
            mod.bind(waiting, key == GLFW.GLFW_KEY_DELETE ? 0 : key);
        }
        waiting = -1;
        return true;
    }

    private int color(int rgb, float a) {
        int v = (int) (255 * Math.max(0, Math.min(1, a * alpha)));
        return (v << 24) | (rgb & 0xFFFFFF);
    }

    private void text(GuiGraphics g, String s, int x, int y, int c) {
        // цвет без альфы получает альфу анимации
        if ((c >>> 24) == 0) c = color(c, 1);
        if ((c >>> 24) > 4) g.drawString(font, s, x, y, c);
    }

    private static int mix(int a, int b, float t) {
        int out = 0;
        for (int shift = 0; shift <= 16; shift += 8) {
            int from = (a >> shift) & 255, to = (b >> shift) & 255;
            out |= (int) (from + (to - from) * t) << shift;
        }
        return out;
    }

    // прямоугольник со скруглёнными углами радиуса r
    private static void round(GuiGraphics g, int x, int y, int w, int h, int r, int c) {
        r = Math.min(r, Math.min(w, h) / 2);
        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5;
            int in = (int) Math.round(r - Math.sqrt(r * r - dy * dy));
            g.fill(x + in, y + i, x + w - in, y + i + 1, c);
            g.fill(x + in, y + h - i - 1, x + w - in, y + h - i, c);
        }
        g.fill(x, y + r, x + w, y + h - r, c);
    }
}
