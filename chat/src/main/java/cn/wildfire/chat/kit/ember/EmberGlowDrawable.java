package cn.wildfire.chat.kit.ember;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import cn.wildfirechat.chat.R;

/**
 * 窗口背景：Ember canvas 底色 + 顶部一处椭圆径向暖光（DESIGN.md §1）。
 * <p>
 * 光心在屏幕顶边中点，横向半径 0.6 屏宽、纵向半径 = 状态栏 + 顶栏高度，
 * 与 iOS 端导航栏 / 首页顶栏的 CanvasGlowLayer 一致。状态栏透明后它从屏幕最顶端开始，
 * 透明顶栏下方也能透出来。颜色取自 ember_tokens.xml，深浅色各一套。
 */
public class EmberGlowDrawable extends Drawable {
    private final Paint canvasPaint = new Paint();
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int glowStart;
    private final int glowMid;
    private final int glowHeight;

    public EmberGlowDrawable(Context context) {
        canvasPaint.setColor(ContextCompat.getColor(context, R.color.ember_canvas));
        glowStart = ContextCompat.getColor(context, R.color.ember_glow_start);
        glowMid = ContextCompat.getColor(context, R.color.ember_glow_mid);
        glowHeight = statusBarHeight(context) + actionBarSize(context);
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        float width = bounds.width();
        if (width <= 0 || glowHeight <= 0) {
            glowPaint.setShader(null);
            return;
        }
        float cx = bounds.left + width / 2f;
        float cy = bounds.top;
        RadialGradient gradient = new RadialGradient(cx, cy, glowHeight,
                new int[]{glowStart, glowMid, Color.TRANSPARENT},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
        // 把圆形渐变横向拉伸成椭圆：横向半径 0.6 屏宽。
        Matrix matrix = new Matrix();
        matrix.setScale(width * 0.6f / glowHeight, 1f, cx, cy);
        gradient.setLocalMatrix(matrix);
        glowPaint.setShader(gradient);
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        Rect bounds = getBounds();
        canvas.drawRect(bounds, canvasPaint);
        if (glowPaint.getShader() != null) {
            canvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.top + glowHeight, glowPaint);
        }
    }

    @Override
    public void setAlpha(int alpha) {
        canvasPaint.setAlpha(alpha);
        glowPaint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
        glowPaint.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }

    private static int statusBarHeight(Context context) {
        int id = context.getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? context.getResources().getDimensionPixelSize(id) : 0;
    }

    private static int actionBarSize(Context context) {
        TypedArray a = context.obtainStyledAttributes(new int[]{androidx.appcompat.R.attr.actionBarSize});
        try {
            return a.getDimensionPixelSize(0, 0);
        } finally {
            a.recycle();
        }
    }
}
