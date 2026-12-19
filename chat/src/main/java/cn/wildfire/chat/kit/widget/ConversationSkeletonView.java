package cn.wildfire.chat.kit.widget;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.provider.Settings;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import cn.wildfirechat.chat.R;

/**
 * 首次登录拉取首屏期间铺满会话列表的骨架屏：按会话列表项的尺寸画出头像、名称、时间、预览的灰色占位，
 * 行数随高度铺满；一道高光从左往右扫过整屏。
 * <p>
 * 所有占位合成一条 Path：先画底色，再用同一条 Path 裁剪后画一层平移的渐变高光，
 * 所以整屏只有同步的一道高光。系统关闭了动画（动画时长缩放为 0）时只显示静态占位。
 */
public class ConversationSkeletonView extends View {
    private static final float[] NAME_WIDTHS = {0.38f, 0.52f, 0.30f, 0.46f, 0.34f, 0.56f, 0.42f};
    private static final float[] PREVIEW_WIDTHS = {0.78f, 0.62f, 0.86f, 0.70f, 0.58f, 0.82f, 0.66f};
    private static final long SWEEP_DURATION_MS = 1400;

    private final float density;
    // 与 conversationlist_item_conversation 一致：左右 16dp，上下 7dp，头像 48dp（占 52dp 的位）
    private final float rowHeight;
    private final float horizontalInset;
    private final float avatarSlot;
    private final float avatarSize;
    private final float textGap;

    private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path placeholderPath = new Path();
    private final Matrix shaderMatrix = new Matrix();
    private LinearGradient shineShader;
    private ValueAnimator animator;
    private float sweepFraction;

    public ConversationSkeletonView(Context context) {
        this(context, null);
    }

    public ConversationSkeletonView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        rowHeight = 66 * density;
        horizontalInset = 16 * density;
        avatarSlot = 52 * density;
        avatarSize = 48 * density;
        textGap = 8 * density;
        basePaint.setColor(ContextCompat.getColor(context, R.color.skeleton_base));
        setContentDescription("正在加载会话");
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        buildPath(w, h);
        int shine = ContextCompat.getColor(getContext(), R.color.skeleton_shine);
        int clear = shine & 0x00FFFFFF;
        // 高光带宽度为视图宽度，渐变中间最亮；平移范围从左侧外面到右侧外面
        shineShader = new LinearGradient(0, 0, Math.max(1, w), 0,
                new int[]{clear, shine, clear}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
        shinePaint.setShader(shineShader);
    }

    private void buildPath(int width, int height) {
        placeholderPath.reset();
        float radius = 5 * density;
        float textX = horizontalInset + avatarSlot + textGap;
        float timeWidth = 40 * density;
        float nameAvailable = Math.max(0, width - textX - horizontalInset - timeWidth - textGap);
        float previewAvailable = Math.max(0, width - textX - horizontalInset);

        int index = 0;
        for (float top = 0; top < height; top += rowHeight, index++) {
            float centerY = top + rowHeight / 2;
            float avatarLeft = horizontalInset + (avatarSlot - avatarSize) / 2;
            placeholderPath.addCircle(avatarLeft + avatarSize / 2, centerY, avatarSize / 2, Path.Direction.CW);

            float nameWidth = nameAvailable * NAME_WIDTHS[index % NAME_WIDTHS.length];
            placeholderPath.addRoundRect(new RectF(textX, centerY - 16 * density, textX + nameWidth, centerY - 2 * density),
                    radius, radius, Path.Direction.CW);
            float timeRight = width - horizontalInset;
            placeholderPath.addRoundRect(new RectF(timeRight - timeWidth, centerY - 15 * density, timeRight, centerY - 3 * density),
                    radius, radius, Path.Direction.CW);
            float previewWidth = previewAvailable * PREVIEW_WIDTHS[index % PREVIEW_WIDTHS.length];
            placeholderPath.addRoundRect(new RectF(textX, centerY + 5 * density, textX + previewWidth, centerY + 17 * density),
                    radius, radius, Path.Direction.CW);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawPath(placeholderPath, basePaint);
        if (shineShader == null || animator == null) {
            return;
        }
        float width = getWidth();
        shaderMatrix.setTranslate(-width + sweepFraction * 2 * width, 0);
        shineShader.setLocalMatrix(shaderMatrix);
        canvas.drawPath(placeholderPath, shinePaint);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateAnimation();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopAnimation();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        updateAnimation();
    }

    private void updateAnimation() {
        boolean shouldRun = isAttachedToWindow() && isShown() && animationsEnabled();
        if (shouldRun && animator == null) {
            animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(SWEEP_DURATION_MS);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.setInterpolator(new AccelerateDecelerateInterpolator());
            animator.addUpdateListener(animation -> {
                sweepFraction = (float) animation.getAnimatedValue();
                invalidate();
            });
            animator.start();
        } else if (!shouldRun) {
            stopAnimation();
        }
    }

    private void stopAnimation() {
        if (animator != null) {
            animator.cancel();
            animator = null;
            invalidate();
        }
    }

    private boolean animationsEnabled() {
        float scale = Settings.Global.getFloat(getContext().getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        return scale > 0f;
    }
}
