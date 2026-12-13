package cn.wildfire.chat.kit.ember;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import cn.wildfirechat.chat.R;

/**
 * 大幅熔岩丝带（DESIGN.md §4 Ribbon field），与 iOS 端 RibbonFieldView 同一套几何：
 * 7 条正弦带 violet → magenta → coral → orange → gold 层叠，带粗细调制和 1dp 白色高光；
 * 先画一遍高斯模糊（热度），再叠清晰的一遍；下方 2/3 覆盖 canvas 渐变遮罩，文字落在暗部。
 * 一个页面最多放一处。
 * <p>
 * 丝带是深色舞台：遮罩固定用深色 canvas（{@code #0C0807}），浅色模式下也是一块暗色区域，
 * 叠在上面的文字一律用奶油白。
 */
public class RibbonFieldView extends View {
    private static final int BAND_COUNT = 7;
    private static final int SAMPLES = 72;

    private final int[] spectrum;
    private final int scrimColor;
    private final float density;
    private float seed = 0.7f;
    private float cornerRadius;

    private Bitmap rendered;
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Path clipPath = new Path();

    public RibbonFieldView(Context context) {
        this(context, null);
    }

    public RibbonFieldView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        spectrum = new int[]{
                ContextCompat.getColor(context, R.color.ember_ribbon_violet),
                ContextCompat.getColor(context, R.color.ember_ribbon_magenta),
                ContextCompat.getColor(context, R.color.ember_ribbon_coral),
                ContextCompat.getColor(context, R.color.ember_ribbon_orange),
                ContextCompat.getColor(context, R.color.ember_ribbon_gold),
        };
        scrimColor = ContextCompat.getColor(context, R.color.ember_night_canvas);
    }

    /** 不同页面用不同种子，丝带形态不重复。 */
    public void setSeed(float seed) {
        this.seed = seed;
        rendered = null;
        invalidate();
    }

    /** 圆角（英雄卡用 34dp）。 */
    public void setCornerRadius(float radiusPx) {
        this.cornerRadius = radiusPx;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rendered = null;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (rendered == null) rendered = render(w, h);
        int save = canvas.save();
        if (cornerRadius > 0) {
            clipPath.reset();
            clipPath.addRoundRect(new RectF(0, 0, w, h), cornerRadius, cornerRadius, Path.Direction.CW);
            canvas.clipPath(clipPath);
        }
        canvas.drawBitmap(rendered, 0, 0, bitmapPaint);
        canvas.restoreToCount(save);
    }

    private Bitmap render(int w, int h) {
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bitmap);
        c.drawColor(scrimColor);

        Path[] shapes = new Path[BAND_COUNT];
        Path[] crests = new Path[BAND_COUNT];
        float[] baseYs = new float[BAND_COUNT];
        float[] thick = new float[BAND_COUNT];
        for (int i = 0; i < BAND_COUNT; i++) {
            float baseY = h * (0.16f + i * 0.085f);
            float amplitude = h * (0.07f + 0.012f * i);
            float wavelength = (float) (w * (1.05 + 0.13 * Math.sin(i * 1.7 + seed)));
            float phase = i * 0.9f + seed * 1.3f;
            float thickness = h * (0.20f - 0.012f * i);
            float thicknessWavelength = w * (0.8f + 0.1f * i);
            float thicknessPhase = i * 1.4f + seed;
            float[] top = new float[SAMPLES * 2];
            float[] bottom = new float[SAMPLES * 2];
            for (int s = 0; s < SAMPLES; s++) {
                float x = w * s / (float) (SAMPLES - 1);
                float center = (float) (baseY + amplitude * Math.sin(2 * Math.PI * x / wavelength + phase));
                float swell = (float) (0.55 + 0.45 * Math.sin(2 * Math.PI * x / thicknessWavelength + thicknessPhase));
                float half = thickness * swell / 2;
                top[s * 2] = x; top[s * 2 + 1] = center - half;
                bottom[s * 2] = x; bottom[s * 2 + 1] = center + half;
            }
            Path shape = new Path();
            Path crest = new Path();
            shape.moveTo(top[0], top[1]);
            crest.moveTo(top[0], top[1]);
            for (int s = 1; s < SAMPLES; s++) {
                shape.lineTo(top[s * 2], top[s * 2 + 1]);
                crest.lineTo(top[s * 2], top[s * 2 + 1]);
            }
            for (int s = SAMPLES - 1; s >= 0; s--) shape.lineTo(bottom[s * 2], bottom[s * 2 + 1]);
            shape.close();
            shapes[i] = shape;
            crests[i] = crest;
            baseYs[i] = baseY;
            thick[i] = thickness;
        }

        // 第一遍：模糊的热度层
        Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        glow.setMaskFilter(new BlurMaskFilter(30 * density, BlurMaskFilter.Blur.NORMAL));
        for (int i = 0; i < BAND_COUNT; i++) {
            glow.setShader(bandShader(i, w, baseYs[i], thick[i]));
            c.drawPath(shapes[i], glow);
        }
        // 第二遍：清晰的丝带 + 白色发丝高光
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint crestPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        crestPaint.setStyle(Paint.Style.STROKE);
        crestPaint.setStrokeWidth(density);
        crestPaint.setColor(Color.argb(71, 255, 255, 255));
        for (int i = 0; i < BAND_COUNT; i++) {
            fill.setShader(bandShader(i, w, baseYs[i], thick[i]));
            c.drawPath(shapes[i], fill);
            c.drawPath(crests[i], crestPaint);
        }
        // 下方 2/3 的 canvas 遮罩：0 → 62% → 97%
        Paint scrim = new Paint();
        scrim.setShader(new LinearGradient(0, h * 0.33f, 0, h,
                new int[]{withAlpha(scrimColor, 0f), withAlpha(scrimColor, 0.62f), withAlpha(scrimColor, 0.97f)},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, h * 0.33f, w, h, scrim);
        return bitmap;
    }

    /** 第 i 条带取光谱中相邻两色：最早是 violet → magenta，最后是 orange → gold。 */
    private Shader bandShader(int index, int w, float baseY, float thickness) {
        float t = index / (float) (BAND_COUNT - 1) * (spectrum.length - 2);
        int lower = Math.min((int) t, spectrum.length - 2);
        return new LinearGradient(0, baseY - thickness, w, baseY + thickness,
                spectrum[lower], spectrum[lower + 1], Shader.TileMode.CLAMP);
    }

    private static int withAlpha(int color, float alpha) {
        return Color.argb(Math.round(alpha * 255), Color.red(color), Color.green(color), Color.blue(color));
    }
}
