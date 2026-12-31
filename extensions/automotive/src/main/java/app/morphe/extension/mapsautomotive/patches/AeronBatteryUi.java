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
 * Pin + Meter shows estimated arrival and departure charge, both inline and in the guidance column.
 * SocRing shows the current vehicle charge with the same five charge bands.
 * Uses only Android API 1–29 Canvas/Paint primitives (compatible with Android 10 / API 29).
 */
final class AeronBatteryUi {
    /** Sentinel for an unknown or unreadable arrival battery level. */
    static final int UNKNOWN_LEVEL = Integer.MIN_VALUE;
    private static final int HIGH_MIN = 75, MEDIUM_MIN = 50, NORMAL_MIN = 25, AMBER_MIN = 10;
    /** Ring sweep starts at 12 o'clock and progresses clockwise proportionally to SOC (e.g. 82% = 295.2 deg). */
    static final float START_ANGLE = -90f;
    /** Pill height and outer diameter of the bold SOC ring inside {@link MapChip} (5 dp concentric margin). */
    static final float CHIP_HEIGHT_DP = 48f;
    static final float RING_DIAMETER_DP = 38f;
    /** Stroke thickness as a fraction of ring diameter (~4.6 dp on a 38 dp ring, matching the bold AERON gauge). */
    static final float RING_STROKE_RATIO = 0.12f;

    // Ice Blue in daylight, Sea Glass at night. Only low charge uses warm colors.
    private static final int DAY_HIGH = 0xFF168054, DAY_MEDIUM = 0xFF158180, DAY_NORMAL = 0xFF226D96;
    private static final int NIGHT_HIGH = 0xFF68C9AC, NIGHT_MEDIUM = 0xFF89C7A3, NIGHT_NORMAL = 0xFF77B9AD;
    private static final int DAY_AMBER = 0xFFA56B0E, NIGHT_AMBER = 0xFFD9AD68;
    private static final int DAY_RED = 0xFFB13E42, NIGHT_RED = 0xFFE57979;
    private static final int DAY_PIN = 0xFF647581;
    /** Neutral muted track for the unfilled remainder of the SOC ring; soft red when 0% (0 deg sweep) so empty reads red. */
    static final int DAY_TRACK = 0xFFDEE4E7, NIGHT_TRACK = 0xFF373C43;
    static final int DAY_TRACK_EMPTY = 0xFFFECACA, NIGHT_TRACK_EMPTY = 0xFF522528;
    /** Primary high-contrast text and divider colors (day/night). */
    static final int DAY_TEXT = 0xFF23282C, NIGHT_TEXT = 0xFFE1E6EC;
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
        if (level >= HIGH_MIN) return night ? NIGHT_HIGH : DAY_HIGH;
        if (level >= MEDIUM_MIN) return night ? NIGHT_MEDIUM : DAY_MEDIUM;
        if (level >= NORMAL_MIN) return night ? NIGHT_NORMAL : DAY_NORMAL;
        if (level >= AMBER_MIN) return night ? NIGHT_AMBER : DAY_AMBER;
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
    static boolean hasPercentSign(CharSequence text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '%' || c == '٪' || c == '％') return true;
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
        boolean thai = units.language.isThai();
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

    /** Same geometry for the inline Maps labels and the end column. All dimensions are in em. */
    static final class PinMeter {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path pin = new Path();
        private final Path bolt = new Path();
        private final Rect bounds = new Rect();
        private String number;
        private int level = UNKNOWN_LEVEL;
        private float numberWidth, groupWidth, baseline;

        PinMeter() {
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            // Icon uses a 24 x 30 viewport, centered on x=12.
            pin.moveTo(12, 1);
            pin.cubicTo(6, 1, 1, 5.8f, 1, 12);
            pin.cubicTo(1, 18, 7, 23, 11, 28.5f);
            pin.quadTo(12, 30, 13, 28.5f);
            pin.cubicTo(17, 23, 23, 18, 23, 12);
            pin.cubicTo(23, 5.8f, 18, 1, 12, 1);
            bolt.moveTo(14, 4);
            bolt.lineTo(6, 14);
            bolt.lineTo(11, 14);
            bolt.lineTo(10, 20);
            bolt.lineTo(18, 10);
            bolt.lineTo(13, 10);
            bolt.close();
        }

        void setLevel(int next) {
            if (level == next) return;
            level = next;
            number = Integer.toString(next);
        }

        private void measure(float size) {
            paint.setTextSize(size);
            numberWidth = paint.measureText(number);
            paint.getTextBounds(number, 0, number.length(), bounds);
            baseline = -(bounds.top + bounds.bottom) * .5f;
            paint.setTextSize(size * .68f);
            groupWidth = size * .91f + numberWidth + paint.measureText("%");
        }

        void draw(Canvas canvas, float cx, float cy, float width, float height, float maxSize, boolean night) {
            if (level == UNKNOWN_LEVEL || width <= 0 || height <= 0) return;
            float size = Math.min(maxSize, height / 1.29f);
            measure(size);
            if (groupWidth > width) {
                size *= width / groupWidth;
                measure(size);
            }
            int color = levelColor(level, night);
            float left = cx - groupWidth / 2;
            float center = cy - .17f * size;
            int save = canvas.save();
            try {
                canvas.translate(left, center - .47f * size);
                canvas.scale(.0319f * size, .0319f * size);
                paint.setColor(!night && level >= NORMAL_MIN ? DAY_PIN : color);
                canvas.drawPath(pin, paint);
                paint.setColor(night ? 0xFF192631 : 0xFFFFFFFF);
                if (level < 0) {
                    canvas.drawRoundRect(10.6f, 5.5f, 13.4f, 14, 1.4f, 1.4f, paint);
                    canvas.drawCircle(12, 17.5f, 1.6f, paint);
                } else {
                    canvas.drawPath(bolt, paint);
                }
            } finally {
                canvas.restoreToCount(save);
            }
            float x = left + .91f * size;
            paint.setColor(level < 0 ? color : (night ? NIGHT_TEXT : DAY_TEXT));
            paint.setTextSize(size);
            canvas.drawText(number, x, center + baseline, paint);
            paint.setTextSize(size * .68f);
            canvas.drawText("%", x + numberWidth, center + baseline, paint);

            float barWidth = Math.min(width, 2.55f * maxSize);
            float start = cx - barWidth / 2;
            float top = cy + .46f * size;
            float radius = .075f * size;
            paint.setColor(trackColor(level, night));
            canvas.drawRoundRect(start, top, start + barWidth, top + 2 * radius, radius, radius, paint);
            if (level > 0) {
                paint.setColor(color);
                float filled = barWidth * clampSoc(level) / 100f;
                canvas.drawRoundRect(start, top, start + filled, top + 2 * radius, radius, radius, paint);
            }
        }
    }

    /** Replaces only the standalone battery label, preserving its text and Maps' line metrics. */
    static final class MeterSpan extends android.text.style.ReplacementSpan {
        private final int level;
        private final PinMeter meter = new PinMeter();

        MeterSpan(int level) {
            this.level = level;
            meter.setLevel(level);
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt metrics) {
            if (metrics != null) paint.getFontMetricsInt(metrics);
            return (int) Math.ceil(2.65f * paint.getTextSize());
        }

        @Override
        public synchronized void draw(Canvas canvas, CharSequence text, int start, int end, float x,
                                      int top, int y, int bottom, Paint paint) {
            float width = getSize(paint, text, start, end, null);
            float upper = Math.max(top, y + paint.ascent());
            float lower = Math.min(bottom, y + paint.descent());
            // Use the local text color so dialogs and map panels can follow different themes.
            boolean night = android.graphics.Color.luminance(paint.getColor()) > .25f;
            meter.draw(canvas, x + width / 2, (upper + lower) / 2, width, lower - upper,
                    paint.getTextSize(), night);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof MeterSpan && ((MeterSpan) other).level == level;
        }

        @Override
        public int hashCode() {
            return 31 * MeterSpan.class.hashCode() + level;
        }
    }

    /** End column in the native navigation card. It reserves width only, never an extra row. */
    static final class ArrivalColumnView extends View {
        private final PinMeter meter = new PinMeter();
        private final Paint dividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float normalWidthPx;
        private final float compactWidthPx;
        private final float horizontalPadPx;
        private final float verticalPadPx;
        private final float normalTextSizePx;
        private final float compactTextSizePx;
        private final float dividerWidthPx;
        private final float dividerInsetPx;

        private int level = UNKNOWN_LEVEL;
        private Boolean night;
        private boolean thai;
        private boolean compact;
        private int extraWidth;

        void setExtraWidth(int pixels) {
            if (extraWidth == pixels) return;
            extraWidth = pixels;
            requestLayout();
        }
        private boolean showDivider = true;
        private boolean dividerOnStart = true;
        private String label;
        ArrivalColumnView(Context context) {
            super(context);
            normalWidthPx = dp(94);
            compactWidthPx = dp(78);
            horizontalPadPx = dp(6);
            verticalPadPx = dp(3);
            normalTextSizePx = sp(32);
            compactTextSizePx = sp(26);
            dividerWidthPx = Math.max(1f, dp(1));
            dividerInsetPx = dp(6);

            dividerPaint.setStyle(Paint.Style.FILL);
            setVisibility(View.GONE);
        }

        private float dp(float value) {
            return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
        }

        private float sp(float value) {
            return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, getResources().getDisplayMetrics());
        }

        /** Whether the vertical divider lies on the physical left edge for [rtl] and [dividerOnStart]. */
        static boolean dividerOnLeft(boolean rtl, boolean dividerOnStart) {
            return rtl != dividerOnStart;
        }

        void setShowDivider(boolean show) {
            if (showDivider == show) return;
            showDivider = show;
            requestLayout();
            invalidate();
        }

        void setDividerOnStart(boolean onStart) {
            if (dividerOnStart == onStart) return;
            dividerOnStart = onStart;
            invalidate();
        }

        void setCompact(boolean isCompact) {
            if (compact == isCompact) return;
            compact = isCompact;
            requestLayout();
            invalidate();
        }

        int desiredWidthPx() {
            return level == UNKNOWN_LEVEL ? 0 : predictedWidthPx(level, compact) + extraWidth;
        }

        int predictedWidthPx(int nextLevel, boolean isCompact) {
            if (nextLevel == UNKNOWN_LEVEL) return 0;
            return (int) Math.ceil(isCompact ? compactWidthPx : normalWidthPx);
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

            int prevWidth = desiredWidthPx();
            int prevVis = getVisibility();
            level = arrivalLevel;
            night = isNight;
            thai = isThai;
            label = arrivalLabel(arrivalLevel);
            setContentDescription(arrivalContentDescription(arrivalLevel, isThai));
            if (label == null) {
                if (prevVis != View.GONE) {
                    setVisibility(View.GONE);
                    return true;
                }
                return false;
            }
            meter.setLevel(level);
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
            int desiredH = (int) Math.ceil(2f * verticalPadPx + baseSize * 1.29f);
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
            boolean divLeft = dividerOnLeft(rtl, dividerOnStart);
            float contentLeft = (showDivider && divLeft) ? dividerWidthPx : 0f;
            float contentRight = (showDivider && !divLeft) ? w - dividerWidthPx : w;
            float availW = Math.max(1f, (contentRight - contentLeft) - 2f * horizontalPadPx);
            float availH = Math.max(1f, h - 2f * verticalPadPx);
            float cx = (contentLeft + contentRight) / 2f;

            meter.draw(canvas, cx, h / 2f, availW, availH,
                    compact ? compactTextSizePx : normalTextSizePx, Boolean.TRUE.equals(night));

            if (showDivider) {
                float divTop = Math.min(dividerInsetPx, h / 4f);
                if (divLeft) {
                    canvas.drawRect(0f, divTop, dividerWidthPx, h - divTop, dividerPaint);
                } else {
                    canvas.drawRect(w - dividerWidthPx, divTop, w, h - divTop, dividerPaint);
                }
            }
        }
    }
}
