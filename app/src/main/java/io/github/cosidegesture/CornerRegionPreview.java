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
    private final int surfaceColor;
    private final int outlineColor;
    private final int regionColor;
    private float scale;
    private int regionWidthDp;
    private int regionHeightDp;

    CornerRegionPreview(MainActivity activity) {
        super(activity);
        density = getResources().getDisplayMetrics().density;
        var bounds = activity.getWindowManager().getMaximumWindowMetrics().getBounds();
        screenWidthDp = bounds.width() / density;
        screenHeightDp = bounds.height() / density;
        surfaceColor = activity.surfaceColor();
        outlineColor = activity.strokeColor();
        regionColor = activity.primaryColor();
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setRegion(int widthDp, int heightDp) {
        regionWidthDp = widthDp;
        regionHeightDp = heightDp;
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
        screenClip.addRoundRect(screen, 12 * density, 12 * density, Path.Direction.CW);
    }

    @Override protected void onDraw(Canvas canvas) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(surfaceColor);
        canvas.drawPath(screenClip, paint);

        int checkpoint = canvas.save();
        canvas.clipPath(screenClip);
        paint.setColor(regionColor);
        float width = regionWidthDp * scale;
        float top = screen.bottom - regionHeightDp * scale;
        canvas.drawRect(screen.left, top, screen.left + width, screen.bottom, paint);
        canvas.drawRect(screen.right - width, top, screen.right, screen.bottom, paint);
        float bottomWidth = Math.max(regionWidthDp, Math.min(regionHeightDp, screenWidthDp * 0.25f)) * scale;
        float bottomTop = screen.bottom - 50f * scale;
        canvas.drawRect(screen.left, bottomTop, screen.left + bottomWidth, screen.bottom, paint);
        canvas.drawRect(screen.right - bottomWidth, bottomTop, screen.right, screen.bottom, paint);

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
