package cn.wildfire.chat.kit.setting.changelog;

import android.view.View;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.List;

import cn.wildfire.chat.kit.WfcBaseActivity;
import cn.wildfirechat.chat.R;

public class ChangeLogActivity extends WfcBaseActivity {
    @Override
    protected int contentLayout() {
        return R.layout.activity_change_log;
    }

    @Override
    protected void afterViews() {
        List<VersionLog> logs = ChangeLogRepository.load(this);
        if (logs.isEmpty()) findViewById(R.id.about_empty).setVisibility(View.VISIBLE);
        RecyclerView list = findViewById(R.id.history_list);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(new ChangeLogAdapter(logs));
    }
}
