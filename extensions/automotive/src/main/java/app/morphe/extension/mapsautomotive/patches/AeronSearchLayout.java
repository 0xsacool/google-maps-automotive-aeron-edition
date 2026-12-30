package app.morphe.extension.mapsautomotive.patches;

import android.app.Activity;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;

/** Window coordinates are converted to the overlay's coordinates once per layout. */
final class AeronSearchLayout {
    private final Activity host;
    private final View overlay;
    private final int barId, evId, muteId, zoomId;
    private final int[] origin = new int[2], at = new int[2];
    private final Rect bounds = new Rect(), rail = new Rect(), button = new Rect(), card = new Rect();
    private final Rect available = new Rect();
    private View shiftedBar, observedBar, observedEv;
    private int gearX, gearY, evY;
    private boolean evShown;
    private float appliedBarY, observedBarY;
    private boolean gearShown;
    boolean docked;

    int x, y, size;
    float targetX, targetY, slideX, slideY;

    AeronSearchLayout(Activity host, View overlay) {
        this.host = host;
        this.overlay = overlay;
        barId = MapLayer.id(host, "one_bar_ellipsizing_container");
        evId = MapLayer.id(host, "map_buttons_view_evcs_layer_map_filters_screen_container");
        muteId = MapLayer.id(host, "map_buttons_view_mute_container");
        zoomId = MapLayer.id(host, "zoom_widget_view");
    }

    private int dp(int value) {
        return Math.round(value * overlay.getResources().getDisplayMetrics().density);
    }

    private static int clamp(int value, int low, int high) {
        return Math.max(low, Math.min(high, value));
    }

    private static boolean visible(View v) {
        return v != null && v.isShown() && v.getWidth() > 0 && v.getHeight() > 0;
    }

    private void rect(View view, Rect out) {
        view.getLocationInWindow(at);
        int left = at[0] - origin[0], top = at[1] - origin[1];
        out.set(left, top, left + view.getWidth(), top + view.getHeight());
    }

    // Even unclipped drawing cannot receive pointer events outside an ancestor's bounds.
    private void limits(View view) {
        available.set(bounds);
        for (Object p = view.getParent(); p instanceof View; p = ((View) p).getParent()) {
            View parent = (View) p;
            rect(parent, button);
            if (parent instanceof ViewGroup && ((ViewGroup) parent).getClipToPadding()) {
                button.left += parent.getPaddingLeft();
                button.right -= parent.getPaddingRight();
                button.top += parent.getPaddingTop();
                button.bottom -= parent.getPaddingBottom();
            }
            if (!available.intersect(button)) {
                available.setEmpty();
                return;
            }
        }
    }

    // Property animations and INVISIBLE changes need not trigger a layout pass.
    boolean barDrifted(View gear) {
        if (gearShown != visible(gear) || evShown != visible(observedEv)) return true;
        if (!gearShown) return false;
        if (observedBar != null && (!visible(observedBar)
                || observedBar.getTranslationY() != observedBarY)) return true;
        // A translated ancestor can move the whole rail without changing its own Y.
        gear.getLocationInWindow(at);
        if (at[0] != gearX || at[1] != gearY) return true;
        if (!evShown) return false;
        observedEv.getLocationInWindow(at);
        return at[1] != evY;
    }

    void restore() {
        if (shiftedBar != null && shiftedBar.getTranslationY() == appliedBarY) {
            shiftedBar.setTranslationY(0f);
        }
        shiftedBar = null;
        observedBar = null;
        observedEv = null;
        evShown = false;
        gearShown = false;
    }

    private ViewGroup columnOf(View gear) {
        if (barId == 0) return null;
        Object ancestor = gear.getParent();
        while (ancestor instanceof View && ((View) ancestor).getId() != barId) {
            ancestor = ((View) ancestor).getParent();
        }
        return ancestor instanceof ViewGroup && visible((View) ancestor) ? (ViewGroup) ancestor : null;
    }

    boolean startupReady(View gear, int position) {
        if (!visible(gear)) return false;
        if (position < AeronSearchSettings.BELOW_EV) return true;
        if (evId == 0) return false;
        ViewGroup column = columnOf(gear);
        return column != null && visible(column.findViewById(evId));
    }

    private boolean toolbar(View gear, AeronSearchSettings settings) {
        restore();
        rail.setEmpty();
        gearShown = visible(gear);
        if (!gearShown) return false;
        rect(gear, rail);
        int diameter = rail.width();
        if (diameter < dp(32) || diameter > dp(96) || !bounds.contains(rail)) {
            rail.setEmpty();
            return false;
        }
        ViewGroup column = columnOf(gear);
        if (column == null || column.getWidth() > diameter * 2) return false;
        observedBar = column;
        observedBarY = column.getTranslationY();
        int gap = dp(8);
        View mute = muteId == 0 ? null : column.findViewById(muteId);
        if (visible(mute)) {
            rect(mute, button);
            gap = clamp(button.centerY() - rail.centerY() - diameter, dp(4), dp(16));
        }
        // Respect optional buttons and vertical gaps even when EV filters are unavailable.
        View ev = evId == 0 ? null : column.findViewById(evId);
        observedEv = ev;
        boolean gearFirst = true;
        int bottom = rail.bottom;
        if (visible(ev)) {
            rect(ev, button);
            if (button.height() <= diameter * 2) bottom = Math.max(bottom, button.bottom);
        }
        for (int i = 0; i < column.getChildCount(); i++) {
            View child = column.getChildAt(i);
            if (!visible(child)) continue;
            rect(child, button);
            if (button.height() > diameter * 2 || Math.abs(button.centerX() - rail.centerX()) > diameter / 2) continue;
            if (button.centerY() < rail.top) gearFirst = false;
            bottom = Math.max(bottom, button.bottom);
        }
        rail.bottom = bottom;
        if (settings.position < AeronSearchSettings.BELOW_EV) return false;
        int pitch = diameter + gap;
        int end = bottom + pitch;
        if (end > bounds.bottom - dp(6)) return false;
        View zoom = zoomId == 0 ? null : host.findViewById(zoomId);
        if (visible(zoom)) {
            rect(zoom, button);
            if (button.intersects(rail.left, rail.bottom, rail.right, end)) return false;
        }
        int[] chip = MapChip.inWindow(overlay);
        if (chip != null && MapChip.onRight() == (rail.centerX() > bounds.centerX())
                && end + dp(6) > chip[0] - origin[1] && rail.bottom < chip[1] - origin[1]) return false;
        size = diameter;
        x = rail.left;
        y = bottom + gap;
        // Never capture a transient translation owned by Maps or displace a mic above the gear.
        if (settings.position == AeronSearchSettings.ABOVE_GEAR && gearFirst && observedBarY == 0f) {
            limits(column);
            if (available.contains(rail.left, rail.top, rail.right, end)) {
                shiftedBar = column;
                observedBarY = appliedBarY = pitch;
                column.setTranslationY(appliedBarY);
                y = rail.top;
            }
        }
        rail.bottom = end;
        return true;
    }

    private void freeButton(int pos, int scale) {
        boolean right = pos < 3;
        int slot = pos % 3;
        int margin = dp(14);
        int normal = rail.isEmpty() ? dp(56) : rail.width();
        size = Math.max(dp(48), normal + (scale - 1) * dp(10));
        x = right ? bounds.right - margin - size : bounds.left + margin;
        if (!rail.isEmpty() && right == (rail.centerX() > bounds.centerX())) {
            x = right ? rail.left - dp(10) - size : rail.right + dp(10);
        }
        y = slot == 0 ? bounds.top + margin : slot == 1 ? bounds.centerY() - size / 2
                : bounds.bottom - margin - size - (right ? 0 : dp(36));
        int[] chip = MapChip.inWindow(overlay);
        if (chip != null && MapChip.onRight() == right && y + size + dp(8) > chip[0] - origin[1]
                && y < chip[1] - origin[1] + dp(8)) {
            y = slot == 0 ? chip[1] - origin[1] + dp(8) : chip[0] - origin[1] - dp(8) - size;
        }
        x = clamp(x, bounds.left, bounds.right - size);
        y = clamp(y, bounds.top, bounds.bottom - size);
    }

    void place(View panel, View gear, AeronSearchSettings settings) {
        overlay.getLocationInWindow(origin);
        bounds.set(0, 0, overlay.getWidth(), overlay.getHeight());
        overlay.getWindowVisibleDisplayFrame(button);
        overlay.getLocationOnScreen(at);
        button.offset(-at[0], -at[1]);
        if (!button.isEmpty()) bounds.intersect(button);
        docked = toolbar(gear, settings);
        // Snapshot only after the optional shift for the above-settings slot.
        if (gearShown) {
            gear.getLocationInWindow(at);
            gearX = at[0];
            gearY = at[1];
        }
        evShown = visible(observedEv);
        if (evShown) {
            observedEv.getLocationInWindow(at);
            evY = at[1];
        }
        int pos = settings.position;
        if (!docked) {
            if (pos >= AeronSearchSettings.BELOW_EV) {
                pos = !rail.isEmpty() && rail.centerX() <= bounds.centerX() ? 3 : 0;
            }
            freeButton(pos, settings.size);
        }
        if (panel == null) return; // The toolbar can be ready before the home card.
        boolean right = settings.panelSide == 0 ? x + size / 2 >= bounds.centerX() : settings.panelSide == 1;
        int slot = docked ? (y == rail.top ? 0 : 1) : pos % 3;
        limits(panel);
        rect(panel, card);
        int naturalX = card.left - Math.round(panel.getTranslationX());
        int naturalY = card.top - Math.round(panel.getTranslationY());
        int gap = dp(10);
        int left = available.left, last = available.right - card.width();
        if (!rail.isEmpty()) {
            if (rail.centerX() > bounds.centerX()) last = Math.min(last, rail.left - gap - card.width());
            else left = Math.max(left, rail.right + gap);
        }
        int desiredX = right ? Math.min(last, bounds.right - gap - card.width()) : Math.max(left, bounds.left + gap);
        int low = available.top, high = available.bottom - card.height();
        int desiredY = slot == 0 ? bounds.top + dp(60) : slot == 1 ? bounds.centerY() - card.height() / 2
                : bounds.bottom - dp(16) - card.height();
        if (docked && slot != 0) desiredY = y + size - card.height() + dp(12);
        int px = last < left ? naturalX : clamp(desiredX, left, last);
        int py = high < low ? naturalY : clamp(desiredY, low, high);
        targetX = px - naturalX;
        targetY = py - naturalY;
        slideX = slot == 0 ? 0 : (right ? 1 : -1) * Math.min(dp(76), card.width() * .24f);
        slideY = slot == 0 ? -Math.min(dp(54), card.height() * .24f) : 0;
    }
}
