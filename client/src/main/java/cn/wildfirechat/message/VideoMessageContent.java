package cn.wildfirechat.message;

import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.media.ThumbnailUtils;
import android.os.Parcel;
import android.provider.MediaStore;

import org.json.JSONException;
import org.json.JSONObject;

import cn.wildfirechat.proto.util.BitmapUtils;
import cn.wildfirechat.message.core.ContentTag;
import cn.wildfirechat.message.core.MessageContentType;
import cn.wildfirechat.message.core.MessagePayload;
import cn.wildfirechat.message.core.PersistFlag;

/**
 * Created by heavyrain lee on 2017/12/6.
 */

@ContentTag(type = MessageContentType.ContentType_Video, flag = PersistFlag.Persist_And_Count)
public class VideoMessageContent extends MediaMessageContent {
    private Bitmap thumbnail;
    /**
     * 视频时长（秒），放在 payload.content 的 JSON 里：{"duration": 秒}，与 iOS / Web / PC 一致。
     * 旧版本发出的视频没有这个字段，为 0，界面上不显示时长
     */
    private int duration;

    // 所有消息都需要一个默认构造函数
    public VideoMessageContent() {
    }

    public VideoMessageContent(String videoPath) {
        this.localPath = videoPath;

        // MINI_KIND（最长边 512）再等比缩到 VIDEO_THUMBNAIL_EDGE：原先取 96×96 的 MICRO_KIND 再裁切放大到
        // 320×240，字节多、画面糊，竖屏视频还会被裁成横屏
        Bitmap frame = ThumbnailUtils.createVideoThumbnail(videoPath, MediaStore.Video.Thumbnails.MINI_KIND);
        if (frame != null) {
            this.thumbnail = BitmapUtils.scaleToMaxEdge(frame, BitmapUtils.VIDEO_THUMBNAIL_EDGE);
            if (this.thumbnail != frame) {
                frame.recycle();
            }
        }
        this.duration = readDurationSeconds(videoPath);
        this.mediaType = MessageContentMediaType.VIDEO;
    }

    private static int readDurationSeconds(String videoPath) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(videoPath);
            String millis = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return millis == null ? 0 : Math.round(Long.parseLong(millis) / 1000f);
        } catch (RuntimeException e) {
            return 0;
        } finally {
            try {
                retriever.release();
            } catch (Exception ignored) {
            }
        }
    }

    public int getDuration() {
        return duration;
    }

    public void setDuration(int duration) {
        this.duration = duration;
    }

    public Bitmap getThumbnail() {
        return thumbnail;
    }

    public void setThumbnail(Bitmap thumbnail) {
        this.thumbnail = thumbnail;
    }


    @Override
    public MessagePayload encode() {
        MessagePayload payload = super.encode();
        payload.searchableContent = "[视频]";
        payload.binaryContent = BitmapUtils.encodeThumbnail(thumbnail, BitmapUtils.VIDEO_THUMBNAIL_EDGE);
        try {
            JSONObject json = new JSONObject();
            json.put("duration", duration);
            payload.content = json.toString();
        } catch (JSONException ignored) {
        }
        return payload;
    }


    @Override
    public void decode(MessagePayload payload) {
        super.decode(payload);
        if (payload.binaryContent != null) {
            thumbnail = BitmapUtils.decodeBoundedBitmap(payload.binaryContent, BitmapUtils.MAX_THUMBNAIL_EDGE);
        }
        duration = 0;
        if (payload.content != null && !payload.content.isEmpty()) {
            try {
                duration = new JSONObject(payload.content).optInt("duration", 0);
            } catch (JSONException ignored) {
            }
        }
    }

    @Override
    public String digest(Message message) {
        return "[视频]";
    }


    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        // 缩略图以压缩后的字节传递，直接写 Bitmap 会因为像素数据超出 binder 缓冲而失败
        dest.writeByteArray(BitmapUtils.compressToJpeg(this.thumbnail, 75));
        dest.writeString(this.localPath);
        dest.writeString(this.remoteUrl);
        dest.writeInt(this.mediaType == null ? -1 : this.mediaType.ordinal());
        dest.writeInt(this.mentionedType);
        dest.writeStringList(this.mentionedTargets);
        dest.writeInt(this.duration);
    }

    protected VideoMessageContent(Parcel in) {
        this.thumbnail = BitmapUtils.decodeBoundedBitmap(in.createByteArray(), BitmapUtils.MAX_THUMBNAIL_EDGE);
        this.localPath = in.readString();
        this.remoteUrl = in.readString();
        int tmpMediaType = in.readInt();
        this.mediaType = tmpMediaType == -1 ? null : MessageContentMediaType.values()[tmpMediaType];
        this.mentionedType = in.readInt();
        this.mentionedTargets = in.createStringArrayList();
        this.duration = in.readInt();
    }

    public static final Creator<VideoMessageContent> CREATOR = new Creator<VideoMessageContent>() {
        @Override
        public VideoMessageContent createFromParcel(Parcel source) {
            return new VideoMessageContent(source);
        }

        @Override
        public VideoMessageContent[] newArray(int size) {
            return new VideoMessageContent[size];
        }
    };
}
