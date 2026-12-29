package app.morphe.extension.mapsautomotive.patches;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.text.Layout;
import android.text.SpannableString;
import android.text.SpannedString;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * AERON arrival-battery column for Google Maps Automotive's guidance card ({@code status_card_view}),
 * strictly isolated from search results, place cards, stops, and charging-stop departure views.
 * <p>
 * Verified against Google Maps Automotive 26.11.300005.E (1068917791), where {@code Lisp.a()} builds the
 * multi-row guidance card programmatically inside {@code status_card_view} → {@code status_panel_visible_content}:
 * <ul>
 * <li>A vertical {@code LinearLayout} column holds the top content block ({@code Lmaj} → {@code FrameLayout}) above
 * {@code guided_navigation_action_bar};</li>
 * <li>Inside that top content block, a {@code FrameLayout} ({@code contentFrame}) holds a vertical {@code LinearLayout}
 * ({@code textColumn}) whose child 0 is the horizontal ETA + route-icons ({@code Lmkt}) row and whose child 1
 * ({@code Liss.d()}) is {@code Lfjf} (a horizontal custom {@link ViewGroup}, NOT a {@link LinearLayout}) containing
 * distance, arrival time, {@code Lmak}, and the inline battery group;</li>
 * <li>Child 3 of {@code Liss.d()} is the horizontal inline battery {@code LinearLayout} containing the bullet separator
 * {@code TextView} and a {@code FrameLayout} wrapping {@code Lhfh}'s horizontal {@code LinearLayout[TextView, ImageView]}.</li>
 * </ul>
 * This controller never reparents any Maps Curio view (preserving Curio's child-index bindings) and never mutates
 * Maps' own visibility flag on the inline battery group (so Maps' live EV/non-EV and unknown-battery updates continue
 * driving state cleanly). Instead, when a valid arrival percentage is present and fits cleanly alongside ETA/distance:
 * <ol>
 * <li>Appends {@link AeronBatteryUi.ArrivalColumnView} at the end of {@code contentFrame} (end-aligned, right in LTR,
 * matching {@code textColumn}'s vertical margins with its vertical divider on the start edge);</li>
 * <li>Reserves {@code textColumn}'s end margin by the column width + gap so ETA/distance/time stay anchored at the
 * native start edge on the left while the arrival battery occupies the right pane;</li>
 * <li>Collapses the inline battery block to 0×0 with {@code alpha = 0f} and hides it from TalkBack so no duplicate badge
 * or trailing dot shows.</li>
 * </ol>
 * When the arrival level is unknown (e.g. {@code -2,147,483,648%}), non-EV, single-row compact mode, disabled, or
 * lacking horizontal room even in compact mode, the column hides ({@link View#GONE}) and all Maps views are restored
 * cleanly to their native layout params, alpha, and accessibility state.
 */
final class AeronNavCard implements ViewTreeObserver.OnPreDrawListener, ViewTreeObserver.OnGlobalLayoutListener {
    private static final String TAG = "MorpheBatteryIcon";
    private static final String MAPS_ACTIVITY = "com.google.android.maps.MapsActivity";

    /** Resource IDs verified in Google Maps Automotive 26.11.300005.E (1068917791). */
    static final String ID_CARD = "status_card_view";
    static final String ID_CONTENT = "status_panel_visible_content";
    static final String ID_ACTION_BAR = "guided_navigation_action_bar";
    static final String ID_SINGLE_ROW = "status_panel_single_row_center_view";

    /** Inner contentFrame widths below this threshold (e.g. split-screen) default to the compact arrival column width. */
    private static final float COMPACT_FRAME_DP = 300f;
    private static final float GAP_NORMAL_DP = 12f, GAP_COMPACT_DP = 8f;

    private static final String STATE_IDLE = "idle", STATE_SHOWN = "shown", STATE_UNKNOWN = "unknown",
            STATE_NO_ID = "no_id", STATE_OFF = "off", STATE_UNMATCHED = "unmatched", STATE_NO_ROOM = "no_room";

    private static volatile boolean installed;
    private static volatile String state = STATE_IDLE;
    private static volatile int lastLevel = AeronBatteryUi.UNKNOWN_LEVEL;
    private static volatile int shownCount;
    private static volatile boolean failed;
    private static volatile int lastFrameW, lastAvailW, lastNativeW, lastShiftW;

    private final Activity activity;
    private final View decor;
    private final float dp;
    private final int cardId, contentId, actionBarId, singleRowId;

    private AeronSmartCard smartCard;
    private AeronSearch smartSearch;
    private WeakReference<View> boundActions = new WeakReference<>(null);
    private boolean search = true;
    private boolean canceledPreDraw;
    private boolean closed;
    private boolean widthDirty = true;
    private int nativeWidth;
    private WeakReference<View> boundCard = new WeakReference<>(null);
    private WeakReference<View> boundSingleRow = new WeakReference<>(null);
    private WeakReference<FrameLayout> boundFrame = new WeakReference<>(null);
    private WeakReference<LinearLayout> boundTextColumn = new WeakReference<>(null);
    private WeakReference<LinearLayout> boundInlineBattery = new WeakReference<>(null);
    private WeakReference<TextView> boundPercentView = new WeakReference<>(null);
    private WeakReference<AeronBatteryUi.ArrivalColumnView> boundColumnView = new WeakReference<>(null);

    /** Original end margin of {@code boundTextColumn} so Curio re-binds or GC never cause drift or missed reservation. */
    private boolean hasBaseMarginEnd;
    private int baseMarginEnd;
    private int appliedMarginEnd;
    private ViewGroup.MarginLayoutParams shiftedParams;
    /** Saved layout/a11y/alpha state of {@code boundInlineBattery} while collapsed to 0x0. */
    private boolean inlineCollapsed;
    private int savedInlineW = ViewGroup.LayoutParams.WRAP_CONTENT;
    private int savedInlineH = ViewGroup.LayoutParams.WRAP_CONTENT;
    private int savedInlineMarginStart;
    private int savedInlineMarginEnd;
    private int savedInlineA11y = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO;
    private float savedInlineAlpha = 1f;
    private ViewGroup.LayoutParams collapsedParams;
    /** Cached immutable CharSequence reference from {@code boundPercentView} to avoid per-frame allocations at 60fps. */
    private CharSequence lastRawText;
    private int lastParsedLevel = AeronBatteryUi.UNKNOWN_LEVEL;

    private AeronNavCard(Activity activity, View decor) {
        this.activity = activity;
        this.decor = decor;
        this.dp = activity.getResources().getDisplayMetrics().density;
        this.cardId = MapLayer.id(activity, ID_CARD);
        this.contentId = MapLayer.id(activity, ID_CONTENT);
        this.actionBarId = MapLayer.id(activity, ID_ACTION_BAR);
        this.singleRowId = MapLayer.id(activity, ID_SINGLE_ROW);
    }

    /** Called alongside {@link MapChip#install(Activity)} at the start of {@code MapsActivity.onCreate}. */
    static void install(Activity activity) {
        try {
            if (installed || !SafeMode.on(activity, SafeMode.BATTERY_ICON)) return;
            activity.getApplication().registerActivityLifecycleCallbacks(new Lifecycle());
            installed = true;
            ReportLog.i(TAG, "AERON navigation card installed");
        } catch (Throwable error) {
            ReportLog.w(TAG, "AERON navigation card not installed", error);
        }
    }

    private static final class Lifecycle implements Application.ActivityLifecycleCallbacks {
        private final Map<Activity, AeronNavCard> controllers = new IdentityHashMap<>();

        @Override
        public void onActivityResumed(Activity activity) {
            if (!MAPS_ACTIVITY.equals(activity.getClass().getName())) return;
            AeronNavCard card = null;
            try {
                View decor = activity.getWindow().peekDecorView();
                AeronNavCard known = controllers.get(activity);
                if (known != null && known.decor == decor && !known.closed) return;
                stop(activity);
                if (decor == null) return;
                card = new AeronNavCard(activity, decor);
                if (card.cardId == 0 || card.contentId == 0 || card.actionBarId == 0) {
                    state = STATE_NO_ID;
                    ReportLog.w(TAG, "AERON nav card skipped: missing Maps resource id");
                    return;
                }
                ViewTreeObserver observer = decor.getViewTreeObserver();
                observer.addOnGlobalLayoutListener(card);
                observer.addOnPreDrawListener(card);
                controllers.put(activity, card);
                card.smartSearch = AeronSearch.install(activity);
            } catch (Throwable error) {
                if (card != null) card.close();
                ReportLog.w(TAG, "AERON nav card attach failed", error);
            }
        }

        private void stop(Activity activity) {
            AeronNavCard card = controllers.remove(activity);
            if (card != null) card.close();
        }

        @Override public void onActivityCreated(Activity activity, Bundle state) { }
        @Override public void onActivityStarted(Activity activity) { }
        @Override public void onActivityPaused(Activity activity) { }
        @Override public void onActivityStopped(Activity activity) { stop(activity); }
        @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }
        @Override public void onActivityDestroyed(Activity activity) { stop(activity); }
    }

    private void close() {
        if (closed) return;
        closed = true;
        if (smartSearch != null) smartSearch.dispose();
        ViewTreeObserver observer = decor.getViewTreeObserver();
        if (observer.isAlive()) {
            observer.removeOnGlobalLayoutListener(this);
            observer.removeOnPreDrawListener(this);
        }
        try {
            releaseControls();
            restore();
            AeronBatteryUi.ArrivalColumnView col = boundColumnView.get();
            if (col != null && col.getParent() instanceof ViewGroup) {
                ((ViewGroup) col.getParent()).removeView(col);
            }
        } catch (Throwable error) {
            ReportLog.w(TAG, "AERON nav card cleanup failed", error);
        }
    }

    @Override
    public void onGlobalLayout() {
        if (smartSearch != null) smartSearch.layoutChanged();
        search = true;
        widthDirty = true;
    }

    @Override
    public boolean onPreDraw() {
        if (closed) return true;
        try {
            if (smartSearch != null) smartSearch.syncSearch();
            boolean mutated = sync();
            if (syncControls()) mutated = true;
            if (mutated && !canceledPreDraw) {
                canceledPreDraw = true;
                return false;
            }
            canceledPreDraw = false;
        } catch (Throwable error) {
            failed = true;
            canceledPreDraw = false;
            close();
            ReportLog.w(TAG, "AERON nav card disabled after error", error);
        }
        return true;
    }

    private void releaseControls() {
        if (smartCard != null) {
            smartCard.dispose();
            smartCard = null;
        }
    }

    private boolean syncControls() {
        FrameLayout frame = boundFrame.get();
        View card = boundCard.get();
        View single = boundSingleRow.get();
        View actions = boundActions.get();
        boolean active = card != null && frame != null && frame.isAttachedToWindow()
                && frame.isShown() && frame.getRootView() == decor && holds(card, frame)
                && (single == null || !single.isShown() || single.getHeight() == 0)
                && !STATE_OFF.equals(state) && !STATE_UNMATCHED.equals(state)
                && boundTextColumn.get() != null && boundTextColumn.get().getParent() == frame;
        if (active && actions != null && smartCard != null && smartCard.refresh(frame, actions)) {
            return false;
        }
        boolean changed = smartCard != null;
        releaseControls();
        if (!active) return changed;
        View content = card.findViewById(contentId);
        if (content == null || !holds(content, frame)) return changed;
        actions = content.findViewById(actionBarId);
        if (actions == null || !actions.isShown()) return changed;
        LinearLayout column = findCardColumn(content, actions);
        if (column == null || !holds(column, frame)) return changed;
        boundActions = new WeakReference<>(actions);
        smartCard = AeronSmartCard.attach(frame, column, actions);
        if (smartCard != null) smartCard.roundCorners(card);
        return changed || smartCard != null;
    }

    /** Synchronizes the AERON arrival column; returns true if layout/visibility mutated and warrants a pre-draw re-layout. */
    private boolean sync() {
        if (!SafeMode.on(activity, SafeMode.BATTERY_ICON) || !BatteryIcon.numbered()) {
            boolean mutated = restore();
            state = STATE_OFF;
            return mutated;
        }
        View card = boundCard.get();
        FrameLayout frame = boundFrame.get();
        LinearLayout textCol = boundTextColumn.get();
        LinearLayout inlineBat = boundInlineBattery.get();
        TextView percentView = boundPercentView.get();

        boolean stale = card == null || frame == null || textCol == null || inlineBat == null || percentView == null
                || !frame.isAttachedToWindow() || frame.getRootView() != decor || !frame.isShown()
                || !holds(card, frame) || textCol.getParent() != frame
                || !holds(textCol, inlineBat) || !holds(inlineBat, percentView)
                || !inlineBat.isAttachedToWindow() || !percentView.isAttachedToWindow();
        if (stale) {
            View prevCard = boundCard.get();
            if (!search && prevCard != null && prevCard.isAttachedToWindow() && prevCard.isShown()) {
                search = true;
            }
            if (!search) {
                return restore();
            }
            search = false;
            boolean mutated = restore();
            if (!bindFromDecor()) return mutated;
            frame = boundFrame.get();
            textCol = boundTextColumn.get();
            inlineBat = boundInlineBattery.get();
            percentView = boundPercentView.get();
            if (frame == null || textCol == null || inlineBat == null || percentView == null) return mutated;
        }

        // Skip if Maps switched into single-row compact mode while keeping contentFrame attached.
        View singleRow = boundSingleRow.get();
        if (singleRow != null && singleRow.isShown() && singleRow.getHeight() > 0) {
            boolean mutated = restore();
            state = STATE_IDLE;
            return mutated;
        }

        // percentView.isShown() verifies the full ancestor chain (detailRow -> inlineBat -> hfhWrapper -> hfhRow -> percentView).
        boolean mapsShowsBattery = textCol.isShown() && percentView.isShown();
        int level = AeronBatteryUi.UNKNOWN_LEVEL;
        if (mapsShowsBattery) {
            CharSequence raw = percentView.getText();
            if (raw != null && raw == lastRawText
                    && (raw instanceof String || raw instanceof SpannedString || raw instanceof SpannableString)) {
                level = lastParsedLevel;
            } else {
                level = AeronBatteryUi.parseArrivalLevel(raw);
                lastRawText = raw;
                lastParsedLevel = level;
            }
        }

        if (!mapsShowsBattery || level == AeronBatteryUi.UNKNOWN_LEVEL) {
            boolean mutated = restoreLayout(textCol, inlineBat);
            AeronBatteryUi.ArrivalColumnView colView = boundColumnView.get();
            if (colView != null && colView.getVisibility() != View.GONE) {
                if (colView.setArrivalLevel(AeronBatteryUi.UNKNOWN_LEVEL, night(activity), UiDensityPatch.isThai(activity))) {
                    mutated = true;
                }
            }
            state = mapsShowsBattery ? STATE_UNKNOWN : STATE_IDLE;
            return mutated;
        }

        ViewGroup.LayoutParams rawParams = textCol.getLayoutParams();
        if (!(rawParams instanceof ViewGroup.MarginLayoutParams)) {
            state = STATE_UNMATCHED;
            return restore();
        }
        ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) rawParams;

        boolean mutated = false;
        AeronBatteryUi.ArrivalColumnView existingCol = boundColumnView.get();
        AeronBatteryUi.ArrivalColumnView colView = ensureColumnView(frame);
        if (existingCol != colView) mutated = true;

        int frameW = frame.getWidth();
        int nativeEnd = (hasBaseMarginEnd && shiftedParams == mlp
                && mlp.getMarginEnd() == appliedMarginEnd) ? baseMarginEnd : mlp.getMarginEnd();
        int available = frameW - frame.getPaddingLeft() - frame.getPaddingRight()
                - Math.max(0, mlp.getMarginStart()) - Math.max(0, nativeEnd);
        if (widthDirty) {
            nativeWidth = requiredWidth(textCol, inlineBat, false);
            widthDirty = false;
        }

        // Prefer normal column width on fullscreen cards; automatically step down to compact before falling back to Maps' inline badge.
        boolean compact = frameW > 0 && frameW < Math.round(COMPACT_FRAME_DP * dp);
        int gapPx = Math.round((compact ? GAP_COMPACT_DP : GAP_NORMAL_DP) * dp);
        int targetShift = colView.predictedWidthPx(level, compact) + gapPx;
        if (!compact && available > 0 && nativeWidth > available - targetShift) {
            compact = true;
            gapPx = Math.round(GAP_COMPACT_DP * dp);
            targetShift = colView.predictedWidthPx(level, true) + gapPx;
        }

        lastFrameW = frameW;
        lastAvailW = available;
        lastNativeW = nativeWidth;
        lastShiftW = targetShift;

        if (available <= 0 || nativeWidth > available - targetShift) {
            state = STATE_NO_ROOM;
            return restore() || mutated;
        }

        // Share spare space with the meter without reducing the measured room for the ETA.
        int spare = available - targetShift - nativeWidth;
        int extra = Math.min(Math.round(32 * dp), spare / 3);
        targetShift += extra;
        lastShiftW = targetShift;
        colView.setExtraWidth(extra);
        colView.setCompact(compact);
        boolean isNight = night(activity);
        boolean isThai = UiDensityPatch.isThai(activity);
        if (colView.setArrivalLevel(level, isNight, isThai)) mutated = true;

        // Align ArrivalColumnView with textCol's vertical bounds and native end margin so the divider matches the two text rows.
        if (syncColumnBounds(colView, textCol, mlp, nativeEnd)) mutated = true;
        if (collapseInline(inlineBat)) mutated = true;
        if (applyTextColumnShift(textCol, targetShift)) mutated = true;

        if (!STATE_SHOWN.equals(state)) shownCount++;
        state = STATE_SHOWN;
        lastLevel = level;
        return mutated;
    }

    private boolean syncColumnBounds(
            AeronBatteryUi.ArrivalColumnView colView,
            LinearLayout textCol,
            ViewGroup.MarginLayoutParams textMlp,
            int nativeEnd) {
        boolean changed = false;
        int textH = textCol.getHeight();
        if (textH > 0 && colView.getMinimumHeight() != textH) {
            colView.setMinimumHeight(textH);
            changed = true;
        }
        ViewGroup.LayoutParams raw = colView.getLayoutParams();
        if (raw instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) raw;
            int desiredEnd = Math.max(0, nativeEnd);
            if (flp.topMargin != textMlp.topMargin
                    || flp.bottomMargin != textMlp.bottomMargin
                    || flp.getMarginEnd() != desiredEnd) {
                flp.topMargin = textMlp.topMargin;
                flp.bottomMargin = textMlp.bottomMargin;
                flp.setMarginEnd(desiredEnd);
                colView.setLayoutParams(flp);
                changed = true;
            }
        }
        return changed;
    }

    /** Locates the verified multi-row guidance card hierarchy inside {@code status_card_view}. */
    private boolean bindFromDecor() {
        View card = shownById(decor, cardId);
        if (card == null || card.getHeight() == 0) {
            state = STATE_IDLE;
            return false;
        }
        boundCard = new WeakReference<>(card);
        View content = card.findViewById(contentId);
        if (content == null || !content.isShown()) {
            state = STATE_IDLE;
            return false;
        }
        View singleRow = singleRowId == 0 ? null : content.findViewById(singleRowId);
        boundSingleRow = new WeakReference<>(singleRow);
        if (singleRow != null && singleRow.isShown() && singleRow.getHeight() > 0) {
            state = STATE_IDLE;
            return false;
        }
        View actionBar = content.findViewById(actionBarId);
        if (actionBar == null || !actionBar.isShown()) {
            state = STATE_IDLE;
            return false;
        }
        LinearLayout column = findCardColumn(content, actionBar);
        if (column == null || column.getChildCount() < 2) {
            state = STATE_UNMATCHED;
            return false;
        }
        Slot slot = null;
        for (int i = 0; i < column.getChildCount(); i++) {
            View child = column.getChildAt(i);
            if (holds(child, actionBar)) break;
            if (child instanceof ViewGroup) {
                slot = findBatterySlot((ViewGroup) child);
                if (slot != null) break;
            }
        }
        if (slot == null) {
            state = STATE_UNMATCHED;
            return false;
        }
        boundFrame = new WeakReference<>(slot.contentFrame);
        boundTextColumn = new WeakReference<>(slot.textColumn);
        boundInlineBattery = new WeakReference<>(slot.inlineBattery);
        boundPercentView = new WeakReference<>(slot.percentView);
        hasBaseMarginEnd = false;
        shiftedParams = null;
        inlineCollapsed = false;
        collapsedParams = null;
        lastRawText = null;
        lastParsedLevel = AeronBatteryUi.UNKNOWN_LEVEL;
        widthDirty = true;
        return true;
    }

    static final class Slot {
        final FrameLayout contentFrame;
        final LinearLayout textColumn;
        final LinearLayout inlineBattery;
        final TextView percentView;

        Slot(FrameLayout contentFrame, LinearLayout textColumn, LinearLayout inlineBattery, TextView percentView) {
            this.contentFrame = contentFrame;
            this.textColumn = textColumn;
            this.inlineBattery = inlineBattery;
            this.percentView = percentView;
        }
    }

    /**
     * Matches {@code Lisp.a()} + {@code Liss.d()} + {@code Lhfh.a()} structurally without guessing extra IDs.
     * Note: {@code Liss.d()} produces {@code Lfjf}, which extends {@link ViewGroup} directly (NOT {@link LinearLayout}).
     */
    static Slot findBatterySlot(ViewGroup root) {
        if (root instanceof FrameLayout && root.getChildCount() >= 1) {
            View first = root.getChildAt(0);
            if (first instanceof LinearLayout && ((LinearLayout) first).getOrientation() == LinearLayout.VERTICAL) {
                LinearLayout textCol = (LinearLayout) first;
                if (textCol.getChildCount() >= 2 && textCol.getChildAt(1) instanceof ViewGroup) {
                    ViewGroup detailRow = (ViewGroup) textCol.getChildAt(1);
                    // Liss.d() places inline battery at child index 3; fall back to scanning LinearLayout siblings if shifted.
                    Slot matched = matchInlineInRow((FrameLayout) root, textCol, detailRow, 3);
                    if (matched != null) return matched;
                    for (int i = 0; i < detailRow.getChildCount(); i++) {
                        if (i == 3) continue;
                        matched = matchInlineInRow((FrameLayout) root, textCol, detailRow, i);
                        if (matched != null) return matched;
                    }
                }
            }
        }
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (child instanceof ViewGroup) {
                Slot found = findBatterySlot((ViewGroup) child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Slot matchInlineInRow(FrameLayout frame, LinearLayout textCol, ViewGroup detailRow, int index) {
        if (index < 0 || index >= detailRow.getChildCount()) return null;
        View candidate = detailRow.getChildAt(index);
        if (!(candidate instanceof LinearLayout)) return null;
        LinearLayout inlineBat = (LinearLayout) candidate;
        TextView percentView = extractHfhPercentView(inlineBat);
        return percentView != null ? new Slot(frame, textCol, inlineBat, percentView) : null;
    }

    /** Extracts {@code Lhfh}'s percentage {@code TextView} from {@code Liss.d()}'s inline battery container. */
    static TextView extractHfhPercentView(LinearLayout inlineBat) {
        if (inlineBat.getOrientation() != LinearLayout.HORIZONTAL || inlineBat.getChildCount() < 2) return null;
        if (!(inlineBat.getChildAt(0) instanceof TextView)) return null;
        if (!(inlineBat.getChildAt(1) instanceof FrameLayout)) return null;
        FrameLayout hfhWrapper = (FrameLayout) inlineBat.getChildAt(1);
        if (hfhWrapper.getChildCount() < 1 || !(hfhWrapper.getChildAt(0) instanceof LinearLayout)) return null;
        LinearLayout hfhRow = (LinearLayout) hfhWrapper.getChildAt(0);
        if (hfhRow.getOrientation() != LinearLayout.HORIZONTAL || hfhRow.getChildCount() < 2
                || !(hfhRow.getChildAt(0) instanceof TextView) || !(hfhRow.getChildAt(1) instanceof ImageView)) return null;
        return (TextView) hfhRow.getChildAt(0);
    }

    /**
     * Conservative natural width of Maps' native ETA/distance/time content inside {@code textCol}, excluding the
     * inline battery group being replaced. Treats Maps' horizontal custom {@link ViewGroup}s ({@code Lfjf},
     * {@code Lmak}, {@code Lmkt}/{@code Lfjl}) as horizontal rows rather than vertical stacks.
     */
    private static int requiredWidth(View view, View excluded, boolean includeFixed) {
        if (view == excluded || view.getVisibility() == View.GONE) return 0;
        int content = 0;
        if (view instanceof TextView) {
            TextView text = (TextView) view;
            CharSequence value = text.getText();
            if (value != null && value.length() > 0) {
                content = (int) Math.ceil(Layout.getDesiredWidth(value, text.getPaint()));
                content += text.getCompoundPaddingLeft() + text.getCompoundPaddingRight();
            }
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            boolean horizontal = !(group instanceof FrameLayout)
                    && (!(group instanceof LinearLayout) || ((LinearLayout) group).getOrientation() == LinearLayout.HORIZONTAL);
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child == excluded || child.getVisibility() == View.GONE) continue;
                int width = requiredWidth(child, excluded, true);
                if (width <= 0) continue;
                if (child.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) child.getLayoutParams();
                    width += Math.max(0, lp.getMarginStart()) + Math.max(0, lp.getMarginEnd());
                }
                content = horizontal ? content + width : Math.max(content, width);
            }
            if (content > 0) content += view.getPaddingLeft() + view.getPaddingRight();
        } else {
            content = view.getMeasuredWidth();
        }
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (includeFixed && lp != null && lp.width > 0) content = Math.max(content, lp.width);
        return content > 0 ? Math.max(content, view.getMinimumWidth()) : 0;
    }

    static boolean holds(View parent, View view) {
        for (Object v = view; v instanceof View; v = ((View) v).getParent()) {
            if (v == parent) return true;
        }
        return false;
    }

    private static LinearLayout findCardColumn(View contentRoot, View actionBar) {
        View child = actionBar;
        for (int depth = 0; depth < 8 && child != contentRoot && child.getParent() instanceof ViewGroup; depth++) {
            ViewGroup parent = (ViewGroup) child.getParent();
            if (parent instanceof LinearLayout
                    && ((LinearLayout) parent).getOrientation() == LinearLayout.VERTICAL
                    && parent.indexOfChild(child) > 0) {
                return (LinearLayout) parent;
            }
            child = parent;
        }
        return null;
    }

    private AeronBatteryUi.ArrivalColumnView ensureColumnView(FrameLayout frame) {
        AeronBatteryUi.ArrivalColumnView existing = boundColumnView.get();
        if (existing != null && existing.getParent() == frame) return existing;
        if (existing != null && existing.getParent() instanceof ViewGroup) {
            ((ViewGroup) existing.getParent()).removeView(existing);
        }
        for (int i = frame.getChildCount() - 1; i >= 0; i--) {
            View c = frame.getChildAt(i);
            if (c instanceof AeronBatteryUi.ArrivalColumnView) {
                AeronBatteryUi.ArrivalColumnView reused = (AeronBatteryUi.ArrivalColumnView) c;
                boundColumnView = new WeakReference<>(reused);
                return reused;
            }
        }
        AeronBatteryUi.ArrivalColumnView view = new AeronBatteryUi.ArrivalColumnView(frame.getContext());
        view.setDividerOnStart(true);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.END | Gravity.CENTER_VERTICAL);
        frame.addView(view, params);
        boundColumnView = new WeakReference<>(view);
        return view;
    }

    private boolean collapseInline(LinearLayout inlineBat) {
        ViewGroup.LayoutParams lp = inlineBat.getLayoutParams();
        if (lp == null) return false;
        if (!inlineCollapsed) {
            savedInlineAlpha = inlineBat.getAlpha();
            savedInlineA11y = inlineBat.getImportantForAccessibility();
            inlineCollapsed = true;
        } else {
            if (inlineBat.getAlpha() != 0f) savedInlineAlpha = inlineBat.getAlpha();
            if (inlineBat.getImportantForAccessibility() != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) {
                savedInlineA11y = inlineBat.getImportantForAccessibility();
            }
        }
        if (collapsedParams != lp) {
            restoreCollapsedParams();
            collapsedParams = lp;
            savedInlineW = lp.width;
            savedInlineH = lp.height;
            savedInlineMarginStart = lp instanceof ViewGroup.MarginLayoutParams
                    ? ((ViewGroup.MarginLayoutParams) lp).getMarginStart() : 0;
            savedInlineMarginEnd = lp instanceof ViewGroup.MarginLayoutParams
                    ? ((ViewGroup.MarginLayoutParams) lp).getMarginEnd() : 0;
        } else {
            if (lp.width != 0) savedInlineW = lp.width;
            if (lp.height != 0) savedInlineH = lp.height;
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                if (mlp.getMarginStart() != 0) savedInlineMarginStart = mlp.getMarginStart();
                if (mlp.getMarginEnd() != 0) savedInlineMarginEnd = mlp.getMarginEnd();
            }
        }
        if (inlineBat.getAlpha() != 0f) inlineBat.setAlpha(0f);
        if (inlineBat.getImportantForAccessibility() != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) {
            inlineBat.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        boolean marginDirty = lp instanceof ViewGroup.MarginLayoutParams
                && (((ViewGroup.MarginLayoutParams) lp).getMarginStart() != 0
                || ((ViewGroup.MarginLayoutParams) lp).getMarginEnd() != 0);
        if (lp.width != 0 || lp.height != 0 || marginDirty) {
            lp.width = 0;
            lp.height = 0;
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                mlp.setMarginStart(0);
                mlp.setMarginEnd(0);
            }
            inlineBat.setLayoutParams(lp);
            return true;
        }
        return false;
    }

    private boolean restoreCollapsedParams() {
        ViewGroup.LayoutParams lp = collapsedParams;
        if (lp == null) return false;
        boolean changed = false;
        if (lp.width == 0 && savedInlineW != 0) {
            lp.width = savedInlineW;
            changed = true;
        }
        if (lp.height == 0 && savedInlineH != 0) {
            lp.height = savedInlineH;
            changed = true;
        }
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            if (mlp.getMarginStart() == 0 && savedInlineMarginStart != 0) {
                mlp.setMarginStart(savedInlineMarginStart);
                changed = true;
            }
            if (mlp.getMarginEnd() == 0 && savedInlineMarginEnd != 0) {
                mlp.setMarginEnd(savedInlineMarginEnd);
                changed = true;
            }
        }
        collapsedParams = null;
        return changed;
    }

    private boolean applyTextColumnShift(LinearLayout textCol, int targetShift) {
        ViewGroup.LayoutParams raw = textCol.getLayoutParams();
        if (!(raw instanceof ViewGroup.MarginLayoutParams)) return false;
        ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) raw;
        if (!hasBaseMarginEnd || shiftedParams != mlp || mlp.getMarginEnd() != appliedMarginEnd) {
            if (shiftedParams != mlp) restoreShiftedParams();
            baseMarginEnd = mlp.getMarginEnd();
            shiftedParams = mlp;
            hasBaseMarginEnd = true;
        }
        int desiredEnd = baseMarginEnd + targetShift;
        appliedMarginEnd = desiredEnd;
        if (mlp.getMarginEnd() == desiredEnd) return false;
        mlp.setMarginEnd(desiredEnd);
        textCol.setLayoutParams(mlp);
        return true;
    }

    private boolean restoreShiftedParams() {
        boolean changed = hasBaseMarginEnd && shiftedParams != null
                && shiftedParams.getMarginEnd() == appliedMarginEnd
                && appliedMarginEnd != baseMarginEnd;
        if (changed) shiftedParams.setMarginEnd(baseMarginEnd);
        hasBaseMarginEnd = false;
        shiftedParams = null;
        return changed;
    }

    private boolean restore() {
        boolean mutated = restoreLayout(boundTextColumn.get(), boundInlineBattery.get());
        AeronBatteryUi.ArrivalColumnView colView = boundColumnView.get();
        if (colView != null && colView.getVisibility() != View.GONE) {
            colView.setVisibility(View.GONE);
            mutated = true;
        }
        lastRawText = null;
        lastParsedLevel = AeronBatteryUi.UNKNOWN_LEVEL;
        return mutated;
    }

    private boolean restoreLayout(LinearLayout textCol, LinearLayout inlineBat) {
        boolean mutated = false;
        ViewGroup.MarginLayoutParams oldShiftedParams = shiftedParams;
        if (restoreShiftedParams() && textCol != null && textCol.getLayoutParams() == oldShiftedParams) {
            textCol.setLayoutParams(oldShiftedParams);
            mutated = true;
        }
        if (inlineCollapsed) {
            if (inlineBat != null) {
                if (inlineBat.getAlpha() == 0f) inlineBat.setAlpha(savedInlineAlpha);
                if (inlineBat.getImportantForAccessibility() == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) {
                    inlineBat.setImportantForAccessibility(savedInlineA11y);
                }
            }
            ViewGroup.LayoutParams oldCollapsedParams = collapsedParams;
            if (restoreCollapsedParams() && inlineBat != null && inlineBat.getLayoutParams() == oldCollapsedParams) {
                inlineBat.setLayoutParams(oldCollapsedParams);
                mutated = true;
            }
            inlineCollapsed = false;
        }
        return mutated;
    }

    private static boolean night(Context context) {
        Boolean given = ColorScheme.givenNight();
        return given != null ? given : ColorScheme.nightColors(context);
    }

    private static View shownById(View view, int id) {
        if (view.getVisibility() != View.VISIBLE) return null;
        if (view.getId() == id) return view;
        if (!(view instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            View found = shownById(group.getChildAt(i), id);
            if (found != null) return found;
        }
        return null;
    }

    /** For the problem report (main process). */
    static JSONObject report() throws JSONException {
        int lvl = lastLevel;
        return new JSONObject()
                .put("installed", installed)
                .put("state", state)
                .put("shown_count", shownCount)
                .put("last_level", lvl != AeronBatteryUi.UNKNOWN_LEVEL ? lvl : JSONObject.NULL)
                .put("frame_w", lastFrameW)
                .put("avail_w", lastAvailW)
                .put("native_w", lastNativeW)
                .put("shift_w", lastShiftW)
                .put("failed", failed);
    }
}
