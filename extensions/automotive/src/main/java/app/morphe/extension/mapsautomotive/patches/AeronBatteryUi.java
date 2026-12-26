package app.morphe.extension.mapsautomotive.patches;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.View;

/**
 * AERON visual components separated from Google Maps integration points so upstream updates stay easy to review.
 * <p>
 * Calibrated to the approved AERON visual design:
 * <ul>
 * <li>Shared AERON SOC status palette (emerald green >= 50%, amber 20–49%, red <= 19%), neutral muted ring track,
 * proportional sweep-angle math (e.g. 82% = 295.2 deg), arrival text parsing and Thai/English accessibility strings;</li>
 * <li>{@link SocRing}: bold circular SOC gauge drawn inside {@link MapChip} beside the car's speed;</li>
 * <li>{@link ArrivalColumnView}: left-column arrival-battery view (status-colored destination pin with transparent
 * center cutout above large bold primary-color percentage and end-edge vertical divider) attached to the guidance
 * card ({@code status_card_view}) by {@link AeronNavCard}.</li>
 * </ul>
 * Uses only Android API 1–29 Canvas/Paint primitives (compatible with Android 10 / API 29).
 */
final class AeronBatteryUi {
    /** Sentinel for an unknown or unreadable arrival battery level. */
    static final int UNKNOWN_LEVEL = Integer.MIN_VALUE;
    /** Status thresholds matching {@link BatteryIcon.Battery}: green >= 50, yellow 20..49, red <= 19. */
    static final int GREEN_MIN = 50, YELLOW_MIN = 20;
    /** Ring sweep starts at 12 o'clock and progresses clockwise proportionally to SOC (e.g. 82% = 295.2 deg). */
    static final float START_ANGLE = -90f;
    /** Pill height and outer diameter of the bold SOC ring inside {@link MapChip} (5 dp concentric margin). */
    static final float CHIP_HEIGHT_DP = 48f;
    static final float RING_DIAMETER_DP = 38f;
    /** Stroke thickness as a fraction of ring diameter (~4.6 dp on a 38 dp ring, matching the bold AERON gauge). */
    static final float RING_STROKE_RATIO = 0.12f;

    /** AERON status palette: vibrant emerald-teal green, warm amber yellow, high-visibility red. */
    static final int DAY_GREEN = 0xFF169870, DAY_YELLOW = 0xFFE58500, DAY_RED = 0xFFDC2626;
    static final int NIGHT_GREEN = 0xFF34D399, NIGHT_YELLOW = 0xFFFBBF24, NIGHT_RED = 0xFFF87171;
    /** Neutral muted track for the unfilled remainder of the SOC ring; soft red when 0% (0 deg sweep) so empty reads red. */
    static final int DAY_TRACK = 0xFFDCE1E5, NIGHT_TRACK = 0xFF35383D;
    static final int DAY_TRACK_EMPTY = 0xFFFECACA, NIGHT_TRACK_EMPTY = 0xFF522528;
    /** Primary high-contrast text and divider colors (day/night). */
    static final int DAY_TEXT = 0xFF1F1F1F, NIGHT_TEXT = 0xFFF1F3F4;
    static final int DAY_DIVIDER = 0xFFD1D5DB, NIGHT_DIVIDER = 0xFF444746;

    private AeronBatteryUi() {
    }

    /** Whether a current-SOC reading from {@link BydBatteryPatch#shownPercent()} is fresh/valid. */
    static boolean isValidCurrentSoc(int percent) {
        return percent >= 0;
    }

    /** Clamps a battery percentage to 0..100 for ring geometry. */
    static int clampSoc(int percent) {
        return Math.max(0, Math.min(100, percent));
    }

    /** Exact clockwise sweep angle in degrees for [percent] (0% -> 0.0, 82% -> 295.2, 100% -> 360.0). */
    static float sweepAngle(int percent) {
        return clampSoc(percent) * 3.6f;
    }

    /** Status color for [level] in day or night theme. */
    static int levelColor(int level, boolean night) {
        if (level >= GREEN_MIN) return night ? NIGHT_GREEN : DAY_GREEN;
        if (level >= YELLOW_MIN) return night ? NIGHT_YELLOW : DAY_YELLOW;
        return night ? NIGHT_RED : DAY_RED;
    }

    /** Muted track color for the unfilled portion of the SOC ring (soft red when 0% so empty still reads red). */
    static int trackColor(int level, boolean night) {
        if (clampSoc(level) == 0) return night ? NIGHT_TRACK_EMPTY : DAY_TRACK_EMPTY;
        return night ? NIGHT_TRACK : DAY_TRACK;
    }

    /** Centered numeric label drawn inside the SOC ring (digits only, without '%'). */
    static String ringLabel(int percent) {
        return Integer.toString(clampSoc(percent));
    }

    /** Whether [text] contains a percent sign (ASCII '%' or Arabic '٪') so bare numbers are never misparsed as SOC. */
    private static boolean hasPercentSign(CharSequence text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '%' || c == '٪') return true;
        }
        return false;
    }

    /**
     * Parses Maps' arrival-battery percentage text, reusing {@link BatteryIcon}'s rules while requiring a percent sign.
     * Returns {@link #UNKNOWN_LEVEL} for null, empty, bare numbers, Maps' unknown sentinel ({@code -2,147,483,648%}),
     * sentences (e.g. "Arrive with 79%"), or out-of-range values.
     */
    static int parseArrivalLevel(CharSequence text) {
        if (text == null || text.length() == 0 || !hasPercentSign(text)) return UNKNOWN_LEVEL;
        if (BatteryIcon.mapsUnknown(text)) return UNKNOWN_LEVEL;
        int parsed = BatteryIcon.level(text);
        return parsed == Integer.MIN_VALUE ? UNKNOWN_LEVEL : parsed;
    }

    /** Formatted arrival percentage label (e.g. "73%"), or null when [level] is {@link #UNKNOWN_LEVEL}. */
    static String arrivalLabel(int level) {
        return level == UNKNOWN_LEVEL ? null : level + "%";
    }

    /** Accessibility text for {@link MapChip} (preserves Thai/English phrasing with or without speed). */
    static String chipContentDescription(int speed, int percent, MapsUnits.Shown units) {
        int shownPercent = clampSoc(percent);
        boolean thai = units.thai;
        if (speed >= 0) {
            return thai
                    ? "ความเร็ว " + speed + " " + units.speed + " แบต " + shownPercent + "%"
                    : "Speed " + speed + " " + units.speed + ", battery " + shownPercent + "%";
        }
        return thai ? "แบต " + shownPercent + "%" : "Battery " + shownPercent + "%";
    }

    /** Accessibility text for the navigation card's destination arrival-battery column. */
    static String arrivalContentDescription(int level, boolean thai) {
        if (level == UNKNOWN_LEVEL) {
            return thai ? "ไม่ทราบแบตเมื่อถึงปลายทาง" : "Arrival battery unknown";
        }
        return thai ? "แบตเมื่อถึงปลายทาง " + level + "%" : "Arrival battery " + level + "%";
    }

    /**
     * Circular SOC gauge for {@link MapChip}: neutral muted full-circle track, bold proportional status-colored
     * filled arc starting at 12 o'clock, and large bold centered SOC number. Allocates nothing during {@link #draw}.
     */
    static final class SocRing {
        private final float diameter;
        private final float strokeWidth;
        private final float baseTextSize;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint numberPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arcBounds = new RectF();
        private final Rect textBounds = new Rect();

        private int clamped = -1;
        private float sweep;
        private String label = "";
        private Boolean night;

        SocRing(float diameterPx, float baseTextSizePx) {
            this.diameter = Math.max(1f, diameterPx);
            this.strokeWidth = Math.max(2f, this.diameter * RING_STROKE_RATIO);
            this.baseTextSize = Math.max(1f, baseTextSizePx);
            trackPaint.setStyle(Paint.Style.STROKE);
            trackPaint.setStrokeWidth(strokeWidth);
            arcPaint.setStyle(Paint.Style.STROKE);
            arcPaint.setStrokeWidth(strokeWidth);
            arcPaint.setStrokeCap(Paint.Cap.ROUND);
            numberPaint.setTypeface(Typeface.DEFAULT_BOLD);
            numberPaint.setTextAlign(Paint.Align.CENTER);
        }

        float diameter() {
            return diameter;
        }

        void set(int percent, boolean isNight) {
            int next = clampSoc(percent);
            boolean levelChanged = next != clamped;
            boolean themeChanged = night == null || night != isNight;
            if (!levelChanged && !themeChanged) return;
            clamped = next;
            night = isNight;
            sweep = sweepAngle(next);
            label = ringLabel(next);
            trackPaint.setColor(trackColor(next, isNight));
            arcPaint.setColor(levelColor(next, isNight));
            numberPaint.setColor(next == 0 ? levelColor(0, isNight) : (isNight ? NIGHT_TEXT : DAY_TEXT));
            fitLabel();
        }

        private void fitLabel() {
            float inner = Math.max(1f, diameter - 2f * strokeWidth);
            float maxWidth = inner * 0.78f;
            float maxHeight = inner * 0.56f;
            float size = Math.min(baseTextSize, diameter * 0.45f);
            numberPaint.setTextSize(size);
            float measuredWidth = numberPaint.measureText(label);
            if (measuredWidth > maxWidth && measuredWidth > 0f) {
                size *= maxWidth / measuredWidth;
                numberPaint.setTextSize(size);
            }
            numberPaint.getTextBounds(label, 0, label.length(), textBounds);
            if (textBounds.height() > maxHeight && textBounds.height() > 0) {
                size *= maxHeight / textBounds.height();
                numberPaint.setTextSize(size);
                numberPaint.getTextBounds(label, 0, label.length(), textBounds);
            }
        }

        void draw(Canvas canvas, float left, float top) {
            if (clamped < 0) return;
            float half = diameter / 2f;
            float cx = left + half;
            float cy = top + half;
            float radius = half - strokeWidth / 2f;
            if (radius <= 0f) return;

            canvas.drawCircle(cx, cy, radius, trackPaint);
            if (clamped >= 100) {
                canvas.drawCircle(cx, cy, radius, arcPaint);
            } else if (clamped > 0 && sweep > 0f) {
                arcBounds.set(cx - radius, cy - radius, cx + radius, cy + radius);
                canvas.drawArc(arcBounds, START_ANGLE, sweep, false, arcPaint);
            }
            float baseline = cy - (textBounds.top + textBounds.bottom) / 2f;
            canvas.drawText(label, cx, baseline, numberPaint);
        }
    }

    /**
     * AERON start-edge column for the navigation guidance card ({@code status_card_view}): status-colored destination
     * pin (with transparent {@link Path.FillType#EVEN_ODD} cutout) above large bold arrival percentage in high-contrast
     * primary text (or status red when below 20%), with an end-edge vertical divider (RTL-aware). Collapses to
     * {@link View#GONE} when the arrival level is {@link #UNKNOWN_LEVEL}.
     */
    static final class ArrivalColumnView extends View {
        private final Paint pinPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path pinPath = new Path();
        private final Rect textBounds = new Rect();
        private final RectF pinHead = new RectF();

        private final float normalMinWidthPx;
        private final float compactMinWidthPx;
        private final float horizontalPadPx;
        private final float verticalPadPx;
        private final float pinHeightPx;
        private final float iconTextGapPx;
        private final float normalTextSizePx;
        private final float compactTextSizePx;
        private final float dividerWidthPx;
        private final float dividerInsetPx;

        private int level = UNKNOWN_LEVEL;
        private Boolean night;
        private boolean thai;
        private boolean compact;
        private boolean showDivider = true;
        private String label;
        private int cachedDesiredWidth = -1;
        private int measuredLevel = UNKNOWN_LEVEL;
        private boolean measuredCompact;
        private int measuredWidth = -1;

        ArrivalColumnView(Context context) {
            super(context);
            normalMinWidthPx = dp(78);
            compactMinWidthPx = dp(64);
            horizontalPadPx = dp(8);
            verticalPadPx = dp(3);
            pinHeightPx = dp(21);
            iconTextGapPx = dp(4);
            normalTextSizePx = sp(26);
            compactTextSizePx = sp(22);
            dividerWidthPx = Math.max(1f, dp(1));
            dividerInsetPx = dp(6);

            pinPaint.setStyle(Paint.Style.FILL);
            pinPath.setFillType(Path.FillType.EVEN_ODD);
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            textPaint.setTextAlign(Paint.Align.CENTER);
            dividerPaint.setStyle(Paint.Style.FILL);
            setVisibility(View.GONE);
        }

        private float dp(float value) {
            return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
        }

        private float sp(float value) {
            return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, getResources().getDisplayMetrics());
        }

        void setShowDivider(boolean show) {
            if (showDivider == show) return;
            showDivider = show;
            cachedDesiredWidth = -1;
            measuredWidth = -1;
            requestLayout();
            invalidate();
        }

        void setCompact(boolean isCompact) {
            if (compact == isCompact) return;
            compact = isCompact;
            cachedDesiredWidth = -1;
            requestLayout();
            invalidate();
        }

        int desiredWidthPx() {
            if (label == null) return 0;
            if (cachedDesiredWidth >= 0) return cachedDesiredWidth;
            cachedDesiredWidth = predictedWidthPx(level, compact);
            return cachedDesiredWidth;
        }

        /** Measures candidate width without changing visibility or requesting layout. */
        int predictedWidthPx(int nextLevel, boolean isCompact) {
            if (nextLevel == UNKNOWN_LEVEL) return 0;
            if (measuredWidth >= 0 && measuredLevel == nextLevel && measuredCompact == isCompact) {
                return measuredWidth;
            }
            float baseSize = isCompact ? compactTextSizePx : normalTextSizePx;
            float minW = isCompact ? compactMinWidthPx : normalMinWidthPx;
            textPaint.setTextSize(baseSize);
            float neededTextWidth = Math.max(textPaint.measureText("88%"), textPaint.measureText(arrivalLabel(nextLevel)));
            measuredWidth = (int) Math.ceil(Math.max(minW, neededTextWidth + 2f * horizontalPadPx
                    + (showDivider ? dividerWidthPx : 0f)));
            measuredLevel = nextLevel;
            measuredCompact = isCompact;
            return measuredWidth;
        }

        /** Updates from Maps' raw arrival-battery text; hides cleanly when unknown or unreadable. */
        void setArrivalText(CharSequence rawText, boolean isNight, boolean isThai) {
            setArrivalLevel(parseArrivalLevel(rawText), isNight, isThai);
        }

        /** Updates state; returns true if visibility or desired width changed so the caller can avoid redundant work. */
        boolean setArrivalLevel(int arrivalLevel, boolean isNight, boolean isThai) {
            int targetVis = arrivalLevel == UNKNOWN_LEVEL ? View.GONE : View.VISIBLE;
            boolean sameState = arrivalLevel == level
                    && night != null && night == isNight
                    && isThai == thai
                    && getVisibility() == targetVis;
            if (sameState) return false;

            int prevWidth = cachedDesiredWidth;
            int prevVis = getVisibility();
            level = arrivalLevel;
            night = isNight;
            thai = isThai;
            label = arrivalLabel(arrivalLevel);
            cachedDesiredWidth = -1;
            setContentDescription(arrivalContentDescription(arrivalLevel, isThai));
            if (label == null) {
                if (prevVis != View.GONE) {
                    setVisibility(View.GONE);
                    return true;
                }
                return false;
            }
            int statusColor = levelColor(arrivalLevel, isNight);
            pinPaint.setColor(statusColor);
            // Match AERON reference: bold high-contrast primary text for percentage, pin carries status color
            // (critical < 20% highlights text in status red for low-battery warning).
            textPaint.setColor(arrivalLevel < YELLOW_MIN ? statusColor : (isNight ? NIGHT_TEXT : DAY_TEXT));
            dividerPaint.setColor(isNight ? NIGHT_DIVIDER : DAY_DIVIDER);
            boolean visChanged = prevVis != View.VISIBLE;
            if (visChanged) setVisibility(View.VISIBLE);
            int nextWidth = desiredWidthPx();
            if (visChanged || nextWidth != prevWidth) {
                requestLayout();
            }
            invalidate();
            return visChanged || nextWidth != prevWidth;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (label == null) {
                setMeasuredDimension(0, 0);
                return;
            }
            int desiredW = desiredWidthPx();
            float baseSize = compact ? compactTextSizePx : normalTextSizePx;
            textPaint.setTextSize(baseSize);
            textPaint.getTextBounds(label, 0, label.length(), textBounds);
            int desiredH = (int) Math.ceil(2f * verticalPadPx + pinHeightPx + iconTextGapPx + Math.max(textBounds.height(), baseSize * 0.85f));
            desiredH = Math.max(desiredH, getSuggestedMinimumHeight());
            setMeasuredDimension(resolveSize(desiredW, widthMeasureSpec), resolveSize(desiredH, heightMeasureSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (label == null) return;
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            float contentLeft = (showDivider && rtl) ? dividerWidthPx : 0f;
            float contentRight = (showDivider && !rtl) ? w - dividerWidthPx : w;
            float availW = Math.max(1f, (contentRight - contentLeft) - 2f * horizontalPadPx);
            float availH = Math.max(1f, h - 2f * verticalPadPx);
            float cx = (contentLeft + contentRight) / 2f;

            float pinH = Math.min(pinHeightPx, availH * 0.36f);
            float gap = Math.min(iconTextGapPx, availH * 0.08f);
            float maxTextH = Math.max(1f, availH - pinH - gap);

            // Fit percentage text within both column width and available height so compact/split-screen never clips.
            float size = compact ? compactTextSizePx : normalTextSizePx;
            textPaint.setTextSize(size);
            float measured = textPaint.measureText(label);
            if (measured > availW && measured > 0f) {
                size *= availW / measured;
                textPaint.setTextSize(size);
            }
            textPaint.getTextBounds(label, 0, label.length(), textBounds);
            if (textBounds.height() > maxTextH && textBounds.height() > 0) {
                size *= maxTextH / textBounds.height();
                textPaint.setTextSize(size);
                textPaint.getTextBounds(label, 0, label.length(), textBounds);
            }

            float textH = Math.max(1f, textBounds.height());
            float totalH = pinH + gap + textH;
            float top = (h - totalH) / 2f;

            drawPin(canvas, cx, top, pinH);

            float textCenterY = top + pinH + gap + textH / 2f;
            float baseline = textCenterY - (textBounds.top + textBounds.bottom) / 2f;
            canvas.drawText(label, cx, baseline, textPaint);

            if (showDivider) {
                float divTop = Math.min(dividerInsetPx, h / 4f);
                if (rtl) {
                    canvas.drawRect(0f, divTop, dividerWidthPx, h - divTop, dividerPaint);
                } else {
                    canvas.drawRect(w - dividerWidthPx, divTop, w, h - divTop, dividerPaint);
                }
            }
        }

        private void drawPin(Canvas canvas, float cx, float top, float pinH) {
            float r = pinH * 0.36f;
            float headCy = top + r;
            float tipY = top + pinH;
            pinPath.rewind();
            pinHead.set(cx - r, headCy - r, cx + r, headCy + r);
            pinPath.arcTo(pinHead, 150f, 240f, true);
            pinPath.lineTo(cx, tipY);
            pinPath.close();
            // Transparent center hole via EVEN_ODD fill type so the pin works cleanly over any card surface color.
            pinPath.addCircle(cx, headCy, r * 0.38f, Path.Direction.CCW);
            canvas.drawPath(pinPath, pinPaint);
        }
    }
}
