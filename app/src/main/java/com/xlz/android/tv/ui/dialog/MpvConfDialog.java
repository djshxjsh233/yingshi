package com.xlz.android.tv.ui.dialog;

import android.content.Context;
import android.widget.EditText;
import android.widget.ScrollView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.xlz.android.tv.App;
import com.xlz.android.tv.R;
import com.xlz.android.tv.utils.Notify;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** View/edit filesDir/mpv/mpv.conf, loaded by the mpv engine at init. */
public final class MpvConfDialog {

    private MpvConfDialog() {
    }

    public static File confFile() {
        File dir = new File(App.get().getFilesDir(), "mpv");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "mpv.conf");
    }

    public static void show(Context context) {
        File file = confFile();
        String content = "";
        try {
            if (file.exists()) content = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
        EditText edit = new EditText(context);
        edit.setText(content);
        edit.setHint("# mpv options, one per line, e.g.\n# hwdec=mediacodec\n# sub-font-size=55");
        edit.setMinLines(10);
        edit.setGravity(android.view.Gravity.TOP);
        ScrollView scroll = new ScrollView(context);
        scroll.addView(edit);
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.player_mpv_conf)
                .setView(scroll)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    try {
                        Files.write(file.toPath(), edit.getText().toString().getBytes(StandardCharsets.UTF_8));
                        Notify.show(R.string.player_mpv_conf_import_success);
                    } catch (Exception e) {
                        Notify.show(e.getMessage());
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
