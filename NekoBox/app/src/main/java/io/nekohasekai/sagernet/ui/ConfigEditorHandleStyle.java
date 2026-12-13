package io.nekohasekai.sagernet.ui;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

import androidx.annotation.NonNull;

import io.github.rosemoe.sora.widget.style.SelectionHandleStyle;

final class ConfigEditorHandleStyle implements SelectionHandleStyle {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path drop = new Path();
    private final float dp;
    private int alpha = 255;
    private float scale = 1f;

    ConfigEditorHandleStyle(float dp) {
        this.dp = dp;
        // MG.4 uses the same 18 × 22 dp drop for insertion and both selection ends.
        drop.moveTo(0f, 0f);
        drop.cubicTo(4f, 5f, 9f, 8f, 9f, 13f);
        drop.cubicTo(9f, 18f, 5f, 22f, 0f, 22f);
        drop.cubicTo(-5f, 22f, -9f, 18f, -9f, 13f);
        drop.cubicTo(-9f, 8f, -4f, 5f, 0f, 0f);
        drop.close();
    }

    @Override
    public void draw(@NonNull Canvas canvas, int type, float x, float y, int rowHeight, int color,
                     @NonNull HandleDescriptor descriptor) {
        float size = dp * scale;
        int save = canvas.save();
        canvas.translate(x, y);
        canvas.scale(size, size);
        paint.setColor(color);
        paint.setAlpha(alpha);
        canvas.drawPath(drop, paint);
        canvas.restoreToCount(save);
        descriptor.set(x - 9f * size, y, x + 9f * size, y + 22f * size, ALIGN_CENTER);
    }

    @Override
    public void setAlpha(int alpha) {
        this.alpha = alpha;
    }

    @Override
    public void setScale(float scale) {
        this.scale = scale;
    }
}
