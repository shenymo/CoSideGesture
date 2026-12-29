package io.github.cosidegesture;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

final class CornerRegionPreview extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF screen = new RectF();
    private final Path screenClip = new Path();
    private final float density;
    private final float screenWidthDp;
    private final float screenHeightDp;
    private final float topLeftRadiusDp;
    private final float topRightRadiusDp;
    private final float bottomLeftRadiusDp;
    private final float bottomRightRadiusDp;
    private final int surfaceColor;
    private final int outlineColor;
    private final int regionColor;
    private float scale;
    private int bandWidthDp;
    private int armLengthDp;

    CornerRegionPreview(MainActivity activity) {
        super(activity);
        density = getResources().getDisplayMetrics().density;
        var bounds = activity.getWindowManager().getMaximumWindowMetrics().getBounds();
        screenWidthDp = bounds.width() / density;
        screenHeightDp = bounds.height() / density;
        topLeftRadiusDp = CornerRegion.topCornerRadiusPx(activity, true, density) / density;
        topRightRadiusDp = CornerRegion.topCornerRadiusPx(activity, false, density) / density;
        bottomLeftRadiusDp = CornerRegion.bottomCornerRadiusPx(activity, true, density) / density;
        bottomRightRadiusDp = CornerRegion.bottomCornerRadiusPx(activity, false, density) / density;
        surfaceColor = activity.surfaceColor();
        outlineColor = activity.strokeColor();
        regionColor = activity.primaryColor();
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setRegion(int widthDp, int lengthDp) {
        bandWidthDp = widthDp;
        armLengthDp = lengthDp;
        invalidate();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        float padding = 16 * density;
        scale = Math.max(0, Math.min((width - 2 * padding) / screenWidthDp,
                (height - 2 * padding) / screenHeightDp));
        float screenWidth = screenWidthDp * scale;
        float screenHeight = screenHeightDp * scale;
        float left = (width - screenWidth) / 2;
        float top = (height - screenHeight) / 2;
        screen.set(left, top, left + screenWidth, top + screenHeight);
        screenClip.rewind();
        float maxRadius = Math.min(screenWidth, screenHeight) * 0.5f;
        float tl = Math.min(topLeftRadiusDp * scale, maxRadius);
        float tr = Math.min(topRightRadiusDp * scale, maxRadius);
        float br = Math.min(bottomRightRadiusDp * scale, maxRadius);
        float bl = Math.min(bottomLeftRadiusDp * scale, maxRadius);
        screenClip.addRoundRect(screen,
                new float[]{tl, tl, tr, tr, br, br, bl, bl},
                Path.Direction.CW);
    }

    @Override protected void onDraw(Canvas canvas) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(surfaceColor);
        canvas.drawPath(screenClip, paint);

        int checkpoint = canvas.save();
        canvas.clipPath(screenClip);
        paint.setColor(regionColor);
        float bandWidth = bandWidthDp * scale;
        float armLength = armLengthDp * scale;
        canvas.drawPath(CornerRegion.buildBandPath(
                screen, true, bandWidth, armLength, bottomLeftRadiusDp * scale), paint);
        canvas.drawPath(CornerRegion.buildBandPath(
                screen, false, bandWidth, armLength, bottomRightRadiusDp * scale), paint);

        paint.setColor(outlineColor);
        float center = screen.centerX();
        float bottom = screen.bottom - 5 * density;
        canvas.drawRoundRect(center - 16 * density, bottom - 2 * density,
                center + 16 * density, bottom, density, density, paint);
        canvas.restoreToCount(checkpoint);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(density);
        canvas.drawPath(screenClip, paint);
    }
}
