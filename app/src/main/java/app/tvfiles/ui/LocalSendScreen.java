package app.tvfiles.ui;

import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import app.tvfiles.App;
import app.tvfiles.LocalShare;
import app.tvfiles.R;
import app.tvfiles.Settings;
import app.tvfiles.core.Format;
import app.tvfiles.core.Loc;
import app.tvfiles.core.PathUtil;
import app.tvfiles.core.Rate;
import app.tvfiles.core.Virtual;
import app.tvfiles.localsend.Device;
import app.tvfiles.localsend.Transfers;
import java.util.ArrayList;
import java.util.List;

/** The full-screen LocalSend page: receiving, sending, the list of transfers and its settings. */
final class LocalSendScreen extends LinearLayout {
    private static final int RECEIVE = 0, SEND = 1, TRANSFERS = 2, SETTINGS = 3;
    private static final String[] TABS = {"Receive", "Send", "Transfers", "Settings"};
    private static final int FILE_LINES = 8;
    private static final int PROBLEM = 0xFFFF9C8F;

    private final MainActivity host;
    private final TextView[] tabs = new TextView[TABS.length];
    private final ScrollView scroll;
    private final LinearLayout body;
    /** Updates the figures of transfers that are still running. */
    private final List<Runnable> live = new ArrayList<>();
    private List<Loc> files = new ArrayList<>();
    private int page = RECEIVE;
    private String shown = "";
    private String addresses = "";
    private long addressesAt;

    LocalSendScreen(MainActivity host) {
        super(host);
        this.host = host;
        setOrientation(VERTICAL);
        setBackgroundColor(Ui.BG);
        setClickable(true);
        int pad = Ui.dp(host, 10);
        setPadding(pad, pad, pad, 0);

        LinearLayout top = new LinearLayout(host);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView back = Ui.icon(host, R.drawable.ic_back, "Back to files", host::hideLocalSend);
        top.addView(back, new LayoutParams(Ui.dp(host, 34), Ui.dp(host, 34)));
        TextView title = Ui.text(host, "LocalSend", 18, Ui.TEXT);
        title.setPadding(Ui.dp(host, 8), 0, Ui.dp(host, 20), 0);
        top.addView(title);
        for (int i = 0; i < TABS.length; i++) {
            int which = i;
            tabs[i] = Ui.button(host, TABS[i], () -> show(which));
            top.addView(tabs[i], Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        }
        addView(top);

        scroll = new ScrollView(host);
        body = new LinearLayout(host);
        body.setOrientation(VERTICAL);
        body.setPadding(0, pad, 0, pad);
        scroll.addView(body);
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
    }

    private static LocalShare share() { return App.get().share(); }
    private static Settings settings() { return App.get().settings(); }

    /** Opens the page; with files, it opens ready to send them. */
    void open(List<Loc> toSend) {
        files = new ArrayList<>(toSend);
        share().search();
        addressesAt = 0;
        show(files.isEmpty() ? RECEIVE : SEND);
        tabs[page].requestFocus();
    }

    private void show(int which) {
        page = which;
        for (int i = 0; i < tabs.length; i++) {
            tabs[i].setSelected(i == page);
            tabs[i].setTypeface(null, i == page ? Typeface.BOLD : Typeface.NORMAL);
            tabs[i].setTextColor(i == page ? Ui.ACCENT : Ui.TEXT);
        }
        rebuild();
        scroll.scrollTo(0, 0);
    }

    /** Called a few times a second while the app is on screen. */
    void update() {
        if (getVisibility() != VISIBLE) return;
        if (!signature().equals(shown)) rebuild();
        else for (Runnable r : live) r.run();
    }

    private String signature() {
        StringBuilder b = new StringBuilder().append(page);
        if (page == RECEIVE || page == SEND) {
            for (Device d : share().peers()) b.append('\n').append(d.fingerprint).append(d.alias).append(d.ip);
            for (Device d : share().favorites()) b.append('\n').append('*').append(d.fingerprint);
        }
        if (page == RECEIVE) {
            long now = SystemClock.uptimeMillis();
            if (now - addressesAt > 3000) {
                addressesAt = now;
                addresses = TextUtils.join(",  ", LocalShare.addresses());
            }
            b.append(addresses).append(share().problem()).append(incomingRunning());
        }
        if (page == TRANSFERS) {
            b.append(share().transfers().version());
            for (Transfers.Record r : share().transfers().list()) {
                b.append(' ').append(r.state).append(r.files.size());
            }
        }
        b.append(settings().alias()).append(settings().pin()).append(settings().quickSave())
                .append(settings().background()).append(settings().receiveFolder()).append(files.size());
        return b.toString();
    }

    private boolean incomingRunning() {
        for (Transfers.Record r : share().transfers().list()) {
            if (!r.outgoing && r.running()) return true;
        }
        return false;
    }

    /** Draws the page again, keeping the remote's focus on the same control. */
    private void rebuild() {
        View focused = body.findFocus();
        Object tag = focused == null ? null : focused.getTag();
        shown = signature();
        live.clear();
        body.removeAllViews();
        if (page == RECEIVE) receivePage();
        else if (page == SEND) sendPage();
        else if (page == TRANSFERS) transfersPage();
        else settingsPage();
        if (focused != null) {
            View again = tag == null ? null : body.findViewWithTag(tag);
            if (again == null) again = tabs[page];
            View target = again;
            post(target::requestFocus);
        }
    }

    // ---- Receive

    private void receivePage() {
        TextView name = Ui.text(host, settings().alias(), 28, Ui.TEXT);
        name.setGravity(Gravity.CENTER);
        add(body, name, LayoutParams.MATCH_PARENT, 8);
        TextView where = Ui.text(host, addresses.isEmpty() ? "Not connected to a network"
                : addresses + "   port " + Device.PORT, 14, Ui.DIM);
        where.setGravity(Gravity.CENTER);
        add(body, where, LayoutParams.MATCH_PARENT, 2);
        String problem = share().problem();
        TextView status = Ui.text(host, problem == null
                ? "Ready. On the other device, open LocalSend and choose this TV." : problem,
                13, problem == null ? Ui.DROP : PROBLEM);
        status.setSingleLine(false);
        status.setGravity(Gravity.CENTER);
        add(body, status, LayoutParams.MATCH_PARENT, 8);
        if (incomingRunning()) {
            TextView going = button("Receiving now — show progress", "progress", () -> show(TRANSFERS));
            add(body, going, LayoutParams.WRAP_CONTENT, 8);
        }

        quickSave();

        heading("Receive folder");
        note(App.get().places().describe(settings().receiveFolder()));
        LinearLayout row = new LinearLayout(host);
        row.addView(button("Open folder", "open", () -> openFolder(settings().receiveFolder())),
                Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        row.addView(button("Change…", "change", this::chooseFolder),
                Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        add(body, row, LayoutParams.WRAP_CONTENT, 4);
    }

    private void quickSave() {
        heading("Quick Save — accept without asking");
        LinearLayout row = new LinearLayout(host);
        Settings.QuickSave now = settings().quickSave();
        String[] labels = {"Off", "Favorites", "Everyone"};
        for (Settings.QuickSave q : Settings.QuickSave.values()) {
            TextView b = button((q == now ? "✓ " : "") + labels[q.ordinal()], "quick" + q, () -> {
                settings().setQuickSave(q);
                rebuild();
            });
            b.setSelected(q == now);
            row.addView(b, Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        }
        add(body, row, LayoutParams.WRAP_CONTENT, 4);
        note(now == Settings.QuickSave.OFF
                ? "Each time, you see the list of files and untick any you don't want."
                : now == Settings.QuickSave.FAVORITES
                ? "Devices you starred on the Send page are accepted. Others are asked about."
                : "While the app is open, anyone on your network can put files on this TV without asking.");
    }

    private void chooseFolder() {
        MenuList m = new MenuList();
        Loc here = host.activePane().tab().loc;
        if (!Virtual.isVirtual(here)) {
            m.add(R.drawable.ic_folder, "Use " + App.get().places().describe(here), () -> {
                settings().setReceiveFolder(here);
                rebuild();
            });
        }
        m.add(R.drawable.ic_home, "Use Download/LocalSend", () -> {
            settings().setReceiveFolder(App.get().places().home().child("Download").child("LocalSend"));
            rebuild();
        });
        host.showMenu(m, "Receive folder (or open another folder in a pane first)");
    }

    private void openFolder(Loc loc) {
        host.hideLocalSend();
        PaneView pane = host.activePane();
        pane.navigate(loc, null);
        pane.files.requestFocus();
    }

    // ---- Send

    private void sendPage() {
        if (files.isEmpty()) {
            note("No files chosen. To send files, select them in a pane and open LocalSend, "
                    + "or drag them onto a device in the sidebar. Choosing a device here sends a message.");
        } else {
            heading("Sending " + files.size() + (files.size() == 1 ? " item" : " items"));
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < files.size() && i < 5; i++) {
                if (i > 0) names.append(",  ");
                names.append(PathUtil.name(files.get(i).path));
            }
            if (files.size() > 5) names.append(",  and ").append(files.size() - 5).append(" more");
            note(names.toString());
        }
        LinearLayout row = new LinearLayout(host);
        if (!files.isEmpty()) {
            row.addView(button("Clear files", "clear", () -> {
                files = new ArrayList<>();
                rebuild();
            }), Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        }
        row.addView(button("Send text…", "text", this::chooseTextTarget),
                Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        row.addView(button("Enter address…", "address", () -> host.actions().enterAddress(this::chosen)),
                Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        row.addView(button("Search again", "search", () -> {
            share().search();
            Ui.toast(host, "Searching for devices…");
        }), Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        add(body, row, LayoutParams.WRAP_CONTENT, 6);

        heading("Devices");
        List<String> listed = new ArrayList<>();
        for (Device d : share().peers()) {
            listed.add(d.fingerprint);
            deviceCard(d, true);
        }
        for (Device d : share().favorites()) {
            if (!listed.contains(d.fingerprint)) {
                listed.add(d.fingerprint);
                deviceCard(d, false);
            }
        }
        if (listed.isEmpty()) {
            note("None found yet. Open LocalSend on the other device and keep it on this network, "
                    + "or enter its address.");
        }
    }

    private void deviceCard(Device d, boolean seen) {
        boolean favorite = share().isFavorite(d.fingerprint);
        LinearLayout line = new LinearLayout(host);
        line.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout card = new LinearLayout(host);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(Ui.states(host, Ui.PANEL));
        int pad = Ui.dp(host, 10);
        card.setPadding(pad, pad / 2, pad, pad / 2);
        card.setTag("device" + d.fingerprint);
        ImageView picture = new ImageView(host);
        picture.setImageResource("mobile".equals(d.type) ? R.drawable.ic_phone : R.drawable.ic_computer);
        card.addView(picture, new LayoutParams(Ui.dp(host, 28), Ui.dp(host, 28)));
        LinearLayout words = new LinearLayout(host);
        words.setOrientation(VERTICAL);
        words.setPadding(pad, 0, 0, 0);
        words.addView(Ui.text(host, d.alias, 15, Ui.TEXT));
        words.addView(Ui.text(host, seen ? d.ip : "Not seen — its last address will be tried", 11, Ui.DIM));
        card.addView(words);
        if (!seen) card.setAlpha(0.6f);
        Ui.holdable(card, () -> chosen(d), () -> deviceMenu(d), null);
        line.addView(card, new LayoutParams(Ui.dp(host, 380), LayoutParams.WRAP_CONTENT));

        ImageView star = Ui.icon(host, R.drawable.ic_star,
                favorite ? "Remove from favorites" : "Add to favorites", () -> {
                    share().setFavorite(d, !share().isFavorite(d.fingerprint));
                    rebuild();
                });
        star.setTag("star" + d.fingerprint);
        star.setColorFilter(favorite ? 0xFFFFC83D : 0xFF5A6170);
        LayoutParams p = new LayoutParams(Ui.dp(host, 34), Ui.dp(host, 34));
        p.setMarginStart(Ui.dp(host, 6));
        line.addView(star, p);
        add(body, line, LayoutParams.WRAP_CONTENT, 4);
    }

    private void deviceMenu(Device d) {
        MenuList m = new MenuList();
        if (!files.isEmpty()) m.add(R.drawable.ic_send, "Send the chosen files", () -> chosen(d)).bold();
        m.add(R.drawable.ic_rename, "Send text…", () -> textPrompt(d));
        boolean favorite = share().isFavorite(d.fingerprint);
        m.add(R.drawable.ic_star, favorite ? "Remove from favorites" : "Add to favorites", () -> {
            share().setFavorite(d, !favorite);
            rebuild();
        });
        host.showMenu(m, d.alias);
    }

    private void chosen(Device d) {
        if (files.isEmpty()) {
            textPrompt(d);
            return;
        }
        host.actions().send(d, files);
        show(TRANSFERS);
        tabs[page].requestFocus();
    }

    private void chooseTextTarget() {
        MenuList m = new MenuList();
        List<String> listed = new ArrayList<>();
        for (Device d : share().peers()) {
            listed.add(d.fingerprint);
            m.add(R.drawable.ic_computer, d.alias, () -> textPrompt(d));
        }
        for (Device d : share().favorites()) {
            if (!listed.contains(d.fingerprint)) {
                m.add(R.drawable.ic_star, d.alias + " (not seen)", () -> textPrompt(d));
            }
        }
        m.add("Enter IP address…", () -> host.actions().enterAddress(this::textPrompt));
        host.showMenu(m, "Send text to");
    }

    private void textPrompt(Device d) {
        Ui.input(host, "Message to " + d.alias, "", text -> {
            if (!text.isEmpty()) share().sendText(d, text);
        });
    }

    // ---- Transfers

    private void transfersPage() {
        List<Transfers.Record> records = share().transfers().list();
        if (records.isEmpty()) {
            note("Nothing has been sent or received yet.");
            return;
        }
        for (Transfers.Record r : records) {
            if (!r.running()) {
                add(body, button("Clear history", "history", () -> {
                    share().clearHistory();
                    rebuild();
                }), LayoutParams.WRAP_CONTENT, 0);
                break;
            }
        }
        for (Transfers.Record r : records) record(r);
    }

    private void record(Transfers.Record r) {
        LinearLayout card = new LinearLayout(host);
        card.setOrientation(VERTICAL);
        card.setBackground(Ui.round(host, Ui.PANEL));
        int pad = Ui.dp(host, 10);
        card.setPadding(pad, pad / 2, pad, pad / 2);

        card.addView(Ui.text(host, (r.outgoing ? "To " : "From ") + r.peer + "   •   "
                + Format.date(r.started), 14, Ui.TEXT));
        TextView summary = Ui.text(host, "", 12, Ui.DIM);
        card.addView(summary);
        ProgressBar bar = null;
        if (r.running()) {
            bar = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            card.addView(bar, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
        List<Transfers.File> rows = new ArrayList<>(r.files);
        List<TextView> lines = new ArrayList<>();
        int count = Math.min(FILE_LINES, rows.size());
        for (int i = 0; i < count; i++) {
            TextView line = Ui.text(host, "", 11, Ui.TEXT);
            line.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            card.addView(line);
            lines.add(line);
        }
        int more = rows.size() - count + r.omitted;
        if (more > 0) card.addView(Ui.text(host, "and " + more + " more file(s)", 11, Ui.DIM));
        if (!r.message.isEmpty()) {
            TextView message = Ui.text(host, r.message, 13, Ui.TEXT);
            message.setSingleLine(false);
            message.setMaxLines(3);
            message.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(message);
        }
        if (!r.problem.isEmpty()) {
            TextView problem = Ui.text(host, r.problem, 12, PROBLEM);
            problem.setSingleLine(false);
            card.addView(problem);
        }

        ProgressBar progress = bar;
        Runnable figures = () -> {
            long total = r.total();
            long done = r.done();
            StringBuilder s = new StringBuilder(stateName(r.state));
            if (r.running()) {
                if (r.state == Transfers.State.ACTIVE && total > 0) {
                    s.append("   ").append(Format.size(done)).append(" of ").append(Format.size(total));
                    long speed = r.rate.perSecond();
                    if (speed > 0) s.append("   ").append(Format.size(speed)).append("/s");
                    String left = Rate.time(r.rate.secondsLeft(done, total));
                    if (!left.isEmpty()) s.append("   ").append(left).append(" left");
                }
            } else if (r.message.isEmpty()) {
                s.append("   ").append(r.count(Transfers.State.DONE)).append(" of ")
                        .append(r.files.size() + r.omitted).append(" file(s), ").append(Format.size(total));
            }
            summary.setText(s);
            if (progress != null) {
                progress.setIndeterminate(r.state == Transfers.State.WAITING || total <= 0);
                if (total > 0) progress.setProgress((int) Math.min(1000, done * 1000 / total));
            }
            for (int i = 0; i < lines.size(); i++) {
                Transfers.File f = rows.get(i);
                String state = f.state == Transfers.State.ACTIVE && f.size > 0
                        ? Math.min(100, f.done * 100 / f.size) + "%" : stateName(f.state);
                lines.get(i).setText(state + "   " + f.name + "   (" + Format.size(f.size) + ")");
            }
        };
        figures.run();
        if (r.running()) live.add(figures);

        LinearLayout buttons = new LinearLayout(host);
        if (r.running() && r.cancel != null) {
            buttons.addView(button("Cancel", "cancel" + r.id, () -> {
                Runnable cancel = r.cancel;
                if (cancel != null) cancel.run();
            }), Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        }
        if (r.outgoing && !r.running() && canRetry(r)) {
            buttons.addView(button("Retry", "retry" + r.id, () -> share().retry(r)),
                    Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        }
        if (!r.outgoing && r.message.isEmpty() && !r.folder.isEmpty()) {
            buttons.addView(button("Open folder", "folder" + r.id, () -> {
                Loc folder = Loc.parse(r.folder, null);
                if (folder != null) openFolder(folder);
            }), Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        }
        if (!r.message.isEmpty()) {
            buttons.addView(button("Show message", "show" + r.id,
                    () -> Ui.message(host, (r.outgoing ? "Message to " : "Message from ") + r.peer, r.message)),
                    Ui.spaced(host, LayoutParams.WRAP_CONTENT));
            buttons.addView(button("Copy text", "copy" + r.id, () -> {
                LocalShare.copyText(host, r.message);
                Ui.toast(host, "Copied");
            }), Ui.spaced(host, LayoutParams.WRAP_CONTENT));
        }
        if (buttons.getChildCount() > 0) add(card, buttons, LayoutParams.WRAP_CONTENT, 4);
        add(body, card, LayoutParams.MATCH_PARENT, 6);
    }

    private static boolean canRetry(Transfers.Record r) {
        if (!r.message.isEmpty()) return r.state != Transfers.State.DONE;
        for (Transfers.File f : r.files) {
            if (f.state != Transfers.State.DONE && f.source != null) return true;
        }
        return false;
    }

    private static String stateName(Transfers.State state) {
        switch (state) {
            case WAITING: return "Waiting";
            case ACTIVE: return "Transferring";
            case DONE: return "Done";
            case CANCELLED: return "Cancelled";
            case DECLINED: return "Declined";
            default: return "Failed";
        }
    }

    // ---- Settings

    private void settingsPage() {
        setting("Device name: " + settings().alias(), "name", () -> Ui.input(host, "Device name",
                settings().alias(), v -> {
                    if (v.isEmpty()) return;
                    settings().setAlias(v);
                    share().search();
                    rebuild();
                }));
        setting("PIN: " + (settings().pin().isEmpty() ? "off" : "on"), "pin", () -> Ui.input(host,
                "PIN senders must enter (empty turns it off)", settings().pin(), v -> {
                    settings().setPin(v);
                    rebuild();
                }));
        setting("Receive folder: " + App.get().places().describe(settings().receiveFolder()), "receive",
                this::chooseFolder);
        setting("Receive while the app is closed: " + (settings().background() ? "on" : "off"),
                "background", () -> {
                    boolean on = !settings().background();
                    settings().setBackground(on);
                    share().update();
                    if (on) {
                        App.get().jobs().keepAlive();
                        Ui.message(host, "Background receiving is on",
                                "While the app is not on screen, nobody can accept a transfer, so only "
                                + "senders who enter your PIN, or favorites when Quick Save allows them, "
                                + "are accepted."
                                + (settings().pin().isEmpty() ? " Set a PIN to let others send." : "")
                                + "\n\nAfter the TV restarts, open the app once to resume.");
                    }
                    rebuild();
                });
        quickSave();
    }

    private void setting(String label, String tag, Runnable action) {
        TextView b = button(label, tag, action);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        add(body, b, Ui.dp(host, 480), 6);
    }

    // ---- Pieces

    private TextView button(String label, String tag, Runnable action) {
        TextView b = Ui.button(host, label, action);
        b.setTag(tag);
        return b;
    }

    private void heading(String text) {
        TextView t = Ui.text(host, text, 13, Ui.ACCENT);
        add(body, t, LayoutParams.WRAP_CONTENT, 14);
    }

    private void note(String text) {
        TextView t = Ui.text(host, text, 13, Ui.DIM);
        t.setSingleLine(false);
        add(body, t, LayoutParams.MATCH_PARENT, 4);
    }

    private void add(LinearLayout to, View view, int width, int above) {
        LayoutParams p = new LayoutParams(width, LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(host, above);
        if ("progress".equals(view.getTag())) p.gravity = Gravity.CENTER_HORIZONTAL;
        to.addView(view, p);
    }
}
