package app.morphe.extension.mapsautomotive.patches;

import android.app.Activity;
import android.content.SharedPreferences;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Indices are stored in a separate file so reset never changes battery or Maps preferences. */
final class AeronSearchSettings {
    static final String FILE = "aeron_search";
    private static final int ENABLE = 0, START = 1, DELAY = 2, POSITION = 3, SIZE = 4, MOTION = 5;
    private static final String[] KEYS = {"enabled", "start", "delay", "position", "size", "motion"};
    private static final int[] DEFAULTS = {1, 0, 1, 0, 1, 1};
    private static final int[] MILLIS = {3000, 5000, 10000, 0};
    private static final String[][] EN = {
            {"Off", "On"}, {"Magnifier", "Search card"}, {"3 s", "5 s", "10 s", "Never"},
            {"Top right", "Middle right", "Bottom right", "Top left", "Middle left", "Bottom left"},
            {"Small", "Normal", "Large"}, {"Off", "On"}
    };
    private static final String[][] TH = {
            {"ปิด", "เปิด"}, {"แว่นขยาย", "การ์ดค้นหา"}, {"3 วินาที", "5 วินาที", "10 วินาที", "ไม่พับอัตโนมัติ"},
            {"ขวาบน", "ขวากลาง", "ขวาล่าง", "ซ้ายบน", "ซ้ายกลาง", "ซ้ายล่าง"},
            {"เล็ก", "ปกติ", "ใหญ่"}, {"ปิด", "เปิด"}
    };

    final boolean enabled, startOpen, motion;
    final int delayMs, position, size;

    AeronSearchSettings(SharedPreferences prefs) {
        enabled = index(prefs, ENABLE) == 1;
        startOpen = index(prefs, START) == 1;
        delayMs = MILLIS[index(prefs, DELAY)];
        position = index(prefs, POSITION);
        size = index(prefs, SIZE);
        motion = index(prefs, MOTION) == 1;
    }

    private static int index(SharedPreferences prefs, int key) {
        int value = prefs.getInt(KEYS[key], DEFAULTS[key]);
        return value >= 0 && value < EN[key].length ? value : DEFAULTS[key];
    }

    static void add(Activity host, LinearLayout content, M3.Colors colors, boolean thai) {
        TextView row = M3.text(content.getContext(), 18, colors.onSurface, true);
        row.setText(thai ? "AE Smart Search  ·  ตั้งค่าการค้นหา  ›" : "AE Smart Search  ›");
        int gap = Math.round(16 * content.getResources().getDisplayMetrics().density);
        row.setPadding(0, gap, 0, gap);
        M3.selectable(row, colors);
        row.setOnClickListener(v -> show(host, thai));
        content.addView(row);
        content.addView(M3.divider(content.getContext(), colors),
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, gap / 16)));
    }

    private static void show(Activity host, boolean thai) {
        SharedPreferences prefs = host.getSharedPreferences(FILE, 0);
        String[] titles = thai
                ? new String[]{"ย่อช่องค้นหา", "เมื่อเปิดแอป", "พับเมื่อว่าง", "ตำแหน่ง", "ขนาดปุ่ม", "ภาพเคลื่อนไหว", "คืนค่าเริ่มต้น"}
                : new String[]{"Smart Search", "Start with", "Fold after", "Position", "Button size", "Motion", "Reset search defaults"};
        String[][] options = thai ? TH : EN;
        String[] rows = titles.clone();
        for (int i = 0; i < KEYS.length; i++) rows[i] += "  ·  " + options[i][index(prefs, i)];
        new M3.Builder(host).setTitle("AE Smart Search").setItems(rows, (dialog, key) -> {
            if (key == KEYS.length) {
                // Explicit writes also notify attached views on Android 10.
                SharedPreferences.Editor editor = prefs.edit();
                for (int i = 0; i < KEYS.length; i++) editor.putInt(KEYS[i], DEFAULTS[i]);
                editor.apply();
                show(host, thai);
                return;
            }
            new M3.Builder(host).setTitle(titles[key])
                    .setSingleChoiceItems(options[key], index(prefs, key), (choice, value) -> {
                        prefs.edit().putInt(KEYS[key], value).apply();
                        choice.dismiss();
                        show(host, thai);
                    }).setNegativeButton(thai ? "กลับ" : "Back", (d, i) -> show(host, thai)).show();
        }).setNegativeButton(thai ? "ปิดหน้าต่าง" : "Close", null).show();
    }
}
