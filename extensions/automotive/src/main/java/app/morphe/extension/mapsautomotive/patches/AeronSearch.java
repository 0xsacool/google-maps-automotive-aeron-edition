package app.morphe.extension.mapsautomotive.patches;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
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
import android.os.SystemClock;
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
    private final AeronSearchLayout placement;
    private final int listId;
    private View suggestions;
    private float originalY, originalAlpha, listAlpha, listY;
    private final int boxId, cardId, holderId, containerId, sceneId, gearId, inputId, editId, guidanceId;
    private final int[] location = new int[2];
    private final Rect hit = new Rect();
    private final Runnable timeout = this::onTimeout;
    private AeronSearchSettings settings;
    private View panel, box, gear, input, edit, guidance, pendingPanel;
    private boolean dirty = true, expanded, disposed;
    private boolean focusBlocked, movingList;
    private int originalAccess, originalFocus, originalDescendants;
    private float originalX, progress, pendingX, pendingY, pendingAlpha;
    private ValueAnimator motion;
    private final Runnable startupTimeout = this::finishStartup;
    private boolean startup = true, waiting, keepFolded, wasGuiding;
    private final Runnable retryHome = this::retryHome;
    private View route, place;
    private long openUntil;
    private View startupScene;
    private final int routeId, placeId;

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
        placement = new AeronSearchLayout(host, this);
        listId = id("suggested_destinations_list");
        holderId = id("overlay_main_view_holder");
        containerId = id("main_maps_cards_container");
        sceneId = id("scene_card");
        routeId = id("prenav_route_overview_navigate_button");
        placeId = id("place_details_card_title_bar");
        gearId = id("map_buttons_view_settings_button");
        inputId = id("destination_input_search_box");
        editId = id("destination_input_keyboard_search_edit_text");
        guidanceId = id(AeronNavCard.ID_CARD);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        lens = new Lens(activity);
        lens.setVisibility(INVISIBLE);
        lens.setOnClickListener(v -> openSearch());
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

    // Maps can retain a hidden copy during a scene change. Only walk the tree
    // when the first match is stale. Our own folded panel is transparent by design.
    private boolean usableBox(View candidate) {
        if (!shown(candidate)) return false;
        for (View v = candidate; v != null && v != root; ) {
            if (v != panel && v.getAlpha() <= 0f) return false;
            v = v.getParent() instanceof View ? (View) v.getParent() : null;
        }
        return true;
    }

    private View visibleBox(View v) {
        if (v == this || v.getVisibility() != VISIBLE) return null;
        if (v.getId() == boxId && usableBox(v)) return v;
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View found = visibleBox(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private View homeBox() {
        View first = find(boxId);
        if (first == null || usableBox(first)) return first;
        View active = visibleBox(root);
        return active != null ? active : first;
    }

    // Keep a user fold across a short gap in the native home hierarchy. Never
    // carry the old card, its animation or a pending click into the next scene.
    private void rebindHome() {
        boolean folded = !expanded;
        release();
        startup = true;
        keepFolded = folded;
        startupScene = find(sceneId);
    }

    private void retryHome() {
        if (!waiting || disposed) return;
        dirty = true;
        postInvalidateOnAnimation();
        postDelayed(retryHome, 250L);
    }

    // Bridge the first load and the return from navigation, with a bounded retry.
    private void awaitHome(boolean layout) {
        if (!startup || (settings.startOpen && !keepFolded)) return;
        if (!layout && waiting && !placement.barDrifted(gear)) return;
        if (!placement.startupReady(gear)) {
            if (waiting) finishStartup();
            return;
        }
        position();
        if (!waiting) {
            waiting = true;
            postDelayed(startupTimeout, 10000L);
            postDelayed(retryHome, 250L);
        }
        lens.theme(ColorScheme.nightColors(host));
        lens.setAlpha(1f);
        lens.setVisibility(VISIBLE);
        lens.setClickable(true);
        lens.setFocusable(true);
    }

    private void openSearch() {
        if (waiting && panel == null) {
            // Do not replay an old tap after a slow start or a change of screen.
            openUntil = SystemClock.uptimeMillis() + 3000L;
            dirty = true;
            postInvalidateOnAnimation();
        } else {
            change(true);
        }
    }

    private void finishStartup() {
        startup = false;
        keepFolded = false;
        startupScene = null;
        openUntil = 0L;
        if (!waiting) return;
        waiting = false;
        removeCallbacks(startupTimeout);
        removeCallbacks(retryHome);
        // Keep any in-flight touch on the same lens when binding the card.
        if (panel == null) {
            lens.setVisibility(INVISIBLE);
            placement.restore();
        }
    }

    void syncSearch() {
        if (disposed) return;
        try {
            if (!settings.enabled || !SafeMode.on(host, SafeMode.BATTERY_ICON)) {
                release();
                return;
            }
            if (getWidth() == 0 || getHeight() == 0) return;
            if (waiting && !hasWindowFocus()) openUntil = 0L;
            // A visibility change need not dispatch another global layout.
            boolean layout = dirty || (wasGuiding && !shown(guidance))
                    || (panel != null && !shown(box));
            if (layout) {
                dirty = false;
                box = homeBox();
                input = find(inputId);
                edit = find(editId);
                guidance = find(guidanceId);
                gear = find(gearId);
                route = find(routeId);
                place = find(placeId);
                if (startup || wasGuiding) startupScene = find(sceneId);
            }
            if (shown(guidance)) {
                release();
                wasGuiding = true;
                return;
            }
            if (wasGuiding) {
                wasGuiding = false;
                startup = true;
            }
            if (shown(input) || shown(edit) || editing() || shown(route) || shown(place)) {
                release();
                return;
            }
            if (!shown(box)) {
                if (panel != null) rebindHome();
                if (startup && (!shown(startupScene) || (box != null && AeronNavCard.holds(startupScene, box)))) {
                    awaitHome(layout);
                } else {
                    release();
                }
                return;
            }
            boolean openAfterBind = false;
            if (layout || panel == null || placement.barDrifted(gear)) {
                View next = findPanel();
                if (next == null) {
                    // A scene can lose its measured height for one pass during
                    // teardown. Leave full-screen or unrelated cards untouched.
                    if (panel != null && !shown(panel)) rebindHome();
                    if (startup && keepFolded && !shown(startupScene)) awaitHome(layout);
                    else release();
                    return;
                }
                if (panel != next) {
                    if (panel != null) rebindHome();
                    // Don't save a moving entrance offset as the card's resting position.
                    float offset = next.getTranslationX();
                    float vertical = next.getTranslationY();
                    float alpha = next.getAlpha();
                    if (alpha <= 0f) {
                        pendingPanel = null;
                        awaitHome(layout);
                        return;
                    }
                    if ((offset != 0f || vertical != 0f || alpha != 1f)
                            && (pendingPanel != next || pendingX != offset || pendingY != vertical || pendingAlpha != alpha)) {
                        pendingPanel = next;
                        pendingX = offset;
                        pendingY = vertical;
                        pendingAlpha = alpha;
                        awaitHome(layout);
                        postInvalidateOnAnimation();
                        return;
                    }
                    pendingPanel = null;
                    openAfterBind = waiting && openUntil > SystemClock.uptimeMillis() && hasWindowFocus();
                    panel = next;
                    expanded = settings.startOpen && !keepFolded;
                    finishStartup();
                    originalX = offset;
                    originalY = vertical;
                    originalAlpha = alpha;
                    originalAccess = panel.getImportantForAccessibility();
                    progress = expanded ? 1f : 0f;
                    schedule();
                }
                position();
                render(progress);
                if (openAfterBind) change(true);
            }
            if (panel == null) return;
            if (!expanded && motion == null && (panel.getTranslationX() != hiddenX()
                    || lens.getVisibility() != VISIBLE || lens.getAlpha() != 1f)) render(0f);
            if (!expanded) lens.theme(ColorScheme.nightColors(host));
        } catch (Throwable error) {
            dispose();
            ReportLog.w(TAG, "Restoring Maps search", error);
        }
    }

    private void position() {
        placement.place(panel, gear, settings);
        LayoutParams params = (LayoutParams) lens.getLayoutParams();
        if (params.width != placement.size) {
            params.width = params.height = placement.size;
            lens.setLayoutParams(params);
        }
        lens.compact(!placement.docked
                && settings.size == 0 && placement.size == dp(48));
        lens.setX(placement.x);
        lens.setY(placement.y);
        if (panel == null) return;
        View list = listId == 0 ? null : panel.findViewById(listId);
        if (list != suggestions) {
            restoreList();
            if (list != null && !AeronNavCard.holds(list, box)) suggestions = list;
        }
    }

    private void animateList(float value) {
        if (suggestions == null) return;
        if (value <= 0f || value >= 1f) {
            resetListMotion();
            return;
        }
        if (!movingList) {
            if (suggestions.getAlpha() <= 0f) return;
            movingList = true;
            listY = suggestions.getTranslationY();
            listAlpha = suggestions.getAlpha();
        }
        float t = Math.max(0f, (value - .18f) / .82f);
        suggestions.setAlpha(listAlpha * FADE.getInterpolation(t));
        suggestions.setTranslationY(listY + dp(9) * (1 - SLIDE.getInterpolation(t)));
    }

    private void resetListMotion() {
        if (!movingList) return;
        movingList = false;
        suggestions.setTranslationY(listY);
        suggestions.setAlpha(listAlpha);
    }

    private void restoreList() {
        resetListMotion();
        suggestions = null;
    }

    // Observe the down event only. Outside the lens the FrameLayout returns false and Maps
    // receives the original gesture, including the initial down for panning and pinch zoom.
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (waiting && event.getActionMasked() == MotionEvent.ACTION_DOWN) openUntil = 0L;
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
        float start = progress;
        motion = ValueAnimator.ofFloat(0f, 1f);
        motion.setDuration(open ? 360L : 220L);
        motion.setInterpolator(new android.view.animation.LinearInterpolator());
        motion.addUpdateListener(anim -> {
            float t = (Float) anim.getAnimatedValue();
            render(start + (end - start) * t);
        });
        motion.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (motion == animation) {
                    motion = null;
                    render(end);
                }
            }
        });
        motion.start();
    }

    private float hiddenX() {
        return originalX + 2f * getRootView().getWidth();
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

    private static final PathInterpolator SLIDE = new PathInterpolator(.19f, .78f, .21f, 1f);
    private static final PathInterpolator FADE = new PathInterpolator(.22f, .15f, .28f, 1f);

    private void render(float value) {
        progress = value;
        boolean hidden = value == 0f;
        float distance = 1f - SLIDE.getInterpolation(value);
        float opacity = FADE.getInterpolation(Math.min(1f, value * 1.24f));
        lens.setVisibility(value < .33f ? VISIBLE : INVISIBLE);
        lens.setAlpha(Math.max(0f, 1f - value * 3.1f));
        lens.setClickable(hidden);
        lens.setFocusable(hidden);
        blockPanelFocus(value < 1f);
        panel.setImportantForAccessibility(value == 1f ? originalAccess : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        // Keep the folded surface out of hit testing. Preserve Maps' native clip.
        panel.setTranslationX(hidden ? hiddenX() : placement.targetX + placement.slideX * distance);
        panel.setTranslationY(placement.targetY + placement.slideY * distance);
        panel.setAlpha(originalAlpha * opacity);
        animateList(value);
    }

    private void cancel() {
        ValueAnimator current = motion;
        motion = null;
        if (current != null) current.cancel();
    }

    private void release() {
        wasGuiding = false;
        finishStartup();
        pendingPanel = null;
        if (panel == null) return;
        removeCallbacks(timeout);
        cancel();
        expanded = false;
        lens.setVisibility(INVISIBLE);
        placement.restore();
        restoreList();
        panel.setTranslationX(originalX);
        panel.setTranslationY(originalY);
        panel.setAlpha(originalAlpha);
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
