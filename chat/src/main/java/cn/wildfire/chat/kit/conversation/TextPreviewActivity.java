package cn.wildfire.chat.kit.conversation;

import android.content.Context;
import android.content.Intent;
import android.text.method.LinkMovementMethod;
import android.view.View;
import android.widget.TextView;

import butterknife.Bind;
import cn.wildfire.chat.kit.WfcBaseActivity;
import cn.wildfire.chat.kit.third.utils.UIUtils;
import cn.wildfirechat.model.Conversation;
import cn.wildfirechat.chat.R;
import io.noties.markwon.Markwon;
import io.noties.markwon.SoftBreakAddsNewLinePlugin;
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin;
import io.noties.markwon.ext.tables.TablePlugin;

/**
 * 长文本消息的「查看全文」页（对齐 iOS TextPreviewViewController）：整页渲染完整 Markdown，
 * 文字用系统选字——长按选中手指所在的词，拖动两端手柄调整范围后复制，而不是像气泡那样一律全选。
 */
public class TextPreviewActivity extends WfcBaseActivity {
    private static final String EXTRA_TEXT = "text";
    private static final String EXTRA_CONVERSATION = "conversation";
    private static final String EXTRA_FOCUS_MESSAGE_ID = "focusMessageId";

    @Bind(R.id.contentTextView)
    TextView contentTextView;

    @Bind(R.id.locateTextView)
    TextView locateTextView;

    public static void start(Context context, String text) {
        start(context, text, null, -1);
    }

    /**
     * 从引用进入：focusMessageId > 0 时显示「定位到聊天位置」，点击回到会话并定位到这条消息
     */
    public static void start(Context context, String text, Conversation conversation, long focusMessageId) {
        Intent intent = new Intent(context, TextPreviewActivity.class);
        intent.putExtra(EXTRA_TEXT, text);
        if (conversation != null && focusMessageId > 0) {
            intent.putExtra(EXTRA_CONVERSATION, conversation);
            intent.putExtra(EXTRA_FOCUS_MESSAGE_ID, focusMessageId);
        }
        context.startActivity(intent);
    }

    @Override
    protected int contentLayout() {
        return R.layout.activity_text_preview;
    }

    @Override
    protected void afterViews() {
        setTitle("全文");
        String text = getIntent().getStringExtra(EXTRA_TEXT);
        // 插件与聊天气泡（TextMessageContentViewHolder）保持一致，渲染结果相同
        Markwon.builder(this)
                .usePlugin(SoftBreakAddsNewLinePlugin.create())
                .usePlugin(TablePlugin.create(this))
                .usePlugin(StrikethroughPlugin.create())
                .build()
                .setMarkdown(contentTextView, text != null ? text : "");
        // 先开启可选，再换回 LinkMovementMethod：setTextIsSelectable 会装上不响应链接点击的
        // ArrowKeyMovementMethod，换回后链接可点，长按选字仍由 TextView 的 Editor 处理
        contentTextView.setTextIsSelectable(true);
        contentTextView.setMovementMethod(LinkMovementMethod.getInstance());

        Conversation conversation = getIntent().getParcelableExtra(EXTRA_CONVERSATION);
        long focusMessageId = getIntent().getLongExtra(EXTRA_FOCUS_MESSAGE_ID, -1);
        if (conversation != null && focusMessageId > 0) {
            locateTextView.setVisibility(View.VISIBLE);
            // 正文底部留出按钮的位置，滚到底时最后几行不被挡住
            contentTextView.setPadding(contentTextView.getPaddingLeft(), contentTextView.getPaddingTop(),
                    contentTextView.getPaddingRight(), contentTextView.getPaddingBottom() + UIUtils.dip2Px(72));
            locateTextView.setOnClickListener(v -> {
                // ConversationActivity 是 singleTask：走 onNewIntent，按 toFocusMessageId
                // 加载原消息前后的消息、滚过去并高亮（与搜索结果跳转同一套逻辑）
                startActivity(ConversationActivity.buildConversationIntent(this, conversation, null, focusMessageId));
                finish();
            });
        }
    }
}
