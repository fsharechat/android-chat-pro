package cn.wildfire.chat.kit.setting.changelog;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import java.util.List;

import cn.wildfirechat.chat.BuildConfig;
import cn.wildfirechat.chat.R;

final class ChangeLogAdapter extends RecyclerView.Adapter<ChangeLogAdapter.Holder> {
    private final List<VersionLog> logs;

    ChangeLogAdapter(List<VersionLog> logs) {
        this.logs = logs;
    }

    @Override
    public Holder onCreateViewHolder(ViewGroup parent, int type) {
        return new Holder(LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_change_log, parent, false));
    }

    @Override
    public void onBindViewHolder(Holder holder, int position) {
        VersionLog log = logs.get(position);
        String current = log.code == BuildConfig.VERSION_CODE
                ? " · " + holder.itemView.getContext().getString(R.string.about_current) : "";
        holder.version.setText("v" + log.name + current);
        holder.date.setText(log.date);
        holder.changes.removeAllViews();
        log.addChanges(holder.changes);
    }

    @Override
    public int getItemCount() {
        return logs.size();
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView version;
        final TextView date;
        final LinearLayout changes;

        Holder(View view) {
            super(view);
            version = view.findViewById(R.id.log_version);
            date = view.findViewById(R.id.log_date);
            changes = view.findViewById(R.id.log_changes);
        }
    }
}
