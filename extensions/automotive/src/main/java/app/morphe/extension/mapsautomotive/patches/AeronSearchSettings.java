package app.morphe.extension.mapsautomotive.patches;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Indices are stored in a separate file so reset never changes battery or Maps preferences. */
final class AeronSearchSettings {
    static final String FILE = "aeron_search";
    private static final int ENABLE = 0, START = 1, DELAY = 2, POSITION = 3, SIZE = 4, MOTION = 5, PANEL = 6;
    // Keep the stored indices 0..5 for owners who picked a free position in aeron.11.
    static final int BELOW_EV = 6, ABOVE_GEAR = 7;
    private static final String[] KEYS = {"enabled", "start", "delay", "position", "size", "motion", "panel_side"};
    private static final int[] DEFAULTS = {1, 0, 1, BELOW_EV, 1, 1, 0};
    private static final int[] MILLIS = {3000, 5000, 10000, 0};
    private static final String[][] EN = {
            {"Off", "On"}, {"Magnifier", "Search card"}, {"3 s", "5 s", "10 s", "Never"},
            {"Top right", "Middle right", "Bottom right", "Top left", "Middle left", "Bottom left", "Below EV", "Above settings"},
            {"Small", "Normal", "Large"}, {"Off", "On"}, {"Auto", "Fixed right", "Fixed left"}
    };
    private static final String[][] TH = {
            {"ปิด", "เปิด"}, {"แว่นขยาย", "การ์ดค้นหา"}, {"3 วินาที", "5 วินาที", "10 วินาที", "ไม่พับอัตโนมัติ"},
            {"ขวาบน", "ขวากลาง", "ขวาล่าง", "ซ้ายบน", "ซ้ายกลาง", "ซ้ายล่าง", "ใต้ปุ่ม EV", "เหนือปุ่มตั้งค่า"},
            {"เล็ก", "ปกติ", "ใหญ่"}, {"ปิด", "เปิด"}, {"อัตโนมัติ", "ตรึงขวา", "ตรึงซ้าย"}
    };

    private static final String[][] ES = {
            {"Desactivado", "Activado"}, {"Lupa", "Tarjeta de búsqueda"}, {"3 s", "5 s", "10 s", "Nunca"},
            {"Arriba a la derecha", "Centro a la derecha", "Abajo a la derecha", "Arriba a la izquierda",
                    "Centro a la izquierda", "Abajo a la izquierda", "Debajo de EV", "Encima de Ajustes"},
            {"Pequeño", "Normal", "Grande"}, {"Desactivado", "Activado"}, {"Automático", "Fija a la derecha", "Fija a la izquierda"}
    };

    private static String[][] options(AppLanguage.Language language) {
        return language.isThai() ? TH : language.isSpanish() ? ES : EN;
    }

    final boolean enabled, startOpen, motion;
    final int delayMs, position, size, panelSide;

    AeronSearchSettings(SharedPreferences prefs) {
        enabled = index(prefs, ENABLE) == 1;
        startOpen = index(prefs, START) == 1;
        delayMs = MILLIS[index(prefs, DELAY)];
        position = index(prefs, POSITION);
        size = index(prefs, SIZE);
        motion = index(prefs, MOTION) == 1;
        panelSide = index(prefs, PANEL);
    }

    private static int index(SharedPreferences prefs, int key) {
        int value = prefs.getInt(KEYS[key], DEFAULTS[key]);
        return value >= 0 && value < EN[key].length ? value : DEFAULTS[key];
    }

    static void add(Activity host, LinearLayout content, M3.Colors colors, AppLanguage.Language language) {
        TextView row = M3.text(content.getContext(), 18, colors.onSurface, true);
        row.setText(language.choose("AE Smart Search  ›", "AE Smart Search  ·  ตั้งค่าการค้นหา  ›", "AE Smart Search  ·  Configurar búsqueda  ›"));
        int gap = Math.round(16 * content.getResources().getDisplayMetrics().density);
        row.setPadding(0, gap, 0, gap);
        M3.selectable(row, colors);
        row.setOnClickListener(v -> show(host, language));
        content.addView(row);
        content.addView(M3.divider(content.getContext(), colors),
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, gap / 16)));
    }

    private static void show(Activity host, AppLanguage.Language language) {
        if (host.isFinishing() || host.isDestroyed()) return;
        SharedPreferences prefs = host.getSharedPreferences(FILE, 0);
        String[] titles = language.choose(
                new String[]{"Smart Search", "Start with", "Fold after", "Search button", "Free button size", "Motion", "Search card position", "Reset search defaults"},
                new String[]{"ย่อช่องค้นหา", "เมื่อเปิดแอป", "พับเมื่อว่าง", "ตำแหน่งปุ่มค้นหา", "ขนาดปุ่มอิสระ", "ภาพเคลื่อนไหว", "ตำแหน่งกล่องค้นหา", "คืนค่าเริ่มต้น"},
                new String[]{"Búsqueda inteligente", "Mostrar al inicio", "Plegar tras", "Botón de búsqueda",
                        "Tamaño del botón libre", "Animación", "Posición de la tarjeta", "Restablecer la búsqueda"});
        String[][] options = options(language);
        String[] rows = titles.clone();
        for (int i = 0; i < KEYS.length; i++) rows[i] += "  ·  " + options[i][index(prefs, i)];
        new M3.Builder(host).setTitle("AE Smart Search").setItems(rows, (dialog, key) -> {
            if (host.isFinishing() || host.isDestroyed()) return;
            if (key == POSITION) {
                pickPosition(host, language, prefs);
                return;
            }
            if (key == KEYS.length) {
                // Explicit writes also notify attached views on Android 10.
                SharedPreferences.Editor editor = prefs.edit();
                for (int i = 0; i < KEYS.length; i++) editor.putInt(KEYS[i], DEFAULTS[i]);
                editor.apply();
                show(host, language);
                return;
            }
            new M3.Builder(host).setTitle(titles[key])
                    .setSingleChoiceItems(options[key], index(prefs, key), (choice, value) -> {
                        prefs.edit().putInt(KEYS[key], value).apply();
                        choice.dismiss();
                        show(host, language);
                    }).setNegativeButton(language.choose("Back", "กลับ", "Volver"), (d, i) -> show(host, language)).show();
        }).setNeutralButton(language.choose("Diagnostics", "บันทึกวินิจฉัย", "Diagnóstico"), (d, i) -> {
            if (host.isFinishing() || host.isDestroyed()) return;
            new M3.Builder(host).setTitle("AE Smart Search · 18")
                    .setMessage(AeronSearch.diagnostics(language))
                    .setNegativeButton(language.choose("Back", "กลับ", "Volver"), (back, j) -> show(host, language)).show();
        }).setNegativeButton(language.choose("Close", "ปิดหน้าต่าง", "Cerrar"), null).show();
    }

    private static void pickPosition(Activity host, AppLanguage.Language language, SharedPreferences prefs) {
        if (host.isFinishing() || host.isDestroyed()) return;
        M3.Builder builder = new M3.Builder(host);
        Context theme = builder.getContext();
        M3.Colors colors = builder.colors();
        LinearLayout row = new LinearLayout(theme);
        float dp = theme.getResources().getDisplayMetrics().density;
        int gap = Math.round(dp * 6);
        row.setPadding(gap * 2, gap, gap * 2, gap);
        int[] choice = {index(prefs, POSITION)};
        String[] labels = options(language)[POSITION];
        for (int position : new int[]{BELOW_EV, ABOVE_GEAR}) {
            LinearLayout tile = new LinearLayout(theme);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setFocusable(true);
            tile.setContentDescription(labels[position]);
            tile.addView(new Preview(theme, colors, position == ABOVE_GEAR),
                    new LinearLayout.LayoutParams(-1, Math.round(132 * dp)));
            TextView label = M3.text(theme, 16, colors.onSurface, true);
            label.setGravity(Gravity.CENTER);
            label.setMinHeight(Math.round(dp * 46));
            tile.addView(label);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1f);
            params.setMarginStart(gap);
            params.setMarginEnd(gap);
            row.addView(tile, params);
            tile.setOnClickListener(v -> {
                choice[0] = position;
                mark(row, labels, position, colors, dp);
            });
        }
        mark(row, labels, choice[0], colors, dp);
        builder.setTitle(language.choose("Search button", "ตำแหน่งปุ่มค้นหา", "Botón de búsqueda"))
                .setView(row)
                .setNeutralButton(language.choose("Other positions", "ตำแหน่งอื่น", "Otras posiciones"), (d, i) -> {
                    if (host.isFinishing() || host.isDestroyed()) return;
                    String[] free = java.util.Arrays.copyOf(labels, BELOW_EV);
                    new M3.Builder(host).setTitle(language.choose("Other positions", "ตำแหน่งอื่น", "Otras posiciones"))
                            .setSingleChoiceItems(free, choice[0] < BELOW_EV ? choice[0] : -1, (dialog, pos) -> {
                                prefs.edit().putInt(KEYS[POSITION], pos).apply();
                                dialog.dismiss();
                                show(host, language);
                            }).setNegativeButton(language.choose("Back", "กลับ", "Volver"), (dialog, j) -> pickPosition(host, language, prefs)).show();
                })
                .setNegativeButton(language.choose("Cancel", "ยกเลิก", "Cancelar"), (d, i) -> show(host, language))
                .setPositiveButton(language.choose("Apply", "ใช้ตำแหน่งนี้", "Aplicar"), (d, i) -> {
                    prefs.edit().putInt(KEYS[POSITION], choice[0]).apply();
                    show(host, language);
                }).show();
    }

    private static void mark(LinearLayout row, String[] labels, int chosen, M3.Colors colors, float dp) {
        for (int i = 0; i < row.getChildCount(); i++) {
            LinearLayout tile = (LinearLayout) row.getChildAt(i);
            int pos = i + BELOW_EV;
            boolean selected = chosen == pos;
            tile.setSelected(selected);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(16 * dp);
            bg.setColor(selected ? colors.secondaryContainer : colors.surface);
            bg.setStroke(Math.max(1, Math.round(dp * (selected ? 2 : 1))), selected ? colors.primary : colors.outline);
            tile.setBackground(bg);
            TextView label = (TextView) tile.getChildAt(1);
            label.setText((selected ? "◉  " : "○  ") + labels[pos]);
            label.setTextColor(selected ? colors.onSecondaryContainer : colors.onSurface);
        }
    }

    /** Small schematic map. The highlighted lens identifies the first or last slot. */
    private static final class Preview extends View {
        private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final M3.Colors colors;
        private final boolean above;

        Preview(Context context, M3.Colors colors, boolean above) {
            super(context);
            this.colors = colors;
            this.above = above;
        }

        @Override protected void onDraw(Canvas canvas) {
            if (getHeight() <= 0 || getWidth() <= 0) return;
            float unit = getHeight() / 132f;
            canvas.scale(unit, unit);
            float w = getWidth() / unit;
            pen.setStyle(Paint.Style.FILL);
            pen.setColor(colors.container);
            canvas.drawRoundRect(6, 6, w - 6, 130, 12, 12, pen);
            pen.setColor(colors.outlineVariant);
            pen.setStrokeWidth(3);
            for (int i = 0; i < 4; i++) {
                float y = 34 + 28 * i;
                canvas.drawLine(10, y, w - 10, y - 22, pen);
            }
            canvas.drawLine(w * .25f, 10, w * .45f, 126, pen);
            pen.setColor(colors.primary);
            pen.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(w * .53f, 102, w * .48f, 58, pen);
            canvas.drawLine(w * .48f, 58, w * .23f, 64, pen);
            canvas.drawCircle(w * .23f, 64, 5, pen);
            for (int i = 0; i < 6; i++) {
                boolean lens = i == (above ? 0 : 5);
                float x = w - 23, y = 20 + 19 * i;
                pen.setColor(lens ? colors.primary : colors.surface);
                canvas.drawCircle(x, y, lens ? 9 : 8, pen);
                if (lens) {
                    pen.setStyle(Paint.Style.STROKE);
                    pen.setColor(colors.onPrimary);
                    pen.setStrokeWidth(1.8f);
                    canvas.drawCircle(x - 1, y - 1, 3.4f, pen);
                    canvas.drawLine(x + 1.6f, y + 1.6f, x + 4.5f, y + 4.5f, pen);
                    pen.setStyle(Paint.Style.FILL);
                } else {
                    pen.setColor(colors.onSurfaceVariant);
                    canvas.drawCircle(x, y, 2.6f, pen);
                }
            }
        }
    }
}
