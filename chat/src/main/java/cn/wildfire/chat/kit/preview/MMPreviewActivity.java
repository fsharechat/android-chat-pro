package cn.wildfire.chat.kit.preview;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.util.SparseArray;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import androidx.annotation.NonNull;
import androidx.viewpager.widget.PagerAdapter;
import androidx.viewpager.widget.ViewPager;

import com.github.chrisbanes.photoview.PhotoView;

import java.io.File;
import java.util.List;
import java.util.Locale;

import cn.wildfire.chat.app.Config;
import cn.wildfire.chat.kit.GlideApp;
import cn.wildfire.chat.kit.conversation.message.model.UiMessage;
import cn.wildfire.chat.kit.utils.DownloadManager;
import cn.wildfire.chat.kit.widget.SwipeDismissLayout;
import cn.wildfire.chat.kit.widget.ViewPagerFixed;
import cn.wildfirechat.chat.R;
import cn.wildfirechat.message.ImageMessageContent;
import cn.wildfirechat.message.VideoMessageContent;
import cn.wildfirechat.message.core.MessageContentType;
import okhttp3.Call;

/**
 * @author imndx
 */
public class MMPreviewActivity extends Activity {
    private SparseArray<View> views;
    private View currentVideoView;
    private View rootLayout;

    private static int currentPosition = -1;
    private static List<UiMessage> messages;
    private boolean pendingPreviewInitialMedia;

    private static final int PROGRESS_UPDATE_INTERVAL = 200;
    private final Handler handler = new Handler(Looper.getMainLooper());
    /**
     * 点击视频进入时自动播放，只对最初打开的那一项生效，左右滑到的其他视频仍需点击播放
     */
    private boolean pendingAutoPlay = true;
    private boolean resumed;
    private boolean seeking;
    private boolean playCompleted;
    /**
     * 退到后台时的播放位置，-1 表示没有需要恢复的
     */
    private int pausedPosition = -1;
    private Call downloadCall;
    /**
     * 每次开始或取消加载时递增，用来丢弃过期的下载回调
     */
    private int loadSeq;

    private final Runnable progressUpdater = new Runnable() {
        @Override
        public void run() {
            if (currentVideoView == null) {
                return;
            }
            VideoView videoView = currentVideoView.findViewById(R.id.videoView);
            if (!seeking && videoView.isPlaying()) {
                showPlayProgress(currentVideoView, videoView.getCurrentPosition());
            }
            handler.postDelayed(this, PROGRESS_UPDATE_INTERVAL);
        }
    };

    private final PagerAdapter pagerAdapter = new PagerAdapter() {

        @NonNull
        @Override
        public Object instantiateItem(@NonNull ViewGroup container, int position) {
            View view;
            UiMessage message = messages.get(position);
            if (message.message.content.getType() == MessageContentType.ContentType_Image) {
                view = LayoutInflater.from(MMPreviewActivity.this).inflate(R.layout.preview_photo, null);
            } else {
                view = LayoutInflater.from(MMPreviewActivity.this).inflate(R.layout.preview_video, null);
            }

            container.addView(view);
            views.put(position % 3, view);
            if (pendingPreviewInitialMedia) {
                preview(view, message, position);
            }
            return view;
        }

        @Override
        public void destroyItem(ViewGroup container, int position, @NonNull Object object) {
            // do nothing ?
            container.removeView((View) object);
        }

        @Override
        public int getCount() {
            return messages == null ? 0 : messages.size();
        }

        @Override
        public boolean isViewFromObject(@NonNull View view, @NonNull Object object) {
            return view == object;
        }
    };

    final ViewPager.OnPageChangeListener pageChangeListener = new ViewPager.OnPageChangeListener() {
        @Override
        public void onPageScrolled(int position, float positionOffset, int positionOffsetPixels) {
            // TODO 可以在此控制透明度
        }

        @Override
        public void onPageSelected(int position) {
            stopCurrentVideo();
            View view = views.get(position % 3);
            if (view == null) {
                // pending layout
                return;
            }
            UiMessage message = messages.get(position);
            preview(view, message, position);
        }

        @Override
        public void onPageScrollStateChanged(int state) {

        }
    };

    private void preview(View view, UiMessage message, int position) {
        setupSwipeDismiss(view);
        if (message.message.content.getType() == MessageContentType.ContentType_Image) {
            previewImage(view, message);
        } else {
            previewVideo(view, message);
        }
        if (pendingAutoPlay && position == currentPosition) {
            pendingAutoPlay = false;
            if (message.message.content.getType() == MessageContentType.ContentType_Video) {
                loadAndPlayVideo(view, message);
            }
        }
    }

    private void setupSwipeDismiss(View view) {
        if (!(view instanceof SwipeDismissLayout)) {
            return;
        }
        SwipeDismissLayout swipeDismissLayout = (SwipeDismissLayout) view;
        swipeDismissLayout.reset();
        setBackgroundAlpha(255);
        PhotoView photoView = view.findViewById(R.id.photoView);
        swipeDismissLayout.setCallback(new SwipeDismissLayout.Callback() {
            @Override
            public boolean canSwipeDismiss() {
                // 图片放大时交给 PhotoView 平移，不触发下滑关闭
                return photoView.getVisibility() != View.VISIBLE || photoView.getScale() <= 1.05f;
            }

            @Override
            public void onSwipeProgress(float progress) {
                setBackgroundAlpha((int) (255 * (1 - progress * 0.9f)));
            }

            @Override
            public void onDismiss() {
                finish();
                overridePendingTransition(0, 0);
            }

            @Override
            public void onSwipeCancel() {
                setBackgroundAlpha(255);
            }
        });
    }

    private void setBackgroundAlpha(int alpha) {
        if (rootLayout != null) {
            rootLayout.setBackgroundColor(Color.argb(alpha, 0, 0, 0));
        }
    }

    /**
     * 停止当前视频的播放或下载，恢复为封面 + 播放按钮
     */
    private void stopCurrentVideo() {
        cancelDownload();
        handler.removeCallbacks(progressUpdater);
        pausedPosition = -1;
        seeking = false;
        playCompleted = false;
        if (currentVideoView != null) {
            resetVideoView(currentVideoView);
            currentVideoView = null;
        }
    }

    private void cancelDownload() {
        loadSeq++;
        if (downloadCall != null) {
            downloadCall.cancel();
            downloadCall = null;
        }
    }

    private void resetVideoView(View view) {
        VideoView videoView = view.findViewById(R.id.videoView);
        videoView.stopPlayback();
        videoView.setVisibility(View.INVISIBLE);
        view.findViewById(R.id.photoView).setVisibility(View.VISIBLE);
        view.findViewById(R.id.loadingLayout).setVisibility(View.GONE);
        view.findViewById(R.id.videoControls).setVisibility(View.GONE);
        view.findViewById(R.id.btnVideo).setVisibility(View.VISIBLE);
    }

    private void previewVideo(View view, UiMessage message) {
        VideoMessageContent content = (VideoMessageContent) message.message.content;
        PhotoView photoView = view.findViewById(R.id.photoView);
        photoView.setImageBitmap(content.getThumbnail());
        resetVideoView(view);

        view.findViewById(R.id.btnVideo).setOnClickListener(v -> {
            if (currentVideoView == view) {
                // 已加载，处于暂停或播放完毕
                resumeVideo(view);
            } else {
                loadAndPlayVideo(view, message);
            }
        });
    }

    private void loadAndPlayVideo(View view, UiMessage message) {
        stopCurrentVideo();

        VideoMessageContent content = (VideoMessageContent) message.message.content;
        if (!TextUtils.isEmpty(content.localPath)
                && (TextUtils.isEmpty(content.remoteUrl) || new File(content.localPath).exists())) {
            playVideo(view, content.localPath, null);
            return;
        }
        File videoFile = new File(Config.VIDEO_SAVE_DIR, message.message.messageUid + ".mp4");
        if (videoFile.exists()) {
            playVideo(view, videoFile.getAbsolutePath(), videoFile);
            return;
        }
        if (TextUtils.isEmpty(content.remoteUrl)) {
            Toast.makeText(this, "视频加载失败", Toast.LENGTH_SHORT).show();
            return;
        }
        downloadVideo(view, content.remoteUrl, videoFile);
    }

    private void downloadVideo(View view, String url, File videoFile) {
        currentVideoView = view;
        view.findViewById(R.id.btnVideo).setVisibility(View.GONE);
        view.findViewById(R.id.loadingLayout).setVisibility(View.VISIBLE);
        showLoadingProgress(view, 0);

        final int seq = ++loadSeq;
        // 先下载到临时文件，完成后再改名，避免中途退出后把不完整的文件当成已下载
        String tmpName = videoFile.getName() + "." + System.currentTimeMillis() + ".tmp";
        downloadCall = DownloadManager.get().download(url, videoFile.getParent(), tmpName, new DownloadManager.OnDownloadListener() {
            private int lastProgress = 0;

            @Override
            public void onSuccess(File file) {
                if (!file.renameTo(videoFile)) {
                    file.delete();
                    onFail();
                    return;
                }
                handler.post(() -> {
                    if (seq != loadSeq) {
                        return;
                    }
                    if (resumed) {
                        playVideo(view, videoFile.getAbsolutePath(), videoFile);
                    } else {
                        // 下载完成时已退到后台，不自动出声，回来后点击播放
                        stopCurrentVideo();
                    }
                });
            }

            @Override
            public void onProgress(int progress) {
                // 服务端没有返回文件大小时 progress 为负数
                if (progress <= lastProgress) {
                    return;
                }
                lastProgress = progress;
                handler.post(() -> {
                    if (seq == loadSeq) {
                        showLoadingProgress(view, progress);
                    }
                });
            }

            @Override
            public void onFail() {
                handler.post(() -> {
                    if (seq == loadSeq) {
                        stopCurrentVideo();
                        Toast.makeText(MMPreviewActivity.this, "视频加载失败", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void showLoadingProgress(View view, int progress) {
        ProgressBar progressBar = view.findViewById(R.id.loading);
        progressBar.setProgress(progress);
        TextView textView = view.findViewById(R.id.loadingTextView);
        textView.setText(progress + "%");
    }

    /**
     * @param cacheFile 播放的是下载缓存时传入，播放失败会删除它以便重新下载
     */
    private void playVideo(View view, String videoUrl, File cacheFile) {
        downloadCall = null;
        currentVideoView = view;
        playCompleted = false;

        view.findViewById(R.id.photoView).setVisibility(View.GONE);
        view.findViewById(R.id.loadingLayout).setVisibility(View.GONE);

        VideoView videoView = view.findViewById(R.id.videoView);
        View controls = view.findViewById(R.id.videoControls);
        SeekBar seekBar = view.findViewById(R.id.videoSeekBar);
        seekBar.setMax(0);
        showPlayProgress(view, 0);

        videoView.setVisibility(View.VISIBLE);
        videoView.setOnPreparedListener(mp -> {
            // 从后台返回时 VideoView 会重新 prepare，这里只更新时长，不改变播放状态
            seekBar.setMax(Math.max(0, mp.getDuration()));
            showPlayProgress(view, Math.max(0, pausedPosition));
            pausedPosition = -1;
            controls.setVisibility(View.VISIBLE);
        });
        videoView.setOnErrorListener((mp, what, extra) -> {
            Toast.makeText(MMPreviewActivity.this, "视频播放失败", Toast.LENGTH_SHORT).show();
            stopCurrentVideo();
            if (cacheFile != null) {
                cacheFile.delete();
            }
            return true;
        });
        videoView.setOnCompletionListener(mp -> {
            playCompleted = true;
            if (!seeking) {
                showPlayProgress(view, seekBar.getMax());
            }
            controls.setVisibility(View.VISIBLE);
            showPlaying(view, false);
        });
        // 点击画面显示 / 隐藏控制条
        videoView.setOnClickListener(v ->
                controls.setVisibility(controls.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        view.findViewById(R.id.playPauseButton).setOnClickListener(v -> {
            if (videoView.isPlaying()) {
                videoView.pause();
                showPlaying(view, false);
            } else {
                resumeVideo(view);
            }
        });
        setupSeekBar(view, videoView, seekBar);

        videoView.setVideoPath(videoUrl);
        resumeVideo(view);
    }

    private void resumeVideo(View view) {
        VideoView videoView = view.findViewById(R.id.videoView);
        playCompleted = false;
        videoView.start();
        showPlaying(view, true);
    }

    private void showPlaying(View view, boolean playing) {
        ImageView playPauseButton = view.findViewById(R.id.playPauseButton);
        playPauseButton.setImageResource(playing ? R.drawable.ic_video_pause : R.drawable.ic_video_play);
        view.findViewById(R.id.btnVideo).setVisibility(playing ? View.GONE : View.VISIBLE);
        handler.removeCallbacks(progressUpdater);
        if (playing) {
            handler.post(progressUpdater);
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private void setupSeekBar(View view, VideoView videoView, SeekBar seekBar) {
        // 拖动进度条时不触发左右翻页和下滑关闭
        seekBar.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
            }
            return false;
        });
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    showPlayTime(view, progress, seekBar.getMax());
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                seeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                seeking = false;
                playCompleted = false;
                videoView.seekTo(seekBar.getProgress());
            }
        });
    }

    private void showPlayProgress(View view, int position) {
        SeekBar seekBar = view.findViewById(R.id.videoSeekBar);
        seekBar.setProgress(position);
        showPlayTime(view, position, seekBar.getMax());
    }

    private void showPlayTime(View view, int position, int duration) {
        // 总时长四舍五入，与聊天列表里显示的时长一致
        int total = Math.round(duration / 1000f);
        int current = position >= duration ? total : Math.min(position / 1000, total);
        TextView textView = view.findViewById(R.id.videoTimeTextView);
        textView.setText(formatTime(current) + " / " + formatTime(total));
    }

    private static String formatTime(int seconds) {
        return String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60);
    }

    private void previewImage(View view, UiMessage message) {
        ImageMessageContent content = (ImageMessageContent) message.message.content;
        String path = TextUtils.isEmpty(content.localPath) ? content.remoteUrl : content.localPath;
        PhotoView photoView = view.findViewById(R.id.photoView);
        GlideApp.with(MMPreviewActivity.this).load(path)
                .placeholder(new BitmapDrawable(getResources(), content.getThumbnail()))
                .into(photoView);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_mm_preview);
        rootLayout = findViewById(R.id.rootLayout);
        views = new SparseArray<>(3);
        final ViewPagerFixed viewPager = findViewById(R.id.viewPager);
        viewPager.setAdapter(pagerAdapter);
        viewPager.setOffscreenPageLimit(1);
        viewPager.addOnPageChangeListener(pageChangeListener);
        if (currentPosition == 0) {
            viewPager.post(() -> pageChangeListener.onPageSelected(0));
        } else {
            viewPager.setCurrentItem(currentPosition);
            pendingPreviewInitialMedia = true;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (currentVideoView != null && pausedPosition >= 0) {
            // 退到后台时 Surface 已销毁，重新 prepare 后回到原来的位置并保持暂停
            VideoView videoView = currentVideoView.findViewById(R.id.videoView);
            videoView.seekTo(pausedPosition);
            showPlayProgress(currentVideoView, pausedPosition);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        // 仍在下载时不处理，下载可以在后台继续
        if (currentVideoView != null && downloadCall == null) {
            VideoView videoView = currentVideoView.findViewById(R.id.videoView);
            pausedPosition = playCompleted ? 0 : videoView.getCurrentPosition();
            videoView.pause();
            showPlaying(currentVideoView, false);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopCurrentVideo();
        handler.removeCallbacksAndMessages(null);
        messages = null;
    }

    public static void startActivity(Context context, List<UiMessage> messages, int current) {
        if (messages == null || messages.isEmpty()) {
            Log.w(MMPreviewActivity.class.getSimpleName(), "message is null or empty");
            return;
        }
        MMPreviewActivity.messages = messages;
        MMPreviewActivity.currentPosition = current;
        Intent intent = new Intent(context, MMPreviewActivity.class);
        context.startActivity(intent);
    }
}
