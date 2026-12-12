package cn.wildfire.chat.kit.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.text.Layout;
import android.text.Spannable;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.CharacterStyle;
import android.text.style.URLSpan;
import android.util.AttributeSet;

import androidx.appcompat.widget.AppCompatTextView;

/**
 * 链接下划线用「链接色 60% 透明度」的细线，比文字淡一点，与 iOS 端一致。
 * <p>
 * 系统 URLSpan（autoLink 识别出的链接、Markwon 的 LinkSpan 都是它的子类）默认画的是与文字
 * 同色、不透明的下划线，而设置下划线颜色的接口在 Android 10 以下是隐藏 API。所以这里在
 * setText 之后给每个 URLSpan 叠一个去掉下划线的 span，再在 onDraw 里按 Layout 逐行自己画线。
 */
public class LinkUnderlineTextView extends AppCompatTextView {

    private static final float UNDERLINE_ALPHA = 0.6f;

    private Paint underlinePaint;

    public LinkUnderlineTextView(Context context) {
        super(context);
    }

    public LinkUnderlineTextView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public LinkUnderlineTextView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    public void setText(CharSequence text, BufferType type) {
        // 父类构造期间也会调到这里，此时本类字段尚未初始化，这里不能用字段
        super.setText(text, type);
        // autoLink 在 super.setText 里已经加好 URLSpan；TextView 持有的是自己的副本，不会改到调用方缓存的 Spanned
        CharSequence current = getText();
        if (!(current instanceof Spannable)) {
            return;
        }
        Spannable spannable = (Spannable) current;
        for (URLSpan span : spannable.getSpans(0, spannable.length(), URLSpan.class)) {
            int start = spannable.getSpanStart(span);
            int end = spannable.getSpanEnd(span);
            if (start < end && spannable.getSpans(start, end, NoUnderlineSpan.class).length == 0) {
                // 后加的 span 后执行 updateDrawState，能覆盖 URLSpan 打开的下划线
                spannable.setSpan(new NoUnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        CharSequence text = getText();
        Layout layout = getLayout();
        if (!(text instanceof Spanned) || layout == null) {
            return;
        }
        Spanned spanned = (Spanned) text;
        URLSpan[] spans = spanned.getSpans(0, spanned.length(), URLSpan.class);
        if (spans.length == 0) {
            return;
        }
        if (underlinePaint == null) {
            underlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            underlinePaint.setStyle(Paint.Style.FILL);
        }
        int linkColor = getLinkTextColors() != null ? getLinkTextColors().getColorForState(getDrawableState(), getCurrentTextColor()) : getCurrentTextColor();
        // 流式输出闪烁时文字整体变透明，下划线跟着文字透明度走
        float textAlpha = Color.alpha(getCurrentTextColor()) / 255f;
        underlinePaint.setColor(linkColor);
        underlinePaint.setAlpha(Math.round(Color.alpha(linkColor) * UNDERLINE_ALPHA * textAlpha));

        float thickness = Math.max(1f, getResources().getDisplayMetrics().density);
        float offset = getTextSize() * 0.12f;

        canvas.save();
        canvas.translate(getCompoundPaddingLeft(), getExtendedPaddingTop());
        for (URLSpan span : spans) {
            int start = spanned.getSpanStart(span);
            int end = spanned.getSpanEnd(span);
            if (start < 0 || end <= start) {
                continue;
            }
            int firstLine = layout.getLineForOffset(start);
            int lastLine = layout.getLineForOffset(end - 1);
            for (int line = firstLine; line <= lastLine; line++) {
                // 续行不能用 getLineLeft：左对齐时它恒返回 0，不含列表项、引用块等 LeadingMarginSpan 的缩进
                int lineStartOffset = line == firstLine ? start : layout.getLineStart(line);
                float left = layout.getPrimaryHorizontal(lineStartOffset);
                float right;
                if (line == lastLine && end < layout.getLineEnd(line)) {
                    right = layout.getPrimaryHorizontal(end);
                } else {
                    right = layout.getLineRight(line);
                }
                if (right <= left) {
                    continue;
                }
                float y = layout.getLineBaseline(line) + offset;
                canvas.drawRect(left, y, right, y + thickness, underlinePaint);
            }
        }
        canvas.restore();
    }

    private static class NoUnderlineSpan extends CharacterStyle {
        @Override
        public void updateDrawState(TextPaint tp) {
            tp.setUnderlineText(false);
        }
    }
}
