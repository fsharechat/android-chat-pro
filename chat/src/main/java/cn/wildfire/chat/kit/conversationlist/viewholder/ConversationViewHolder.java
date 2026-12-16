package cn.wildfire.chat.kit.conversationlist.viewholder;

import android.content.Intent;
import android.text.TextUtils;
import android.text.style.ImageSpan;
import android.util.Log;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProviders;
import androidx.recyclerview.widget.RecyclerView;

import com.lqr.emoji.MoonUtils;

import java.util.Arrays;
import java.util.List;

import butterknife.Bind;
import butterknife.ButterKnife;
import cn.wildfire.chat.kit.annotation.ConversationContextMenuItem;
import cn.wildfire.chat.kit.conversation.ConversationActivity;
import cn.wildfire.chat.kit.conversation.Draft;
import cn.wildfire.chat.kit.conversationlist.ConversationListFragment;
import cn.wildfire.chat.kit.conversationlist.ConversationListViewModel;
import cn.wildfire.chat.kit.conversationlist.ConversationListViewModelFactory;
import cn.wildfire.chat.kit.group.GroupViewModel;
import cn.wildfire.chat.kit.third.utils.TimeUtils;
import cn.wildfirechat.chat.R;
import cn.wildfirechat.client.ConnectionStatus;
import cn.wildfirechat.message.Message;
import cn.wildfirechat.message.core.MessageDirection;
import cn.wildfirechat.message.notification.NotificationMessageContent;
import cn.wildfirechat.model.Conversation;
import cn.wildfirechat.model.ConversationInfo;
import cn.wildfirechat.model.GroupInfo;
import cn.wildfirechat.model.GroupMember;
import cn.wildfirechat.remote.ChatManager;
import de.hdodenhof.circleimageview.CircleImageView;

@SuppressWarnings("unused")
public abstract class ConversationViewHolder extends RecyclerView.ViewHolder {
    protected Fragment fragment;
    protected View itemView;
    protected ConversationInfo conversationInfo;
    protected int position;
    protected RecyclerView.Adapter adapter;
    protected ConversationListViewModel conversationListViewModel;

    @Bind(R.id.nameTextView)
    protected TextView nameTextView;
    @Bind(R.id.timeTextView)
    protected TextView timeTextView;
    @Bind(R.id.portraitImageView)
    protected CircleImageView portraitImageView;
    @Bind(R.id.slient)
    protected ImageView silentImageView;
    @Bind(R.id.unreadCountTextView)
    protected TextView unreadCountTextView;
    @Bind(R.id.unreadDotView)
    protected View unreadDotView;
    @Bind(R.id.contentTextView)
    protected TextView contentTextView;
    @Bind(R.id.promptTextView)
    protected TextView promptTextView;

    @Bind(R.id.statusImageView)
    protected ImageView statusImageView;

    public ConversationViewHolder(Fragment fragment, RecyclerView.Adapter adapter, View itemView) {
        super(itemView);
        this.fragment = fragment;
        this.itemView = itemView;
        this.adapter = adapter;
        ButterKnife.bind(this, itemView);
        conversationListViewModel = ViewModelProviders
                .of(fragment, new ConversationListViewModelFactory(Arrays.asList(Conversation.ConversationType.Single, Conversation.ConversationType.Group), Arrays.asList(0)))
                .get(ConversationListViewModel.class);
    }

    final public void onBind(ConversationInfo conversationInfo, int position) {
        this.conversationInfo = conversationInfo;
        this.position = position;
        onBind(conversationInfo);
    }

    /**
     * 设置头像、名称
     *
     * @param conversationInfo
     */
    protected abstract void onBindConversationInfo(ConversationInfo conversationInfo);

    public void onBind(ConversationInfo conversationInfo) {
        onBindConversationInfo(conversationInfo);

        timeTextView.setText(TimeUtils.getMsgFormatTime(conversationInfo.timestamp));
        silentImageView.setVisibility(conversationInfo.isSilent ? View.VISIBLE : View.GONE);
        statusImageView.setVisibility(View.GONE);

        itemView.setBackgroundResource(conversationInfo.isTop ? R.drawable.selector_ember_row_top : R.drawable.selector_ember_row);
        int unread = conversationInfo.unreadCount.unread;
        // 免打扰：头像右上角红点 + 预览前缀"[N条]"；否则右侧数字角标（同微信）
        if (unread > 0 && !conversationInfo.isSilent) {
            unreadCountTextView.setVisibility(View.VISIBLE);
            unreadCountTextView.setText(unread > 99 ? "99+" : String.valueOf(unread));
        } else {
            unreadCountTextView.setVisibility(View.GONE);
        }
        unreadDotView.setVisibility(unread > 0 && conversationInfo.isSilent ? View.VISIBLE : View.GONE);

        Draft draft = Draft.fromDraftJson(conversationInfo.draft);
        if (draft != null && !TextUtils.isEmpty(draft.getContent())) {
            MoonUtils.identifyFaceExpression(fragment.getActivity(), contentTextView, draft.getContent(), ImageSpan.ALIGN_BOTTOM);
            setViewVisibility(R.id.promptTextView, View.VISIBLE);
            setViewVisibility(R.id.contentTextView, View.VISIBLE);
        } else {
            if (conversationInfo.unreadCount.unreadMentionAll > 0 || conversationInfo.unreadCount.unreadMention > 0) {
                promptTextView.setText("[有人@我]");
                setViewVisibility(R.id.promptTextView, View.VISIBLE);
            } else {
                setViewVisibility(R.id.promptTextView, View.GONE);
            }
            setViewVisibility(R.id.contentTextView, View.VISIBLE);
            if (conversationInfo.lastMessage != null && conversationInfo.lastMessage.content != null) {
                String content = "";
                Message lastMessage = conversationInfo.lastMessage;
                // the message maybe invalid
                try {
                    // 群聊他人消息显示"发送者: 摘要"；群提示类通知消息不加发送者
                    if (conversationInfo.conversation.type == Conversation.ConversationType.Group
                            && lastMessage.direction == MessageDirection.Receive
                            && !(lastMessage.content instanceof NotificationMessageContent)) {
                        GroupViewModel groupViewModel = ViewModelProviders.of(fragment).get(GroupViewModel.class);
                        String senderDisplayName = groupViewModel.getGroupMemberDisplayName(conversationInfo.conversation.target, conversationInfo.lastMessage.sender);
                        content = TextUtils.isEmpty(senderDisplayName) ? lastMessage.digest() : senderDisplayName + ": " + lastMessage.digest();
                    } else {
                        content = lastMessage.digest();
                    }
                    if (conversationInfo.isSilent && unread > 1) {
                        content = "[" + unread + "条] " + content;
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                }
                MoonUtils.identifyFaceExpression(fragment.getActivity(), contentTextView, content, ImageSpan.ALIGN_BOTTOM);

                switch (lastMessage.status) {
                    case Sending:
                        statusImageView.setVisibility(View.VISIBLE);
                        // TODO update sending image resource
                        statusImageView.setImageResource(R.mipmap.ic_sending);
                        break;
                    case Send_Failure:
                        statusImageView.setVisibility(View.VISIBLE);
                        statusImageView.setImageResource(R.mipmap.img_error);
                        break;
                    default:
                        statusImageView.setVisibility(View.GONE);
                        break;
                }

            } else {
                contentTextView.setText("");
            }
        }
    }

    public void onClick(View itemView) {
        conversationListViewModel.clearConversationUnreadStatus(conversationInfo);
        boolean connected = conversationListViewModel.connectionStatusLiveData().getValue() != null ? conversationListViewModel.connectionStatusLiveData().getValue() == ConnectionStatus.ConnectionStatusConnected : false;
        Log.d("ConversationViewHolder","connection status "+connected);
        Intent intent = new Intent(fragment.getActivity(), ConversationActivity.class);
        intent.putExtra("conversation", conversationInfo.conversation);
        fragment.startActivityForResult(intent, ConversationListFragment.REQUEST_OPEN_CONVERSATION);
    }

    @ConversationContextMenuItem(tag = ConversationContextMenuItemTags.TAG_REMOVE,
            title = "删除会话",
            icon = R.drawable.ic_menu_delete_conv,
            destructive = true,
            confirm = true,
            confirmPrompt = "确认删除会话？",
            priority = 0)
    public void removeConversation(View itemView, ConversationInfo conversationInfo) {
        conversationListViewModel.removeConversation(conversationInfo);
    }

    @ConversationContextMenuItem(tag = ConversationContextMenuItemTags.TAG_REMOVE,
            title = "清空会话",
            icon = R.drawable.ic_menu_clear,
            destructive = true,
            confirm = true,
            confirmPrompt = "确认清空会话？",
            priority = 0)
    public void clearMessages(View itemView, ConversationInfo conversationInfo) {
        conversationListViewModel.clearMessages(conversationInfo.conversation);
    }

    @ConversationContextMenuItem(tag = ConversationContextMenuItemTags.TAG_TOP, title = "置顶", icon = R.drawable.ic_menu_pin, priority = 1)
    public void stickConversationTop(View itemView, ConversationInfo conversationInfo) {
        conversationListViewModel.setConversationTop(conversationInfo, true);
    }

    @ConversationContextMenuItem(tag = ConversationContextMenuItemTags.TAG_CANCEL_TOP, title = "取消置顶", icon = R.drawable.ic_menu_unpin, priority = 2)
    public void cancelStickConversationTop(View itemView, ConversationInfo conversationInfo) {
        conversationListViewModel.setConversationTop(conversationInfo, false);
    }

    @ConversationContextMenuItem(tag = ConversationContextMenuItemTags.TAG_SILENT, title = "消息免打扰", icon = R.drawable.ic_menu_silent, priority = 3)
    public void silentConversation(View itemView, ConversationInfo conversationInfo) {
        conversationListViewModel.setConversationSilent(conversationInfo, true);
    }

    @ConversationContextMenuItem(tag = ConversationContextMenuItemTags.TAG_CANCEL_SILENT, title = "取消免打扰", icon = R.drawable.ic_menu_unsilent, priority = 4)
    public void cancelSilentConversation(View itemView, ConversationInfo conversationInfo) {
        conversationListViewModel.setConversationSilent(conversationInfo, false);
    }

    /**
     * @param conversationInfo
     * @param itemTag
     * @return 返回true，将从context menu中排除
     */
    public boolean contextMenuItemFilter(ConversationInfo conversationInfo, String itemTag) {
        if (ConversationContextMenuItemTags.TAG_TOP.equals(itemTag)) {
            return conversationInfo.isTop;
        }

        if (ConversationContextMenuItemTags.TAG_CANCEL_TOP.equals(itemTag)) {
            return !conversationInfo.isTop;
        }

        if (ConversationContextMenuItemTags.TAG_SILENT.equals(itemTag)) {
            return conversationInfo.isSilent;
        }

        if (ConversationContextMenuItemTags.TAG_CANCEL_SILENT.equals(itemTag)) {
            return !conversationInfo.isSilent;
        }
        return false;
    }

    protected <T extends View> T getView(int viewId) {
        View view;
        view = itemView.findViewById(viewId);
        return (T) view;
    }

    protected ConversationViewHolder setViewVisibility(int viewId, int visibility) {
        View view = itemView.findViewById(viewId);
        view.setVisibility(visibility);
        return this;
    }

}
