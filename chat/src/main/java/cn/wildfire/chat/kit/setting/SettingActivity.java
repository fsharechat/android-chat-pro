package cn.wildfire.chat.kit.setting;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import com.kyleduo.switchbutton.SwitchButton;

import butterknife.Bind;
import butterknife.OnClick;
import cn.wildfire.chat.kit.ChatManagerHolder;
import cn.wildfire.chat.kit.WfcBaseActivity;
import cn.wildfire.chat.kit.conversation.transcript.TranscriptEngine;
import cn.wildfire.chat.kit.conversation.transcript.TranscriptManager;
import cn.wildfire.chat.app.main.SplashActivity;
import cn.wildfire.chat.kit.widget.dialog.FshareDialog;
import cn.wildfirechat.chat.R;

public class SettingActivity extends WfcBaseActivity {

    @Bind(R.id.autoTranscribeSwitchButton)
    SwitchButton autoTranscribeSwitchButton;

    @Override
    protected void afterViews() {
        super.afterViews();
        TranscriptEngine engine = TranscriptManager.get().engine();
        autoTranscribeSwitchButton.setCheckedImmediatelyNoEvent(engine.isAutoTranscribe());
        autoTranscribeSwitchButton.setOnCheckedChangeListener((buttonView, isChecked) -> engine.setAutoTranscribe(isChecked));
    }

    @Override
    protected int contentLayout() {
        return R.layout.setting_activity;
    }

    @OnClick(R.id.exitOptionItemView)
    void exit() {
        FshareDialog confirmation = new FshareDialog.Builder(this)
                .title(getString(R.string.logout_title))
                .content(getString(R.string.logout_message))
                .secondary(getString(android.R.string.cancel), null)
                .primary(getString(R.string.logout_confirm), dialog -> logout())
                .cancelable(true)
                .show();
        confirmation.findViewById(R.id.primaryButton).setBackgroundResource(R.drawable.bg_logout);
    }

    private void logout() {
        ChatManagerHolder.gChatManager.disconnect(true);
        SharedPreferences sp = getSharedPreferences("config", Context.MODE_PRIVATE);
        sp.edit().clear().apply();

        Intent intent = new Intent(this, SplashActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
        finish();
    }

    @OnClick(R.id.newMsgNotifyOptionItemView)
    void notifySetting() {

    }

    @OnClick(R.id.aboutOptionItemView)
    void about() {
        Intent intent = new Intent(this, AboutActivity.class);
        startActivity(intent);
    }

    @OnClick(R.id.themeSettingOptionItemView)
    void themeSetting() {
        Intent intent = new Intent(this, ThemeSettingActivity.class);
        startActivity(intent);
    }
}
