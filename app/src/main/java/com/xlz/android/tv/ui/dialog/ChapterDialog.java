package com.xlz.android.tv.ui.dialog;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;

import com.xlz.android.tv.R;
import com.xlz.android.tv.bean.Chapter;
import com.xlz.android.tv.databinding.AdapterTrackBinding;
import com.xlz.android.tv.databinding.DialogChapterBinding;
import com.xlz.android.tv.player.PlayerManager;
import com.xlz.android.tv.ui.custom.SpaceItemDecoration;
import com.xlz.android.tv.utils.Util;

import java.util.List;

/**
 * Chapter / edition picker: lists what the engine reports (mpv
 * chapter-list / edition-list), highlights the current entry, and jumps
 * to the tapped one. Chapters show their start time.
 */
public final class ChapterDialog extends BaseBottomSheetDialog {

    public static final int TYPE_CHAPTER = 0;
    public static final int TYPE_EDITION = 1;

    private DialogChapterBinding binding;
    private PlayerManager player;
    private int type = TYPE_CHAPTER;
    private List<Chapter> items = List.of();
    private int current = -1;

    public static ChapterDialog create() {
        return new ChapterDialog();
    }

    public ChapterDialog player(PlayerManager player) {
        this.player = player;
        return this;
    }

    public ChapterDialog type(int type) {
        this.type = type;
        return this;
    }

    public void show(FragmentActivity activity) {
        for (Fragment f : activity.getSupportFragmentManager().getFragments()) if (f instanceof ChapterDialog) return;
        show(activity.getSupportFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogChapterBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        boolean edition = type == TYPE_EDITION;
        items = player == null ? List.of() : edition ? player.getEditions() : player.getChapters();
        current = player == null ? -1 : edition ? player.getCurrentEdition() : player.getCurrentChapter();
        binding.title.setText(edition ? R.string.dialog_select_edition : R.string.dialog_select_chapter);
        binding.recycler.setItemAnimator(null);
        binding.recycler.setHasFixedSize(true);
        binding.recycler.setAdapter(new Adapter());
        binding.recycler.addItemDecoration(new SpaceItemDecoration(1, 16));
        if (current >= 0) binding.recycler.post(() -> binding.recycler.scrollToPosition(current));
    }

    private void onItem(Chapter item) {
        if (player != null) {
            if (type == TYPE_EDITION) player.selectEdition(item);
            else player.selectChapter(item);
        }
        dismiss();
    }

    private class Adapter extends RecyclerView.Adapter<Adapter.Holder> {

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(AdapterTrackBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            Chapter item = items.get(position);
            String text = item.getTitle();
            if (type == TYPE_CHAPTER && item.getPositionMs() > 0) text = text + "  " + Util.timeMs(item.getPositionMs());
            holder.binding.text.setText(text);
            holder.binding.text.setSelected(item.getIndex() == current);
            holder.binding.text.setOnClickListener(view -> onItem(item));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        private class Holder extends RecyclerView.ViewHolder {

            private final AdapterTrackBinding binding;

            Holder(@NonNull AdapterTrackBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
