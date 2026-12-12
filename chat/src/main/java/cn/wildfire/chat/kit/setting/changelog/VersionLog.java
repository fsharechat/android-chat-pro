package cn.wildfire.chat.kit.setting.changelog;

import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import cn.wildfirechat.chat.R;

public final class VersionLog {
    public final int code;
    public final String name;
    final String date;
    private final List<Change> changes = new ArrayList<>();

    VersionLog(JSONObject json) throws JSONException {
        code = json.getInt("versionCode");
        name = json.getString("versionName");
        date = json.getString("date");
        JSONArray items = json.getJSONArray("changes");
        for (int i = 0; i < items.length(); i++) {
            changes.add(new Change(items.getJSONObject(i)));
        }
        if (changes.isEmpty()) throw new JSONException("Empty changes");
    }

    public void addChanges(LinearLayout parent) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        for (Change change : changes) {
            View row = inflater.inflate(R.layout.item_version_change, parent, false);
            TextView label = row.findViewById(R.id.change_label);
            label.setText(change.label);
            label.setTextColor(ContextCompat.getColor(parent.getContext(), change.color));
            ((TextView) row.findViewById(R.id.change_content)).setText(change.content);
            parent.addView(row);
        }
    }

    private static final class Change {
        final int label;
        final int color;
        final String content;

        Change(JSONObject item) throws JSONException {
            content = item.getString("content").trim();
            if (content.isEmpty()) throw new JSONException("Empty content");
            switch (item.getString("type")) {
                case "add":
                    label = R.string.about_add;
                    color = R.color.cobalt;
                    break;
                case "improve":
                    label = R.string.about_improve;
                    color = R.color.about_improve;
                    break;
                case "fix":
                    label = R.string.about_fix;
                    color = R.color.about_fix;
                    break;
                default:
                    throw new JSONException("Unknown change type");
            }
        }
    }
}
