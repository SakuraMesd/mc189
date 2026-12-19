package honoka.loader26.mods.holo;

import java.util.ArrayList;
import java.util.List;

/** Готовые образцы: с них удобно начинать. */
final class Presets {
    record Item(String name, Board board) {}

    private static List<Item> all;

    static List<Item> all() {
        if (all == null) {
            all = new ArrayList<>();
            all.add(new Item("Вывеска", welcome()));
            all.add(new Item("Неон", neon()));
            all.add(new Item("Правила", rules()));
            all.add(new Item("Деревянная табличка", wood()));
            all.add(new Item("Новость", news()));
            all.add(new Item("Портал в режим", portal()));
            all.add(new Item("Указатель", arrow()));
            all.add(new Item("Табло онлайна", online()));
            all.add(new Item("Облачко речи", bubble()));
            all.add(new Item("Только текст", plain()));
        }
        return all;
    }

    private static Board board(double w, double h) {
        Board b = new Board();
        b.w = w;
        b.h = h;
        return b;
    }

    private static Layer put(Board b, Layer l, double x, double y, double w, double h) {
        l.id = b.freeId();
        l.x = x;
        l.y = y;
        l.w = w;
        l.h = h;
        b.pages.get(0).add(l);
        return l;
    }

    private static Layer shape(Board b, String shape, double x, double y, double w, double h, int c) {
        Layer l = new Layer("shape");
        l.shape = shape;
        l.fillColor = c;
        return put(b, l, x, y, w, h);
    }

    private static Layer linear(Layer l, int c1, int c2, double angle) {
        l.fill = "linear";
        l.fillColor = c1;
        l.fill2Color = c2;
        l.angle = angle;
        return l;
    }

    private static Layer radial(Layer l, int c1, int c2) {
        l.fill = "radial";
        l.fillColor = c1;
        l.fill2Color = c2;
        return l;
    }

    /** Текст в рамке: перенос слов, по умолчанию — посередине. */
    private static Layer text(Board b, String t, double size, int c, double x, double y, double w, double h) {
        Layer l = new Layer("text");
        l.text = t;
        l.size = size;
        l.textColor = c;
        l.auto = false;
        return put(b, l, x, y, w, h);
    }

    private static Layer anim(Layer l, String type, double speed, double amount) {
        Layer.Anim a = new Layer.Anim();
        a.type = type;
        a.speed = speed;
        a.amount = amount;
        l.anims.add(a);
        return l;
    }

    static Board plain() {
        Board b = board(240, 60);
        text(b, "<gradient:#7a5cff:#2ee6ff>Новая голограмма</gradient>", 28, 0xFFFFFFFF, 0, 0, 240, 60);
        return b;
    }

    private static Board welcome() {
        Board b = board(360, 170);
        Layer bg = linear(shape(b, "rect", 6, 6, 348, 158, 0), 0xF01A2A6E, 0xF0070E33, 90);
        bg.radius = 18;
        bg.border = 2.5;
        bg.borderColor = 0xFF3F73FF;
        bg.glow = 6;
        bg.glowColor = 0x803F73FF;
        Layer line = linear(shape(b, "rect", 60, 112, 240, 2, 0), 0x003F73FF, 0xFF7FD4FF, 0);
        line.soft = 0;
        text(b, "Добро пожаловать", 20, 0xFFB9CCFF, 20, 22, 320, 26);
        Layer t = text(b, "<gradient:#FFE14D:#FF6B3D>HONOKA</gradient>", 54, 0xFFFFFFFF, 20, 46, 320, 62);
        t.outline = 2;
        t.outlineColor = 0xFF1A0E33;
        text(b, "Игроков сейчас: <#58D86A>{online}", 15, 0xFFDDE7FF, 20, 124, 320, 24);
        return b;
    }

    private static Board neon() {
        Board b = board(320, 150);
        Layer f = shape(b, "rect", 18, 18, 284, 114, 0x30140020);
        f.radius = 26;
        f.border = 4;
        f.borderColor = 0xFFFF5FB2;
        f.glow = 16;
        f.glowColor = 0xC0FF2E9A;
        Layer t = text(b, "ОТКРЫТО", 48, 0xFFE8FDFF, 20, 30, 280, 58);
        t.outline = 1.5;
        t.outlineColor = 0xFF2EE6FF;
        t.shadowColor = 0x802EE6FF;
        t.shadowX = 0;
        t.shadowY = 0;
        anim(t, "fade", 0.8, 0.5);
        text(b, "заходи", 22, 0xFFFFB3D9, 20, 88, 280, 30);
        return b;
    }

    private static Board rules() {
        Board b = board(300, 260);
        Layer bg = shape(b, "rect", 0, 0, 300, 260, 0xE6101426);
        bg.radius = 12;
        Layer h = linear(shape(b, "rect", 0, 0, 300, 46, 0), 0xFFC0392B, 0xFFFF6B3D, 0);
        h.radius = 12;
        text(b, "<b>Правила", 24, 0xFFFFFFFF, 0, 0, 300, 46);
        Layer t = text(b, "<#FFB020>1.</c> Не ломай чужое\n<#FFB020>2.</c> Без читов и оскорблений\n<#FFB020>3.</c> Уважай других игроков\n<#FFB020>4.</c> Нашёл ошибку? Скажи!", 17, 0xFFDDE7FF, 20, 60, 264, 186);
        t.align = "left";
        t.valign = "top";
        t.spacing = 1.5;
        return b;
    }

    private static Board wood() {
        Board b = board(280, 130);
        Layer bg = linear(shape(b, "rect", 4, 4, 272, 122, 0), 0xFF8A5A33, 0xFF5E3A1E, 90);
        bg.radius = 8;
        bg.border = 5;
        bg.borderColor = 0xFF3B2312;
        for (int i = 0; i < 3; i++) shape(b, "rect", 14, 34 + i * 30, 252, 1.5, 0x50351F10);
        for (int i = 0; i < 4; i++) radial(shape(b, "ellipse", i % 2 == 0 ? 14 : 258, i < 2 ? 14 : 108, 8, 8, 0), 0xFFE0E4EC, 0xFF5A5F6B);
        Layer t = text(b, "Магазин", 40, 0xFFFFE6C7, 20, 24, 240, 50);
        t.shadowColor = 0xFF2A170A;
        text(b, "вход сбоку", 17, 0xFFE8C79A, 20, 78, 240, 24);
        return b;
    }

    private static Board news() {
        Board b = board(340, 190);
        Layer bg = linear(shape(b, "rect", 0, 0, 340, 190, 0), 0xF2FFFFFF, 0xF2E4ECFF, 90);
        bg.radius = 14;
        Layer tag = shape(b, "rect", 18, 18, 74, 22, 0xFFFF3B3B);
        tag.radius = 11;
        Layer tt = text(b, "НОВОЕ", 13, 0xFFFFFFFF, 18, 18, 74, 22);
        tt.shadow = false;
        anim(tag, "pulse", 1.2, 1);
        Layer h = text(b, "<b>Большое обновление", 24, 0xFF1A2148, 18, 46, 304, 34);
        h.align = "left";
        h.shadow = false;
        Layer t = text(b, "Новый режим, редактор голограмм и правильные повороты блоков. Загляни в меню режимов!", 15, 0xFF4A5480, 18, 84, 304, 90);
        t.align = "left";
        t.valign = "top";
        t.shadow = false;
        t.spacing = 1.3;
        return b;
    }

    private static Board portal() {
        Board b = board(260, 260);
        Layer g1 = radial(shape(b, "ellipse", 20, 20, 220, 220, 0), 0xE07B4DFF, 0x002E5BFF);
        anim(g1, "pulse", 0.8, 1.5);
        Layer r = shape(b, "ellipse", 34, 34, 192, 192, 0);
        r.fill = "none";
        r.border = 5;
        r.borderColor = 0xFF2EE6FF;
        r.glow = 12;
        r.glowColor = 0xA02EE6FF;
        Layer st = shape(b, "star", 98, 46, 64, 64, 0xFFFFE14D);
        anim(st, "spin", 0.3, 1);
        text(b, "<b>Хамелеон", 32, 0xFFFFFFFF, 10, 114, 240, 40).outline = 2;
        text(b, "прятки с раскраской", 15, 0xFFDDE7FF, 10, 154, 240, 24);
        return b;
    }

    private static Board arrow() {
        Board b = board(300, 90);
        Layer a = linear(shape(b, "arrow", 4, 4, 292, 82, 0), 0xFF2E9E4F, 0xFF8ED13F, 0);
        a.border = 3;
        a.borderColor = 0xFFFFFFFF;
        Layer t = text(b, "<b>На спавн", 26, 0xFFFFFFFF, 20, 25, 190, 40);
        t.outline = 1.5;
        t.outlineColor = 0xFF14532A;
        return b;
    }

    private static Board online() {
        Board b = board(220, 130);
        Layer bg = shape(b, "rect", 0, 0, 220, 130, 0xD9050A24);
        bg.radius = 16;
        bg.border = 1.5;
        bg.borderColor = 0xFF26336B;
        Layer dot = shape(b, "ellipse", 24, 24, 12, 12, 0xFF58D86A);
        dot.glow = 8;
        dot.glowColor = 0xC058D86A;
        anim(dot, "fade", 1, 1);
        Layer t = text(b, "сейчас играют", 14, 0xFFB9CCFF, 44, 18, 160, 24);
        t.align = "left";
        text(b, "<b>{online}", 62, 0xFFFFFFFF, 10, 44, 200, 74);
        return b;
    }

    private static Board bubble() {
        Board b = board(240, 130);
        Layer s = shape(b, "bubble", 6, 6, 228, 118, 0xFFFFFFFF);
        s.radius = 18;
        s.border = 3;
        s.borderColor = 0xFF22252D;
        Layer t = text(b, "Привет, {player}!", 22, 0xFF22252D, 18, 14, 204, 78);
        t.shadow = false;
        return b;
    }

    private Presets() {}
}
