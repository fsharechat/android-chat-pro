package cn.wildfire.chat.kit.ember;

import android.app.Activity;
import android.app.Application;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Window;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 给所有普通 Activity 统一装上 Ember 顶部暖光：窗口背景换成 {@link EmberGlowDrawable}，
 * 状态栏透明，让暖光从屏幕最顶端开始。全屏 / 半透明窗口（媒体预览、闪屏、通话）不处理。
 * 顶栏本身在 toolbar.xml / main_activity.xml 里设为透明，页面根布局不再自带底色。
 */
public final class EmberChrome implements Application.ActivityLifecycleCallbacks {

    public static void install(Application application) {
        application.registerActivityLifecycleCallbacks(new EmberChrome());
    }

    private EmberChrome() {
    }

    @Override
    public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
        if (isTranslucentOrFullscreen(activity)) {
            return;
        }
        Window window = activity.getWindow();
        window.setBackgroundDrawable(new EmberGlowDrawable(activity));
        window.setStatusBarColor(Color.TRANSPARENT);
    }

    private static boolean isTranslucentOrFullscreen(Activity activity) {
        TypedArray a = activity.obtainStyledAttributes(new int[]{
                android.R.attr.windowIsTranslucent,
                android.R.attr.windowFullscreen,
                android.R.attr.windowIsFloating,
        });
        try {
            return a.getBoolean(0, false) || a.getBoolean(1, false) || a.getBoolean(2, false);
        } finally {
            a.recycle();
        }
    }

    @Override public void onActivityStarted(@NonNull Activity activity) { }
    @Override public void onActivityResumed(@NonNull Activity activity) { }
    @Override public void onActivityPaused(@NonNull Activity activity) { }
    @Override public void onActivityStopped(@NonNull Activity activity) { }
    @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) { }
    @Override public void onActivityDestroyed(@NonNull Activity activity) { }
}
