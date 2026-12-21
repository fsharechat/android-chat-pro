package cn.wildfirechat.message;

import android.os.Parcel;
import android.os.Parcelable;
import android.text.TextUtils;

import com.alibaba.fastjson.JSONObject;

import cn.wildfirechat.message.core.MessageContentType;
import cn.wildfirechat.message.core.MessageDirection;
import cn.wildfirechat.message.core.MessageStatus;

/**
 * 消息引用
 * <p>
 * 引用信息放在文本消息（type=1）MessageContent 的 content 字段里，JSON 格式（四端一致）：
 * {"quote":{"u":"<原消息 messageUid>","i":"<原发送者 uid>","n":"<发送者显示名>","d":"<摘要>","t":<原消息 type>}}
 * <ul>
 * <li>只有文本消息能带引用：其他类型的 content 已被占用（文件大小、位置 JSON、语音/视频时长）</li>
 * <li>u 用字符串：Web 端 JS number 存不下 64 位 messageUid</li>
 * <li>存的是快照，显示时不依赖原消息是否在本地</li>
 * <li>旧版本只读 searchableContent，收到带引用的消息会显示成普通文本</li>
 * </ul>
 * JSON 用 fastjson 而不是 org.json：后者在 JVM 单测里只有空实现。
 */
public class QuoteInfo implements Parcelable {
    /** 摘要最长字数（按码点） */
    public static final int DIGEST_MAX = 100;

    private static final String FILE_NAME_PREFIX = "[文件] ";

    public long messageUid;
    public String userId;
    public String userDisplayName;
    public String digest;
    public int contentType;

    public QuoteInfo() {
    }

    public QuoteInfo(long messageUid, String userId, String userDisplayName, String digest, int contentType) {
        this.messageUid = messageUid;
        this.userId = userId;
        this.userDisplayName = userDisplayName;
        this.digest = digest;
        this.contentType = contentType;
    }

    /** 可被引用的消息类型：用户发出的普通消息；通知、撤回提示、通话记录不可引用 */
    public static boolean isQuotableType(int type) {
        return type >= MessageContentType.ContentType_Text && type <= 9;
    }

    /** 这条消息能否被引用：类型可引用，且已发送成功拿到了 messageUid */
    public static boolean canQuote(Message message) {
        if (message == null || message.content == null || message.messageUid == 0) {
            return false;
        }
        if (message.direction == MessageDirection.Send
                && (message.status == MessageStatus.Sending || message.status == MessageStatus.Send_Failure)) {
            return false;
        }
        return isQuotableType(contentTypeOf(message.content));
    }

    /** 从一条消息生成引用快照；不能引用时返回 null */
    public static QuoteInfo from(Message message, String userDisplayName) {
        if (!canQuote(message)) {
            return null;
        }
        return new QuoteInfo(message.messageUid, message.sender,
                TextUtils.isEmpty(userDisplayName) ? message.sender : userDisplayName,
                digestOf(message.content), contentTypeOf(message.content));
    }

    private static int contentTypeOf(MessageContent content) {
        if (content instanceof TextMessageContent) return MessageContentType.ContentType_Text;
        if (content instanceof SoundMessageContent) return MessageContentType.ContentType_Voice;
        if (content instanceof ImageMessageContent) return MessageContentType.ContentType_Image;
        if (content instanceof LocationMessageContent) return MessageContentType.ContentType_Location;
        if (content instanceof FileMessageContent) return MessageContentType.ContentType_File;
        if (content instanceof VideoMessageContent) return MessageContentType.ContentType_Video;
        if (content instanceof StickerMessageContent) return MessageContentType.ContentType_Sticker;
        if (content instanceof ImageTextMessageContent) return MessageContentType.ContentType_ImageText;
        return MessageContentType.ContentType_Unknown;
    }

    /** 原消息内容 → 引用摘要，规则与 Web 端 quoteDigest 一致 */
    public static String digestOf(MessageContent content) {
        if (content instanceof TextMessageContent) {
            return textDigest(((TextMessageContent) content).getContent());
        } else if (content instanceof SoundMessageContent) {
            int d = ((SoundMessageContent) content).getDuration();
            return d > 0 ? "[语音] " + d + "\"" : "[语音]";
        } else if (content instanceof ImageMessageContent) {
            return "[图片]";
        } else if (content instanceof LocationMessageContent) {
            String title = ((LocationMessageContent) content).getTitle();
            return TextUtils.isEmpty(title) ? "[位置]" : truncate("[位置] " + title);
        } else if (content instanceof FileMessageContent) {
            String name = ((FileMessageContent) content).getName();
            if (name != null && name.startsWith(FILE_NAME_PREFIX)) {
                name = name.substring(FILE_NAME_PREFIX.length());
            }
            return TextUtils.isEmpty(name) ? "[文件]" : truncate("[文件] " + name);
        } else if (content instanceof VideoMessageContent) {
            return "[视频]";
        } else if (content instanceof StickerMessageContent) {
            return "[动态表情]";
        } else if (content instanceof ImageTextMessageContent) {
            String title = ((ImageTextMessageContent) content).getTitle();
            return TextUtils.isEmpty(title) ? "[链接]" : truncate("[链接] " + title);
        }
        return "[消息]";
    }

    /** 文本摘要：空白折叠成一个空格，按码点截断到 {@link #DIGEST_MAX}，不切坏 emoji */
    public static String textDigest(String text) {
        if (text == null) {
            return "";
        }
        return truncate(text.replaceAll("\\s+", " ").trim());
    }

    static String truncate(String text) {
        if (text.codePointCount(0, text.length()) <= DIGEST_MAX) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, DIGEST_MAX)) + "…";
    }

    /** 写入 payload.content 的字符串 */
    public String encode() {
        JSONObject quote = new JSONObject();
        quote.put("u", String.valueOf(messageUid));
        quote.put("i", userId);
        quote.put("n", userDisplayName);
        quote.put("d", digest);
        quote.put("t", contentType);
        JSONObject root = new JSONObject();
        root.put("quote", quote);
        return root.toJSONString();
    }

    /** payload.content → QuoteInfo；不是引用格式（空、非 JSON、缺字段）返回 null */
    public static QuoteInfo parse(String content) {
        if (content == null || !content.contains("\"quote\"")) {
            return null;
        }
        try {
            JSONObject quote = JSONObject.parseObject(content).getJSONObject("quote");
            if (quote == null) {
                return null;
            }
            // 其他端可能写成数字，按字符串读再转
            String u = quote.getString("u");
            if (u == null || u.isEmpty()) {
                return null;
            }
            QuoteInfo info = new QuoteInfo();
            info.messageUid = Long.parseLong(u.trim());
            info.userId = stringOrEmpty(quote.getString("i"));
            info.userDisplayName = stringOrEmpty(quote.getString("n"));
            info.digest = stringOrEmpty(quote.getString("d"));
            Integer t = quote.getInteger("t");
            info.contentType = t != null ? t : MessageContentType.ContentType_Text;
            return info;
        } catch (Exception e) {
            return null;
        }
    }

    private static String stringOrEmpty(String s) {
        return s == null ? "" : s;
    }

    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeLong(messageUid);
        dest.writeString(userId);
        dest.writeString(userDisplayName);
        dest.writeString(digest);
        dest.writeInt(contentType);
    }

    protected QuoteInfo(Parcel in) {
        messageUid = in.readLong();
        userId = in.readString();
        userDisplayName = in.readString();
        digest = in.readString();
        contentType = in.readInt();
    }

    public static final Creator<QuoteInfo> CREATOR = new Creator<QuoteInfo>() {
        @Override
        public QuoteInfo createFromParcel(Parcel source) {
            return new QuoteInfo(source);
        }

        @Override
        public QuoteInfo[] newArray(int size) {
            return new QuoteInfo[size];
        }
    };
}
