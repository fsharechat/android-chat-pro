package cn.wildfire.chat.kit.setting;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import cn.wildfire.chat.app.Config;
import cn.wildfire.chat.kit.ChatManagerHolder;
import cn.wildfirechat.remote.ChatManager;
import cn.wildfirechat.remote.OnConnectionStatusChangeListener;
import cn.wildfire.chat.kit.WfcBaseActivity;
import cn.wildfire.chat.kit.WfcWebViewActivity;
import cn.wildfire.chat.kit.net.ServerNode;
import cn.wildfire.chat.kit.net.ServerNodeManager;
import cn.wildfire.chat.kit.setting.changelog.ChangeLogActivity;
import cn.wildfire.chat.kit.setting.changelog.ChangeLogRepository;
import cn.wildfire.chat.kit.setting.changelog.VersionLog;
import cn.wildfirechat.chat.BuildConfig;
import cn.wildfirechat.chat.R;

public class AboutActivity extends WfcBaseActivity {
    private static final String SITE = "https://fsharechat.cn/";

    @Override
    protected int contentLayout() {
        return R.layout.activity_about;
    }

    /** 卡片里的行按压高亮是矩形，按卡片圆角裁切，首尾两行按下时不画出卡片圆角 */
    private static void clipCardsToOutline(ViewGroup content) {
        for (int i = 0; i < content.getChildCount(); i++) {
            View child = content.getChildAt(i);
            if ("about_card".equals(child.getTag())) {
                child.setClipToOutline(true);
            }
        }
    }

    @Override
    protected void afterViews() {
        TextView version = findViewById(R.id.about_version);
        clipCardsToOutline((ViewGroup) version.getParent());
        version.setText("v" + BuildConfig.VERSION_NAME);
        version.setOnLongClickListener(v -> copy(R.string.about_version,
                BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")"));
        TextView build = findViewById(R.id.about_build);
        build.setText(getString(R.string.about_build, BuildConfig.VERSION_CODE));

        for (VersionLog log : ChangeLogRepository.load(this)) {
            if (log.code == BuildConfig.VERSION_CODE) {
                LinearLayout summary = findViewById(R.id.about_summary);
                TextView title = findViewById(R.id.about_latest);
                title.setText(getString(R.string.about_latest) + "   v" + log.name);
                log.addChanges(summary);
                summary.setVisibility(View.VISIBLE);
                break;
            }
        }
        findViewById(R.id.about_history).setOnClickListener(v ->
                startActivity(new Intent(this, ChangeLogActivity.class)));
        link(R.id.about_website, SITE);
        link(R.id.about_intro, SITE + "docs/introduction/");
        setupConnections();
    }

    private void link(int id, String url) {
        TextView row = findViewById(id);
        row.setOnClickListener(v -> WfcWebViewActivity.loadUrl(this, row.getText().toString(), url));
    }

    private TextView imHeader;
    private ChatManager manager;
    private final OnConnectionStatusChangeListener connectionListener = status -> updateImHeader();

    @Override
    protected void onStart() {
        super.onStart();
        manager = ChatManagerHolder.gChatManager;
        if (manager != null) manager.addConnectionChangeListener(connectionListener);
        updateImHeader();
    }

    @Override
    protected void onStop() {
        if (manager != null) manager.removeConnectionChangeListener(connectionListener);
        super.onStop();
    }

    private void updateImHeader() {
        if (imHeader == null) return;
        if (imHeader.isSelected()) {
            imHeader.setText(R.string.about_im);
            return;
        }
        String host = manager == null ? null : manager.getConnectedHost();
        ServerNode node = ServerNodeManager.nodeOf(host);
        String label = node == null ? host : node.name;
        if (label == null || label.isEmpty()) label = getString(R.string.server_status_unconnected);
        imHeader.setText(getString(R.string.about_im_summary, label));
    }

    private void setupConnections() {
        LinearLayout details = findViewById(R.id.about_details);
        expandable(findViewById(R.id.about_servers), details, true);
        LinearLayout im = addServiceGroup(details, R.string.about_im);
        String pinned = ServerNodeManager.pinnedHost(this);
        for (ServerNode node : Config.IM_SERVER_NODES) {
            String name = node.name;
            if (node.host.equals(pinned)) {
                name = getString(R.string.about_pinned, name);
            }
            address(im, name, node.host + ":" + Config.IM_SERVER_PORT);
        }
        address(details, getString(R.string.about_api), Config.APP_SERVER_HOST + ":" + Config.APP_SERVER_PORT);
        LinearLayout turn = addServiceGroup(details, R.string.about_turn);
        address(turn, getString(R.string.about_node, 1), Config.ICE_ADDRESS);
        address(turn, getString(R.string.about_node, 2), Config.ICE_SH_ADDRESS);
        View pkg = address(details, getString(R.string.about_package), getPackageName());
        pkg.setOnClickListener(v -> copy(R.string.about_package, getPackageName()));
        pkg.setOnLongClickListener(v -> copy(R.string.about_package, getPackageName()));
    }

    private LinearLayout addServiceGroup(LinearLayout parent, int title) {
        TextView header = (TextView) getLayoutInflater().inflate(R.layout.item_about_service, parent, false);
        header.setText(title);
        parent.addView(header);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        parent.addView(content);
        if (title == R.string.about_im) imHeader = header;
        expandable(header, content, false);
        return content;
    }

    private void expandable(TextView header, View content, boolean initiallyOpen) {
        setExpanded(header, content, initiallyOpen);
        header.setOnClickListener(v -> setExpanded(header, content, !header.isSelected()));
    }

    private void setExpanded(TextView header, View content, boolean open) {
        header.setSelected(open);
        content.setVisibility(open ? View.VISIBLE : View.GONE);
        header.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0,
                open ? R.drawable.ic_about_up : R.drawable.ic_about_down, 0);
        if (header == imHeader) updateImHeader();
    }

    private View address(LinearLayout group, String name, String value) {
        View row = getLayoutInflater().inflate(R.layout.item_about_connection, group, false);
        ((TextView) row.findViewById(R.id.service_name)).setText(name);
        ((TextView) row.findViewById(R.id.service_value)).setText(value);
        row.setOnClickListener(v -> copy(R.string.about_address, value));
        group.addView(row);
        return row;
    }

    private boolean copy(int label, String value) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(label), value));
        Toast.makeText(this, getString(R.string.about_copy, getString(label)), Toast.LENGTH_SHORT).show();
        return true;
    }
}
