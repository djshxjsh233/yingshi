package com.xlz.android.tv.ui.dialog;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.viewbinding.ViewBinding;

import com.xlz.android.tv.R;
import com.xlz.android.tv.databinding.DialogPlayerEngineBinding;
import com.xlz.android.tv.player.PlayerManager;
import com.xlz.android.tv.ui.activity.PlaybackActivity;

/**
 * Player button dialog. mpv is the only kernel, so there is no engine
 * choice to offer (the old EXO/MPV selector and debug-view toggle were
 * fake); the one real action left is handing the stream to an external
 * player.
 */
public final class PlayerEngineDialog extends BaseBottomSheetDialog {

    private DialogPlayerEngineBinding binding;
    private PlayerManager player;
    private TextView target;

    public static void setText(TextView view) {
        setText(view, null);
    }

    public static void setText(TextView view, PlayerManager player) {
        if (view != null) view.setText(R.string.play_mpv);
    }

    public static void show(FragmentActivity activity, TextView view, PlayerManager player) {
        for (Fragment fragment : activity.getSupportFragmentManager().getFragments()) if (fragment instanceof PlayerEngineDialog) return;
        PlayerEngineDialog dialog = new PlayerEngineDialog();
        dialog.player = player;
        dialog.target = view;
        dialog.show(activity.getSupportFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogPlayerEngineBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        binding.other.requestFocus();
    }

    @Override
    protected void initEvent() {
        binding.other.setOnClickListener(this::selectOther);
    }

    private void selectOther(View view) {
        PlaybackActivity activity = getPlaybackActivity();
        if (activity != null) activity.onChoose();
        dismiss();
    }

    private PlaybackActivity getPlaybackActivity() {
        FragmentActivity activity = getActivity();
        return activity instanceof PlaybackActivity owner ? owner : null;
    }
}
