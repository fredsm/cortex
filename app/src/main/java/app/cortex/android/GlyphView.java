package app.cortex.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

final class GlyphView extends View {
    enum Glyph { MAP, GATEWAY, BOLT, BLUETOOTH, SETTINGS, ADD_ONS, UPDATE, BACK, NEXT, CHECK, ADD }

    private final Glyph glyph;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    GlyphView(Context context, Glyph glyph, int color) {
        super(context);
        this.glyph = glyph;
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.65f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float size = Math.min(getWidth(), getHeight());
        canvas.save();
        canvas.translate((getWidth() - size) / 2, (getHeight() - size) / 2);
        canvas.scale(size / 24, size / 24);
        switch (glyph) {
            case ADD -> {
                line(canvas, 5, 12, 19, 12);
                line(canvas, 12, 5, 12, 19);
            }
            case MAP -> {
                line(canvas, 3, 5, 9, 3, 15, 5, 21, 3, 21, 19, 15, 21, 9, 19, 3, 21, 3, 5);
                line(canvas, 9, 3, 9, 19);
                line(canvas, 15, 5, 15, 21);
            }
            case GATEWAY -> {
                line(canvas, 3, 7, 20, 7, 16, 3);
                line(canvas, 20, 7, 16, 11);
                line(canvas, 21, 17, 4, 17, 8, 13);
                line(canvas, 4, 17, 8, 21);
            }
            case BOLT -> line(canvas, 13, 2, 4, 14, 11, 14, 10, 22, 20, 10, 13, 10, 13, 2);
            case BLUETOOTH -> line(canvas, 6, 6, 18, 17, 12, 22, 12, 2, 18, 7, 6, 18);
            case SETTINGS -> {
                line(canvas, 3, 6, 21, 6);
                line(canvas, 3, 12, 21, 12);
                line(canvas, 3, 18, 21, 18);
                line(canvas, 7, 3, 7, 9);
                line(canvas, 16, 9, 16, 15);
                line(canvas, 10, 15, 10, 21);
            }
            case ADD_ONS -> {
                canvas.drawRoundRect(3, 3, 10, 10, 1, 1, paint);
                canvas.drawRoundRect(3, 14, 10, 21, 1, 1, paint);
                canvas.drawRoundRect(14, 14, 21, 21, 1, 1, paint);
                line(canvas, 14, 6.5f, 21, 6.5f);
                line(canvas, 17.5f, 3, 17.5f, 10);
            }
            case UPDATE -> {
                line(canvas, 12, 3, 12, 15, 7, 10);
                line(canvas, 12, 15, 17, 10);
                line(canvas, 4, 16, 4, 21, 20, 21, 20, 16);
            }
            case BACK -> {
                line(canvas, 20, 12, 4, 12, 10, 6);
                line(canvas, 4, 12, 10, 18);
            }
            case NEXT -> line(canvas, 9, 5, 16, 12, 9, 19);
            case CHECK -> line(canvas, 5, 12, 10, 17, 19, 7);
        }
        canvas.restore();
    }

    private void line(Canvas canvas, float... coordinates) {
        path.rewind();
        path.moveTo(coordinates[0], coordinates[1]);
        for (int index = 2; index < coordinates.length; index += 2) {
            path.lineTo(coordinates[index], coordinates[index + 1]);
        }
        canvas.drawPath(path, paint);
    }
}
