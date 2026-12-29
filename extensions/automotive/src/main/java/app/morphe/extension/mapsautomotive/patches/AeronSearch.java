package app.morphe.extension.mapsautomotive.patches;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;

/** Home suggestions only. Maps keeps its view hierarchy, listeners and destination entry screen. */
final class AeronSearch extends FrameLayout implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static final String TAG = "AeronSearch";
    private final Activity host;
    private final FrameLayout root;
    private final SharedPreferences prefs;
    private final AccessibilityManager accessibility;
    private final Lens lens;
    private final int boxId, cardId, holderId, containerId, sceneId, gearId, inputId, editId, guidanceId;
    private final int[] location = new int[2], origin = new int[2];
    private final Rect hit = new Rect();
    private final Runnable timeout = this::onTimeout;
    private AeronSearchSettings settings;
    private View panel, box, gear, input, edit, guidance, pendingPanel;
    private boolean dirty = true, expanded, disposed;
    private boolean focusBlocked;
    private int originalAccess, originalFocus, originalDescendants;
    private float originalX, progress, pendingX;
    private Rect originalClip;
    private ValueAnimator motion;

    static AeronSearch install(Activity activity) {
        try {
            View content = activity.findViewById(android.R.id.content);
            if (!(content instanceof FrameLayout)) return null;
            AeronSearch overlay = new AeronSearch(activity, (FrameLayout) content);
            if (overlay.boxId == 0) return null;
            overlay.root.addView(overlay, new LayoutParams(-1, -1));
            overlay.prefs.registerOnSharedPreferenceChangeListener(overlay);
            return overlay;
        } catch (Throwable error) {
            ReportLog.w(TAG, "Keeping native search", error);
            return null;
        }
    }

    private AeronSearch(Activity activity, FrameLayout root) {
        super(activity);
        host = activity;
        this.root = root;
        prefs = host.getSharedPreferences(AeronSearchSettings.FILE, 0);
        settings = new AeronSearchSettings(prefs);
        accessibility = host.getSystemService(AccessibilityManager.class);
        boxId = id("main_suggested_destinations_search_box");
        cardId = id("main_suggested_destinations_card");
        holderId = id("overlay_main_view_holder");
        containerId = id("main_maps_cards_container");
        sceneId = id("scene_card");
        gearId = id("map_buttons_view_settings_button");
        inputId = id("destination_input_search_box");
        editId = id("destination_input_keyboard_search_edit_text");
        guidanceId = id(AeronNavCard.ID_CARD);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        lens = new Lens(activity);
        lens.setVisibility(INVISIBLE);
        lens.setOnClickListener(v -> change(true));
        addView(lens, new LayoutParams(dp(56), dp(56), Gravity.TOP | Gravity.LEFT));
    }

    private int id(String name) {
        return MapLayer.id(host, name);
    }

    private int dp(int n) {
        return Math.round(getResources().getDisplayMetrics().density * n);
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        if (disposed) return;
        settings = new AeronSearchSettings(prefs);
        release();
        dirty = true;
        invalidate();
    }

    void layoutChanged() {
        dirty = true;
    }

    private static boolean shown(View v) {
        return v != null && v.isAttachedToWindow() && v.isShown() && v.getWidth() > 0 && v.getHeight() > 0;
    }

    private View find(int id) {
        return id == 0 ? null : root.findViewById(id);
    }

    // Lifu in 300005.E can wrap the home suggestions in a rounded scene_card.
    // Move that surface with the contents, but never a shared host or a different scene.
    private View findPanel() {
        View candidate = null;
        boolean outsideCard = false;
        for (View v = box; v != null && v != root; ) {
            int id = v.getId();
            if (id == holderId || id == containerId || v == this) break;
            boolean scene = sceneId != 0 && id == sceneId;
            if (v.getWidth() < box.getWidth() || v.getHeight() < box.getHeight()
                    || v.getWidth() > box.getWidth() + dp(112)
                    || v.getWidth() >= getWidth() || v.getHeight() >= getHeight()) {
                // During a resize, an intermediate wrapper can still have its old size.
                // Stop selecting candidates, but keep checking for an enclosing scene.
                outsideCard = true;
            }
            if (scene) {
                // Only the ancestor of the home search box qualifies. Other cards can
                // reuse this ID, so a window-wide findViewById(sceneId) is unsafe.
                return !outsideCard && v != box ? v : null;
            }
            if (!outsideCard && v != box
                    && (id == cardId || v.getHeight() > box.getHeight() + dp(12) || candidate != null)) {
                candidate = v;
            }
            v = v.getParent() instanceof View ? (View) v.getParent() : null;
        }
        return candidate;
    }

    private boolean editing() {
        View focus = host.getCurrentFocus();
        return focus != null && focus.onCheckIsTextEditor();
    }

    void syncSearch() {
        if (disposed) return;
        try {
            if (!settings.enabled || !SafeMode.on(host, SafeMode.BATTERY_ICON)) {
                release();
                return;
            }
            if (getWidth() == 0 || getHeight() == 0) return;
            boolean layout = dirty;
            if (layout) {
                dirty = false;
                box = find(boxId);
                input = find(inputId);
                edit = find(editId);
                guidance = find(guidanceId);
                gear = find(gearId);
            }
            if (!shown(box) || shown(input) || shown(edit) || shown(guidance) || editing()) {
                release();
                return;
            }
            if (layout || panel == null) {
                View next = findPanel();
                if (next == null) {
                    release();
                    return;
                }
                if (panel != next) {
                    if (panel != null) release();
                    // Don't save a moving entrance offset as the card's resting position.
                    float offset = next.getTranslationX();
                    if (offset != 0f && (pendingPanel != next || pendingX != offset)) {
                        pendingPanel = next;
                        pendingX = offset;
                        postInvalidateOnAnimation();
                        return;
                    }
                    pendingPanel = null;
                    panel = next;
                    originalX = offset;
                    originalClip = panel.getClipBounds();
                    originalAccess = panel.getImportantForAccessibility();
                    expanded = settings.startOpen;
                    render(expanded ? 1f : 0f);
                    schedule();
                }
                if (panel != null) position();
            }
            if (panel == null) return;
            if (!expanded && motion == null && panel.getTranslationX() != hiddenX()) render(0f);
            if (!expanded) lens.theme(ColorScheme.nightColors(host));
        } catch (Throwable error) {
            dispose();
            ReportLog.w(TAG, "Restoring Maps search", error);
        }
    }

    private void position() {
        getLocationInWindow(origin);
        int w = getWidth(), h = getHeight(), margin = dp(14);
        boolean right = settings.position < 3;
        int slot = settings.position % 3;
        int normal = dp(56), inset = normal + dp(10);
        int top = margin, bottom = margin + (right ? 0 : dp(36));
        if (shown(gear)) {
            gear.getLocationInWindow(location);
            int x = location[0] - origin[0], y = location[1] - origin[1];
            int d = gear.getWidth();
            if (d >= dp(40) && d <= dp(84)) normal = d;
            if ((x + d / 2 > w / 2) == right) {
                inset = (right ? w - x : x + d) + dp(10);
                top = y + gear.getHeight() / 2;
            } else {
                inset = margin;
            }
        }
        int size = Math.max(dp(48), normal + (settings.size - 1) * dp(10));
        LayoutParams params = (LayoutParams) lens.getLayoutParams();
        if (params.width != size) {
            params.width = params.height = size;
            lens.setLayoutParams(params);
        }
        lens.compact(settings.size == 0 && size == dp(48));
        int x = right ? w - inset - size : inset;
        int y = slot == 0 ? Math.max(margin, top - size / 2) : slot == 1 ? (h - size) / 2 : h - bottom - size;
        int[] chip = MapChip.inWindow(this);
        if (chip != null && MapChip.onRight() == right && y + size + dp(8) > chip[0] - origin[1]
                && y < chip[1] - origin[1] + dp(8)) {
            y = slot == 0 ? chip[1] - origin[1] + dp(8) : chip[0] - origin[1] - dp(8) - size;
        }
        lens.setX(Math.max(0, Math.min(w - size, x)));
        lens.setY(Math.max(0, Math.min(h - size, y)));
    }

    // Observe the down event only. Outside the lens the FrameLayout returns false and Maps
    // receives the original gesture, including the initial down for panning and pinch zoom.
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (panel != null && expanded && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            panel.getLocationOnScreen(location);
            hit.set(location[0], location[1], location[0] + panel.getWidth(), location[1] + panel.getHeight());
            if (hit.contains((int) event.getRawX(), (int) event.getRawY())) {
                schedule();
            } else if (!editing()) {
                change(false);
                // With motion off the lens is already visible. Let Maps get this DOWN
                // without dispatching it to the newly revealed button.
                return false;
            }
        }
        return super.dispatchTouchEvent(event);
    }

    private void schedule() {
        removeCallbacks(timeout);
        if (expanded && settings.delayMs > 0) postDelayed(timeout, settings.delayMs);
    }

    private static boolean interacting(View view) {
        if (view.isPressed() || view.hasNestedScrollingParent()) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (interacting(group.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private void onTimeout() {
        if (!expanded || panel == null || !shown(box)) return;
        if (!hasWindowFocus() || editing() || interacting(panel) || (!isInTouchMode() && panel.hasFocus())
                || (accessibility != null && accessibility.isTouchExplorationEnabled())) {
            schedule();
        } else {
            change(false);
        }
    }

    private void change(boolean open) {
        if (panel == null || expanded == open || !shown(box) || editing()) return;
        cancel();
        expanded = open;
        schedule();
        float end = open ? 1f : 0f;
        if (!settings.motion || !ValueAnimator.areAnimatorsEnabled()) {
            render(end);
            return;
        }
        motion = ValueAnimator.ofFloat(progress, end);
        motion.setDuration(280L);
        motion.setInterpolator(new PathInterpolator(.2f, .75f, .2f, 1f));
        motion.addUpdateListener(anim -> {
            float value = (Float) anim.getAnimatedValue();
            render(value);
            if (anim.getCurrentPlayTime() >= anim.getDuration()) motion = null;
        });
        motion.start();
    }

    private float hiddenX() {
        return originalX + 2f * getRootView().getWidth() * (settings.position < 3 ? 1 : -1);
    }

    // Translation and accessibility flags alone don't exclude rotary/keyboard focus.
    private void blockPanelFocus(boolean block) {
        if (focusBlocked == block) return;
        ViewGroup group = panel instanceof ViewGroup ? (ViewGroup) panel : null;
        if (block) {
            originalFocus = panel.getFocusable();
            if (group != null) {
                originalDescendants = group.getDescendantFocusability();
                group.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            }
            panel.setFocusable(NOT_FOCUSABLE);
            if (panel.hasFocus()) panel.clearFocus();
        } else {
            if (group != null) group.setDescendantFocusability(originalDescendants);
            panel.setFocusable(originalFocus);
        }
        focusBlocked = block;
    }

    private void render(float value) {
        progress = value;
        lens.setVisibility(value == 0f ? VISIBLE : INVISIBLE);
        blockPanelFocus(value < 1f);
        panel.setImportantForAccessibility(value == 1f ? originalAccess : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        if (value == 0f || value == 1f) {
            // Keep the folded panel laid out, but outside the touchable window.
            panel.setTranslationX(value == 0f ? hiddenX() : originalX);
            panel.setClipBounds(originalClip);
            return;
        }
        int width = panel.getWidth();
        int shift = Math.round(width * (1f - value)) * (settings.position < 3 ? 1 : -1);
        panel.setTranslationX(originalX + shift);
        panel.setClipBounds(new Rect(Math.max(0, -shift), 0, Math.min(width, width - shift), panel.getHeight()));
    }

    private void cancel() {
        if (motion != null) {
            motion.cancel();
            motion = null;
        }
    }

    private void release() {
        pendingPanel = null;
        if (panel == null) return;
        removeCallbacks(timeout);
        cancel();
        expanded = false;
        lens.setVisibility(INVISIBLE);
        panel.setTranslationX(originalX);
        panel.setClipBounds(originalClip);
        panel.setImportantForAccessibility(originalAccess);
        blockPanelFocus(false);
        panel = null;
    }

    void dispose() {
        if (disposed) return;
        disposed = true;
        prefs.unregisterOnSharedPreferenceChangeListener(this);
        release();
        root.removeView(this);
    }

    private static final class Lens extends View {
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Boolean dark;
        private boolean compact;

        void compact(boolean value) {
            if (compact == value) return;
            compact = value;
            dark = null;
            theme(ColorScheme.nightColors(getContext()));
        }

        Lens(Activity host) {
            super(host);
            setContentDescription(UiDensityPatch.isThai(host) ? "เปิดการค้นหา" : "Open search");
            setElevation(4 * getResources().getDisplayMetrics().density);
            setFocusable(true);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            theme(ColorScheme.nightColors(host));
        }

        void theme(boolean night) {
            if (dark != null && dark == night) return;
            dark = night;
            GradientDrawable disk = new GradientDrawable();
            disk.setShape(GradientDrawable.OVAL);
            disk.setColor(night ? 0xff202124 : 0xffffffff);
            stroke.setColor(night ? 0xffe8eaed : 0xff202124);
            setBackground(new RippleDrawable(ColorStateList.valueOf(night ? 0x33ffffff : 0x22000000), compact ? new InsetDrawable(disk, .06f) : disk, null));
        }

        @Override protected void onDraw(Canvas canvas) {
            float d = getWidth();
            stroke.setStrokeWidth(.055f * d);
            canvas.drawCircle(.45f * d, .45f * d, .16f * d, stroke);
            canvas.drawLine(.57f * d, .57f * d, .72f * d, .72f * d, stroke);
        }
    }
}
