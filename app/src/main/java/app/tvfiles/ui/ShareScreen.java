package app.tvfiles.ui;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import app.tvfiles.App;
import app.tvfiles.WebShare;
import app.tvfiles.web.WebServer;
import java.util.List;

/** The "Share to PC" box: turning it on, and then the address and PIN to type on the computer. */
final class ShareScreen {
    private ShareScreen() {}

    static void open(MainActivity host) {
        if (App.get().web().on()) {
            show(host);
            return;
        }
        new AlertDialog.Builder(host)
                .setTitle("Share to PC")
                .setMessage("Manage this TV's files from a web browser on your computer: drag files and "
                        + "folders over, download, rename, move, unzip and delete.\n\n"
                        + "The connection isn't encrypted, so use this on your home network only. "
                        + "It stays on until you stop it or quit TV Files.")
                .setPositiveButton("Turn on", (d, w) -> App.get().web().start(problem -> {
                    if (host.isDestroyed()) return;
                    if (problem != null) {
                        Ui.message(host, "Share to PC", problem);
                        return;
                    }
                    host.sharingChanged();
                    show(host);
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void show(MainActivity host) {
        LinearLayout body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        int side = Ui.dp(host, 24);
        body.setPadding(side, Ui.dp(host, 4), side, 0);
        line(body, "On your computer, type this into Edge or Chrome:", 14, Ui.DIM);
        TextView address = line(body, "", 26, Ui.TEXT);
        address.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        line(body, "Then enter this PIN:", 14, Ui.DIM);
        TextView pin = line(body, "", 34, Ui.ACCENT);
        pin.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        TextView status = line(body, "", 13, Ui.TEXT);
        ScrollView scroll = new ScrollView(host);
        scroll.addView(body);

        AlertDialog dialog = new AlertDialog.Builder(host)
                .setTitle("Share to PC is on")
                .setView(scroll)
                .setPositiveButton("Done (keep sharing)", null)
                .setNegativeButton("Stop sharing", (d, w) -> {
                    App.get().web().stop();
                    host.sharingChanged();
                    Ui.toast(host, "Sharing to PC is off");
                })
                .create();

        Handler handler = new Handler(Looper.getMainLooper());
        Runnable update = new Runnable() {
            @Override public void run() {
                WebShare web = App.get().web();
                WebServer server = web.server();
                if (server == null) {
                    dialog.dismiss();
                    return;
                }
                List<String> addresses = web.addresses();
                address.setText(addresses.isEmpty() ? "No network connection"
                        : TextUtils.join("\n", addresses));
                // Spaced in two groups, which is easier to read across a room.
                pin.setText(server.pin().substring(0, 3) + " " + server.pin().substring(3));
                String now;
                if (server.signInClosed()) {
                    now = "Too many wrong PINs. Stop sharing and turn it on again.";
                } else if (server.transfers() > 0) {
                    now = "Transferring files with " + server.client() + "…";
                } else if (server.client() != null) {
                    now = "Connected: " + server.client();
                } else {
                    now = "Waiting for a computer…";
                }
                status.setText(now);
                handler.postDelayed(this, 1000);
            }
        };
        dialog.setOnDismissListener(d -> handler.removeCallbacks(update));
        dialog.show();
        update.run();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus();
    }

    private static TextView line(LinearLayout body, String text, float size, int color) {
        TextView t = Ui.text(body.getContext(), text, size, color);
        t.setSingleLine(false);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setPadding(0, Ui.dp(body.getContext(), 4), 0, Ui.dp(body.getContext(), 4));
        body.addView(t, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return t;
    }
}
