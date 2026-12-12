package cn.wildfire.chat.kit.setting.changelog;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ChangeLogRepository {
    private ChangeLogRepository() {}

    public static List<VersionLog> load(Context context) {
        List<VersionLog> logs = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                context.getAssets().open("changelog.json"), "UTF-8"))) {
            StringBuilder text = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) text.append(line).append('\n');
            JSONArray array = new JSONArray(text.toString());
            for (int i = 0; i < array.length(); i++) {
                try {
                    logs.add(new VersionLog(array.getJSONObject(i)));
                } catch (JSONException invalid) {
                    Log.w("ChangeLog", "Skipping entry " + i, invalid);
                }
            }
        } catch (IOException | JSONException e) {
            Log.w("ChangeLog", "Cannot load changelog", e);
        }
        Collections.sort(logs, (a, b) -> Integer.compare(b.code, a.code));
        return logs;
    }
}
