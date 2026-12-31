package app.morphe.extension.mapsautomotive.patches;

import android.app.Activity;
import android.content.Context;
import android.text.SpannableString;
import android.text.Spanned;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import app.morphe.extension.shared.Utils;

/**
 * Shows arrival and departure percentages with Pin + Meter throughout Maps.
 * The existing "number" preference selects AERON percentages and the guidance column.
 * MapChip handles the independent speed and current battery display.
 */
@SuppressWarnings("unused")
public final class BatteryIcon {
    private static final String TAG = "MorpheBatteryIcon";
    static final String MAPS = "maps", NUMBER = "number";
    private static final String PREFERENCES = "morphe_battery_icon", KEY_STYLE = "style", KEY_MAP = "map",
            KEY_MAP_PLACE = "map_place";
    /** The speed and battery on the map: the bottom corner (the default) or the top one. */
    private static final String BOTTOM = "bottom", TOP = "top";
    /** Until the owner chooses in the dialog: Pin + Meter, and the speed and battery on the map. */
    private static final String DEFAULT_STYLE = NUMBER;
    private static final boolean DEFAULT_MAP = true;
    /** Maps' text for an unknown battery is Integer.MIN_VALUE as a percentage ("-2,147,483,648%"): these digits. */
    private static final String MAPS_UNKNOWN_DIGITS = "2147483648";
    /** The speed and battery on the map, read once; null until then. */
    private static volatile Boolean mapOn;
    /** Its corner, read once; null until then. */
    private static volatile String mapPlace;
    /** The levels the battery draws; Maps shows no percentage below -99%. */
    private static final int LOWEST = -99, HIGHEST = 100;
    /** A sample level for the chooser. */
    private static final int SAMPLE = 72;

    private static volatile Boolean on;
    /** The stored choice, read once; null until then. */
    private static volatile String style;
    private static volatile int drawn, unread, unknown, lastLevel = Integer.MIN_VALUE;
    private static volatile String lastUnread;

    private BatteryIcon() {
    }

    /** Keep Maps' localized text, including spans and direction marks, for normal percentages. */
    public static CharSequence arrivalText(Object icon, CharSequence text) {
        try {
            if (text == null || !numbered() || hasMeter(text)) return text;
            int level = level(text);
            if (level == Integer.MIN_VALUE) {
                if (mapsUnknown(text)) {
                    unknown++;
                } else {
                    unread++;
                    lastUnread = text.length() > 16 ? text.subSequence(0, 16) + "…" : text.toString();
                }
                return text;
            }
            CharSequence display = meterText(text, level);
            drawn++;
            lastLevel = level;
            return display;
        } catch (Throwable error) {
            ReportLog.w(TAG, "percentage kept as Maps' text", error);
            return text;
        }
    }

    private static CharSequence meterText(CharSequence text, int level) {
        SpannableString display = new SpannableString(AeronBatteryUi.hasPercentSign(text) ? text : text + "%");
        display.setSpan(new AeronBatteryUi.MeterSpan(level), 0, display.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return display;
    }

    private static boolean hasMeter(CharSequence text) {
        return text instanceof Spanned && ((Spanned) text).getSpans(
                0, text.length(), AeronBatteryUi.MeterSpan.class).length != 0;
    }

    public static Object arrivalIcon(Object icon, CharSequence text) {
        try {
            return hasMeter(text) ? null : icon;
        } catch (Throwable error) {
            return icon;
        }
    }

    /** Charging stops use a separate departure text getter. */
    public static CharSequence departureText(CharSequence text) {
        if (text == null || text.length() == 0) return text;
        return arrivalText(null, text);
    }

    /** The departure icon getter receives Maps’ original text before the span is applied. */
    public static boolean numberedText(CharSequence text) {
        try {
            return text != null && text.length() > 0 && numbered() && level(text) != Integer.MIN_VALUE;
        } catch (Throwable error) {
            return false;
        }
    }

    /** Injection point: start of MapsActivity's onCreate; the speed and battery on the map and AERON guidance card follow Maps' screens from then. */
    public static void install(Activity activity) {
        MapChip.install(activity);
        AeronNavCard.install(activity);
    }

    /** Whether the speed and battery on the map are switched on in the dialog (on by default; off when unreadable). */
    static boolean mapOn(Context context) {
        Boolean value = mapOn;
        if (value != null) return value;
        boolean stored;
        try {
            stored = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getBoolean(KEY_MAP, DEFAULT_MAP);
        } catch (Throwable error) {
            stored = false;
        }
        mapOn = stored;
        return stored;
    }

    private static void setMapOn(Context context, boolean value) {
        mapOn = value;
        boolean saved = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putBoolean(KEY_MAP, value).commit();
        ReportLog.i(TAG, "speed and battery on the map switched " + (value ? "on" : "off") + " (saved " + saved + ")");
        MapChip.switched(value);
        ReportBuilder.saveSnapshot(context.getApplicationContext(), true);
    }

    /** Whether the speed and battery on the map go to the top corner (the dialog's choice), else the bottom one. */
    static boolean mapAtTop(Context context) {
        String value = mapPlace;
        if (value == null) {
            try {
                value = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(KEY_MAP_PLACE, BOTTOM);
            } catch (Throwable error) {
                value = BOTTOM;
            }
            value = TOP.equals(value) ? TOP : BOTTOM;
            mapPlace = value;
        }
        return TOP.equals(value);
    }

    // The pill moves at its next tick (0.5 s).
    private static void setMapPlace(Context context, String value) {
        mapPlace = value;
        boolean saved = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putString(KEY_MAP_PLACE, value).commit();
        ReportLog.i(TAG, "speed and battery on the map moved to the " + value + " (saved " + saved + ")");
        ReportBuilder.saveSnapshot(context.getApplicationContext(), true);
    }

    /** Whether the owner set [key] in the dialog; false before that (the default is in use) or when unreadable. */
    private static boolean chosen(Context context, String key) {
        try {
            return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).contains(key);
        } catch (Throwable error) {
            return false;
        }
    }

    /** Whether [text] is Maps' value for an unknown battery: its digits, in any script, are Integer.MIN_VALUE's. */
    static boolean mapsUnknown(CharSequence text) {
        StringBuilder digits = new StringBuilder(MAPS_UNKNOWN_DIGITS.length());
        for (int index = 0; index < text.length(); index++) {
            int digit = Character.digit(text.charAt(index), 10);
            if (digit < 0) continue;
            if (digits.length() == MAPS_UNKNOWN_DIGITS.length()) return false;
            digits.append((char) ('0' + digit));
        }
        return MAPS_UNKNOWN_DIGITS.contentEquals(digits);
    }

    /**
     * The whole percent in Maps' percentage text: one run of digits (any script's), at most three, with a minus sign
     * (- or the Unicode minus) anywhere before it for a negative value, within -99..100; else Integer.MIN_VALUE.
     */
    static int level(CharSequence text) {
        int value = 0, digits = 0, runs = 0;
        boolean negative = false, inRun = false, minusBefore = false;
        for (int index = 0; index < text.length(); index++) {
            char c = text.charAt(index);
            int digit = Character.digit(c, 10);
            if (digit >= 0) {
                if (!inRun) {
                    runs++;
                    if (runs > 1) return Integer.MIN_VALUE;
                    negative = minusBefore;
                    inRun = true;
                }
                if (++digits > 3) return Integer.MIN_VALUE;
                value = value * 10 + digit;
            } else {
                // Maps' percentage has no letters in any language: a letter means a sentence ("Leave with 79%").
                if (Character.isLetter(c)) return Integer.MIN_VALUE;
                inRun = false;
                if (runs == 0 && (c == '-' || c == '−')) minusBefore = true;
            }
        }
        if (runs != 1) return Integer.MIN_VALUE;
        int level = negative ? -value : value;
        return level < LOWEST || level > HIGHEST ? Integer.MIN_VALUE : level;
    }

    /** Whether the percentage style is in use: the switch on and the choice made. */
    static boolean numbered() {
        Boolean feature = on;
        if (feature == null) feature = decide();
        if (!feature) return false;
        String current = style;
        if (current == null) {
            if (!Utils.isContextSet()) return false;
            current = readStyle(Utils.getContext());
        }
        return NUMBER.equals(current);
    }

    private static synchronized boolean decide() {
        Boolean feature = on;
        if (feature == null) {
            feature = SafeMode.on(SafeMode.BATTERY_ICON);
            on = feature;
            ReportLog.i(TAG, "Battery icon " + (feature ? "on" : "off (switched off)"));
        }
        return feature;
    }

    /**
     * The stored choice, else the default (Pin + Meter), kept for the process; Maps' icon when it cannot be
     * read yet or at all.
     */
    private static String readStyle(Context context) {
        if (context == null) return MAPS;
        String value;
        try {
            value = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(KEY_STYLE, DEFAULT_STYLE);
        } catch (Throwable error) {
            ReportLog.w(TAG, "choice unreadable, Maps' icon", error);
            value = MAPS;
        }
        String choice = NUMBER.equals(value) ? NUMBER : MAPS;
        style = choice;
        ReportLog.i(TAG, "Battery icon: " + choice + (chosen(context, KEY_STYLE) ? "" : " (default)"));
        return choice;
    }

    private static String stored(Context context) {
        String current = style;
        return current != null ? current : readStyle(context);
    }

    // Settings row. The patch adds it to Maps' Settings list.

    /** Injection point: the row title. */
    public static String getSettingsTitle(Context context) {
        return UiDensityPatch.language(context).choose("AE · Search & battery", "AE · การค้นหาและแบตเตอรี่", "AE · Búsqueda y batería");
    }

    /** Injection point: the row subtitle, the current choice. */
    public static String getSettingsSummary(Context context) {
        AppLanguage.Language language = UiDensityPatch.language(context);
        if (!SafeMode.on(context, SafeMode.BATTERY_ICON)) {
            return language.choose("Maps' icon for now (back on in ", "ใช้ไอคอนของ Maps ชั่วคราว (เปิดคืนใน ",
                    "Icono de Maps por ahora (se reactiva en ")
                    + ReportPatch.reportPlace(context, language) + ")";
        }
        return choiceLabel(stored(context), language);
    }

    /**
     * Injection point: the row's click action. The container view of the Settings screen, if the patch found one,
     * gives the activity when the given context is not one.
     */
    public static Runnable getSettingsAction(Context context, View container) {
        return () -> showSettings(context, container);
    }

    private static String choiceLabel(String choice, AppLanguage.Language language) {
        if (NUMBER.equals(choice)) return language.choose("Pin + Meter", "หมุดและแถบแบต", "Marcador e indicador");
        return language.choose("Maps' icon", "ไอคอนของ Maps", "Icono de Maps");
    }

    private static void showSettings(Context context, View container) {
        Activity activity = UiDensityPatch.findActivity(context);
        if (activity == null && container != null) activity = UiDensityPatch.findActivity(container.getContext());
        if (activity == null || activity.isFinishing()) {
            ReportLog.w(TAG, "No activity for the battery icon dialog: " + context);
            return;
        }
        Activity host = activity;
        AppLanguage.Language language = UiDensityPatch.language(host);
        M3.Builder builder = new M3.Builder(host).setTitle(getSettingsTitle(host));
        // The builder's context and colors (Maps' night or day), so the views match the dialog.
        Settings views = new Settings(host, builder.getContext(), builder.colors(), language);
        M3.Dialog dialog = builder.setView(views.root).setPositiveButton(language.choose("Close", "ปิดหน้าต่าง", "Cerrar"), null).create();
        views.dialog = dialog;
        dialog.show();
    }

    /**
     * The Settings dialog: the battery's look (Maps' icon or Pin + Meter; Maps restarts for a change) as a
     * segmented button, then the speed and battery on the map as a switch and its corner as a segmented button, both
     * applied at once.
     */
    private static final class Settings {
        final ScrollView root;
        M3.Dialog dialog;
        private final Activity host;
        private final Context themed;
        private final M3.Colors colors;
        private final AppLanguage.Language language;
        private final M3.Switch mapToggle;
        private final LinearLayout mapRow, placeRow;
        private final TextView mapStatus;
        private final TextView[] places;

        Settings(Activity host, Context themed, M3.Colors colors, AppLanguage.Language language) {
            this.host = host;
            this.themed = themed;
            this.colors = colors;
            this.language = language;
            LinearLayout content = new LinearLayout(themed);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(px(24), px(8), px(24), px(8));
            root = new ScrollView(themed);
            root.addView(content);
            AeronSearchSettings.add(host, content, colors, language.isThai());

            TextView label = M3.label(themed, colors, language.choose("Battery on arrival", "แบตเมื่อไปถึง", "Batería al llegar"));
            label.setPadding(0, 0, 0, px(8));
            content.addView(label);
            String current = stored(host);
            String[] choices = {MAPS, NUMBER};
            LinearLayout row = new LinearLayout(themed);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < choices.length; i++) {
                String choice = choices[i];
                TextView segment = M3.text(themed, 15, colors.onSurface, false);
                segment.setGravity(Gravity.CENTER);
                segment.setMinHeight(px(48));
                segment.setPadding(px(8), px(4), px(8), px(4));
                segment.setText(NUMBER.equals(choice) ? withSample(choiceLabel(choice, language)) : choiceLabel(choice, language));
                segment.setOnClickListener(view -> choose(choice, current));
                // The segments share their border: the second overlaps the first by the stroke.
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
                params.setMargins(i == 0 ? 0 : -Math.max(1, px(1)), px(4), 0, px(4));
                row.addView(segment, params);
                M3.segment(segment, colors, choice.equals(current), i == 0, i == choices.length - 1);
            }
            content.addView(row);
            TextView caption = M3.text(themed, 14, colors.onSurfaceVariant, false);
            caption.setLineSpacing(0, 1.2f);
            caption.setPadding(0, px(4), 0, px(12));
            caption.setText(language.choose("Where Maps shows the percentage beside its battery icon: the guidance card, search results and chargers."
                    + " Maps restarts for a change.",
                    "ที่ Maps แสดง % ข้างไอคอนแบต เช่น การ์ดนำทาง ผลค้นหา และจุดชาร์จ Maps จะเริ่มใหม่เมื่อเปลี่ยน",
                    "Donde Maps muestra el porcentaje junto a su icono de batería: la tarjeta de indicaciones, los resultados"
                    + " de búsqueda y los cargadores. Maps se reinicia para aplicar el cambio."));
            content.addView(caption);
            View divider = M3.divider(themed, colors);
            content.addView(divider, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, px(1))));

            // The speed and battery on the map. The whole row is the touch target.
            mapRow = new LinearLayout(themed);
            mapRow.setOrientation(LinearLayout.HORIZONTAL);
            mapRow.setGravity(Gravity.CENTER_VERTICAL);
            mapRow.setMinimumHeight(px(64));
            mapRow.setPadding(0, px(8), 0, px(8));
            M3.selectable(mapRow, colors);
            LinearLayout texts = new LinearLayout(themed);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView title = M3.text(themed, 18, colors.onSurface, false);
            title.setText(language.choose("Speed and battery on the map", "ความเร็วและแบตบนแผนที่", "Velocidad y batería en el mapa"));
            texts.addView(title);
            mapStatus = M3.text(themed, 14, colors.onSurfaceVariant, false);
            mapStatus.setLineSpacing(0, 1.2f);
            texts.addView(mapStatus);
            mapRow.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            mapToggle = new M3.Switch(themed, colors);
            mapToggle.setClickable(false);
            mapToggle.setFocusable(false);
            mapRow.addView(mapToggle, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            mapRow.setOnClickListener(view -> {
                if (!mapRow.isEnabled()) return;
                setMapOn(host, !mapOn(host));
                update();
            });
            content.addView(mapRow);

            // Its corner, on the side away from Maps' cards: the bottom one first (the default).
            boolean right = MapChip.onRight();
            String[] corners = {BOTTOM, TOP};
            placeRow = new LinearLayout(themed);
            placeRow.setOrientation(LinearLayout.HORIZONTAL);
            placeRow.setPadding(0, 0, 0, px(8));
            places = new TextView[corners.length];
            for (int i = 0; i < corners.length; i++) {
                String corner = corners[i];
                TextView segment = M3.text(themed, 15, colors.onSurface, false);
                segment.setGravity(Gravity.CENTER);
                segment.setMinHeight(px(48));
                segment.setPadding(px(8), px(4), px(8), px(4));
                segment.setText(MapChip.cornerLabel(TOP.equals(corner), right, language));
                segment.setOnClickListener(view -> {
                    if (TOP.equals(corner) == mapAtTop(host)) return;
                    setMapPlace(host, corner);
                    update();
                });
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
                params.setMargins(i == 0 ? 0 : -Math.max(1, px(1)), px(4), 0, px(4));
                placeRow.addView(segment, params);
                places[i] = segment;
            }
            content.addView(placeRow);
            update();
        }

        private void choose(String choice, String current) {
            if (choice.equals(current)) return;
            if (dialog != null) dialog.dismiss();
            if (SafeMode.on(host, SafeMode.BATTERY_ICON)) confirmRestart(host, choice);
            else saveForLater(host, choice);
        }

        private void update() {
            boolean on = mapOn(host);
            mapToggle.setChecked(on);
            // Where the pill can never show, the row says why and does not switch.
            String unavailable = null;
            if (!SafeMode.on(host, SafeMode.BATTERY_ICON) || !MapChip.installed()) {
                unavailable = language.choose("Off for now (back on in ", "ปิดชั่วคราว (เปิดคืนใน ", "Desactivado por ahora (se reactiva en ")
                        + ReportPatch.reportPlace(host, language) + ")";
            } else if (!BydBatteryPatch.reads()) {
                unavailable = language.choose("Needs BYD battery running", "ใช้ได้เมื่อแบตเตอรี่ BYD ทำงาน",
                        "Necesita que Batería BYD esté activa");
            }
            mapRow.setEnabled(unavailable == null);
            mapToggle.setEnabled(unavailable == null);
            if (unavailable != null) {
                mapStatus.setText(unavailable);
            } else if (!on) {
                mapStatus.setText(language.choose("Off", "ปิดอยู่", "Desactivado"));
            } else {
                mapStatus.setText(language.choose("No speed in P. Tap it for BYD battery.", "ไม่มีความเร็วตอนเกียร์ P แตะเพื่อเปิดแบต BYD",
                        "Sin velocidad en P. Tócalo para Batería BYD."));
            }
            // The corner only while the pill can show.
            placeRow.setVisibility(unavailable == null && on ? View.VISIBLE : View.GONE);
            boolean top = mapAtTop(host);
            for (int i = 0; i < places.length; i++) {
                M3.segment(places[i], colors, (i == 1) == top, i == 0, i == places.length - 1);
            }
        }

        private static CharSequence withSample(String name) {
            return android.text.TextUtils.concat(name, "  ", meterText(SAMPLE + "%", SAMPLE));
        }

        private int px(int dp) {
            return Math.round(dp * themed.getResources().getDisplayMetrics().density);
        }
    }

    // Maps keeps the battery values it built, so the app restarts to use a new choice everywhere.
    private static void confirmRestart(Activity activity, String choice) {
        AppLanguage.Language language = UiDensityPatch.language(activity);
        String label = choiceLabel(choice, language);
        new M3.Builder(activity)
                .setTitle(getSettingsTitle(activity))
                .setMessage(language.choose("Maps restarts to use " + label + ". Active navigation stops.",
                        "Maps จะเริ่มใหม่เพื่อใช้" + label + " การนำทางที่กำลังทำงานจะหยุด",
                        "Maps se reiniciará para usar " + label + ". La navegación activa se detendrá."))
                .setPositiveButton(language.choose("Restart", "เริ่มใหม่", "Reiniciar"), (dialog, which) -> {
                    // commit, not apply: the process exits right after.
                    boolean saved = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                            .edit().putString(KEY_STYLE, choice).commit();
                    ReportLog.i(TAG, "Battery icon set to " + choice + " (saved " + saved + "), restarting");
                    Utils.restartApp(activity);
                })
                .setNegativeButton(language.choose("Cancel", "ยกเลิก", "Cancelar"), null)
                .show();
    }

    // While the switch is off this process uses Maps' icon whatever is stored, so a restart would change nothing: the
    // choice is saved for the next process with the switch on.
    private static void saveForLater(Activity activity, String choice) {
        boolean saved = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .edit().putString(KEY_STYLE, choice).commit();
        style = choice;
        ReportLog.i(TAG, "Battery icon set to " + choice + " (saved " + saved + ") while switched off, no restart");
        ReportBuilder.saveSnapshot(activity.getApplicationContext(), true);
        AppLanguage.Language language = UiDensityPatch.language(activity);
        new M3.Builder(activity)
                .setTitle(getSettingsTitle(activity))
                .setMessage(language.choose("Saved. " + choiceLabel(choice, language) + " is used once Battery icon is switched on again in "
                                + ReportPatch.reportPlace(activity, language) + ".",
                        "บันทึกแล้ว จะใช้" + choiceLabel(choice, language) + " เมื่อเปิดไอคอนแบตเตอรี่อีกครั้งใน "
                                + ReportPatch.reportPlace(activity, language),
                        "Guardado. " + choiceLabel(choice, language) + " se usará cuando Icono de batería se reactive en "
                                + ReportPatch.reportPlace(activity, language) + "."))
                .setPositiveButton(language.choose("OK", "ตกลง", "Aceptar"), null)
                .show();
    }

    /** For the problem report (main process). */
    static JSONObject report(Context context) throws JSONException {
        Boolean feature = on;
        String unreadText = lastUnread;
        int level = lastLevel;
        JSONObject map = MapChip.report(context).put("chosen", chosen(context, KEY_MAP))
                .put("place_chosen", chosen(context, KEY_MAP_PLACE));
        return new JSONObject()
                .put("on", feature != null ? feature : JSONObject.NULL)
                .put("style", stored(context))
                .put("style_chosen", chosen(context, KEY_STYLE))
                .put("drawn", drawn)
                .put("last_level", level != Integer.MIN_VALUE ? level : JSONObject.NULL)
                .put("unread", unread)
                .put("last_unread", unreadText != null ? unreadText : JSONObject.NULL)
                .put("unknown", unknown)
                .put("map", map)
                .put("nav_card", AeronNavCard.report());
    }
}
