package app.morphe.extension.mapsautomotive.patches;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Outline;
import android.view.ViewOutlineProvider;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/** Touch surface over the guidance summary. Only the native action row changes height. */
final class AeronSmartCard extends View {
    private static final int IDLE_MS = 8_000;
    private static final int ANIMATION_MS = 260;
    private final View row;
    private final LinearLayout.LayoutParams params;
    private final int originalHeight;
    private final int originalAccessibility;
    private final float density;
    private final int slop;
    private final Paint handle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final AccessibilityManager accessibility;
    private final Runnable timeout = this::collapseIfIdle;
    private int fullHeight;
    private boolean expanded;
    private boolean disposed;
    private boolean tracking;
    private boolean pressingAction;
    private float startX, startY;
    private ValueAnimator motion;
    private View card;
    private ViewOutlineProvider originalOutline;
    private boolean originalClip;
    private final ViewOutlineProvider roundedOutline = new ViewOutlineProvider() {
        @Override public void getOutline(View view, Outline outline) {
            outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 18 * density);
        }
    };

    void roundCorners(View card) {
        this.card = card;
        originalOutline = card.getOutlineProvider();
        originalClip = card.getClipToOutline();
        card.setOutlineProvider(roundedOutline);
        card.setClipToOutline(true);
    }

    static AeronSmartCard attach(FrameLayout frame, LinearLayout column, View actions) {
        View row = actions;
        while (row.getParent() != column) {
            if (!(row.getParent() instanceof ViewGroup)) return null;
            row = (ViewGroup) row.getParent();
        }
        if (AeronNavCard.holds(row, frame)
                || !(row.getLayoutParams() instanceof LinearLayout.LayoutParams)
                || row.getHeight() <= 0 || row.getAlpha() != 1f || frame.getHeight() <= 0) return null;
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) row.getLayoutParams();
        if (params.weight > 0 || params.height == 0) return null;
        AeronSmartCard surface = new AeronSmartCard(frame, row, params);
        frame.addView(surface, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        try {
            surface.applyHeight(0);
            return surface;
        } catch (RuntimeException error) {
            surface.dispose();
            throw error;
        }
    }

    private AeronSmartCard(FrameLayout frame, View row, LinearLayout.LayoutParams params) {
        super(frame.getContext());
        this.row = row;
        this.params = params;
        originalHeight = params.height;
        originalAccessibility = row.getImportantForAccessibility();
        fullHeight = row.getHeight();
        density = getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        accessibility = getContext().getSystemService(AccessibilityManager.class);
        handle.setColor(0xFF879397);
        setFocusable(true);
        setOnClickListener(v -> setExpanded(!expanded));
        describe();
    }

    private void describe() {
        boolean thai = UiDensityPatch.isThai(getContext());
        if (expanded) setContentDescription(thai ? "พับเมนูนำทาง" : "Collapse navigation controls");
        else setContentDescription(thai ? "เปิดเมนูนำทาง" : "Expand navigation controls");
    }

    @Override protected void onDraw(Canvas canvas) {
        float x = getWidth() / 2f;
        canvas.drawRoundRect(x - 21 * density, 4 * density, x + 21 * density, 8 * density,
                2 * density, 2 * density, handle);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (disposed) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                tracking = true;
                startX = event.getRawX();
                startY = event.getRawY();
                removeCallbacks(timeout);
                getParent().requestDisallowInterceptTouchEvent(true);
                break;
            case MotionEvent.ACTION_UP:
                if (!tracking) break;
                tracking = false;
                float dy = event.getRawY() - startY;
                float dx = Math.abs(event.getRawX() - startX);
                if (Math.abs(dy) > slop && Math.abs(dy) > dx) setExpanded(dy < 0);
                else if (Math.abs(dy) <= slop && dx <= slop) performClick();
                else restartTimer();
                break;
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_POINTER_DOWN:
                tracking = false;
                restartTimer();
                break;
        }
        return true;
    }

    private void restartTimer() {
        removeCallbacks(timeout);
        if (expanded && !tracking && !disposed
                && (accessibility == null || !accessibility.isTouchExplorationEnabled())) {
            postDelayed(timeout, IDLE_MS);
        }
    }

    private static boolean pressed(View view) {
        if (view.isPressed()) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (pressed(group.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private void collapseIfIdle() {
        if (!expanded || disposed || tracking) return;
        if (row.hasFocus() || pressed(row) || (accessibility != null
                && accessibility.isTouchExplorationEnabled())) restartTimer();
        else setExpanded(false);
    }

    boolean refresh(FrameLayout frame, View actions) {
        if (disposed || getParent() != frame || row.getLayoutParams() != params
                || !row.isShown() || !row.isAttachedToWindow() || !actions.isShown()
                || !AeronNavCard.holds(row, actions)) return false;
        // A rebind can replace the layout or reset its original height on the same object.
        if (!expanded && motion == null && params.height != 0) return false;
        if (expanded && motion == null) {
            if (row.getHeight() > 0) fullHeight = row.getHeight();
            boolean down = pressed(row);
            if (pressingAction && !down) restartTimer();
            pressingAction = down;
        }
        return true;
    }

    private void setExpanded(boolean open) {
        if (disposed) return;
        if (expanded != open) {
            stopMotion();
            expanded = open;
            describe();
            int from = params.height == originalHeight ? fullHeight : Math.max(0, params.height);
            int target = open ? fullHeight : 0;
            motion = ValueAnimator.ofInt(from, target);
            motion.setDuration(ANIMATION_MS);
            motion.addUpdateListener(anim -> applyHeight((Integer) anim.getAnimatedValue()));
            motion.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) {
                    if (animation != motion) return;
                    motion = null;
                    if (expanded) restoreRow();
                    else applyHeight(0);
                }
            });
            motion.start();
        }
        restartTimer();
    }

    private void applyHeight(int height) {
        if (row.getLayoutParams() != params) return;
        row.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        row.setAlpha(Math.min(1f, height / (float) fullHeight));
        // Keep VISIBLE so Maps' live bindings and the arrival column can still find this row.
        if (params.height != height) {
            params.height = height;
            row.requestLayout();
        }
    }

    private void restoreRow() {
        if (row.getLayoutParams() == params && params.height != originalHeight
                && (expanded || params.height == 0 || params.height < fullHeight)) {
            params.height = originalHeight;
            row.requestLayout();
        }
        row.setAlpha(1f);
        row.setImportantForAccessibility(originalAccessibility);
    }

    private void stopMotion() {
        ValueAnimator previous = motion;
        motion = null;
        if (previous != null) previous.cancel();
    }

    void dispose() {
        if (disposed) return;
        disposed = true;
        if (card != null && card.getOutlineProvider() == roundedOutline) {
            card.setOutlineProvider(originalOutline);
            card.setClipToOutline(originalClip);
        }
        card = null;
        removeCallbacks(timeout);
        stopMotion();
        restoreRow();
        if (getParent() instanceof ViewGroup) ((ViewGroup) getParent()).removeView(this);
    }
}
