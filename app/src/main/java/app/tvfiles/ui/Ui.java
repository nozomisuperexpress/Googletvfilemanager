package app.tvfiles.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Dark theme colours and the few widgets the app needs. */
final class Ui {
    static final int BG = 0xFF0E1013;
    static final int PANEL = 0xFF16191F;
    static final int CHIP = 0xFF222733;
    static final int HOVER = 0xFF303747;
    static final int ACCENT = 0xFF4C8DFF;
    static final int FOCUS = 0xFF2F66C8;
    static final int SELECTED = 0x804C8DFF;
    static final int TEXT = 0xFFE7E9ED;
    static final int DIM = 0xFF949BA8;

    private Ui() {}

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    private static Drawable round(Context c, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, 6));
        return d;
    }

    static Drawable states(Context c, int normal) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] {android.R.attr.state_pressed}, round(c, ACCENT));
        s.addState(new int[] {android.R.attr.state_focused}, round(c, FOCUS));
        s.addState(new int[] {android.R.attr.state_hovered}, round(c, HOVER));
        s.addState(new int[] {}, round(c, normal));
        return s;
    }

    static TextView text(Context c, String value, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setSingleLine(true);
        return t;
    }

    /** A button that shows clearly where remote focus is. */
    static TextView button(Context c, String label, Runnable action) {
        TextView t = text(c, label, 13, TEXT);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        t.setBackground(states(c, CHIP));
        t.setFocusable(true);
        t.setClickable(true);
        t.setOnClickListener(v -> action.run());
        return t;
    }

    static LinearLayout.LayoutParams spaced(Context c, int width) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(width, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.setMarginEnd(dp(c, 4));
        return p;
    }

    /** A list of actions that works with a remote or a mouse. */
    static final class Menu {
        private final List<String> labels = new ArrayList<>();
        private final List<Runnable> actions = new ArrayList<>();

        Menu add(String label, Runnable action) {
            labels.add(label);
            actions.add(action);
            return this;
        }

        void show(Activity a, String title) {
            new AlertDialog.Builder(a)
                    .setTitle(title)
                    .setItems(labels.toArray(new String[0]), (d, i) -> actions.get(i).run())
                    .show();
        }
    }

    static void confirm(Activity a, String message, String yes, Runnable action) {
        new AlertDialog.Builder(a)
                .setMessage(message)
                .setPositiveButton(yes, (d, w) -> action.run())
                .setNegativeButton("Cancel", null)
                .show();
    }

    static void message(Activity a, String title, String message) {
        new AlertDialog.Builder(a).setTitle(title).setMessage(message).setPositiveButton("OK", null).show();
    }

    static void toast(Context c, String message) {
        Toast.makeText(c, message, Toast.LENGTH_LONG).show();
    }

    static EditText field(Context c, String hint, String value) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        return e;
    }

    static void input(Activity a, String title, String value, Consumer<String> done) {
        EditText field = field(a, "", value);
        int dot = value.lastIndexOf('.');
        field.setSelection(0, dot > 0 ? dot : value.length());
        AlertDialog dialog = new AlertDialog.Builder(a)
                .setTitle(title)
                .setView(field)
                .setPositiveButton("OK", (d, w) -> done.accept(field.getText().toString().trim()))
                .setNegativeButton("Cancel", null)
                .create();
        field.setOnEditorActionListener((v, id, event) -> {
            dialog.dismiss();
            done.accept(field.getText().toString().trim());
            return true;
        });
        dialog.show();
        field.requestFocus();
    }

    static View gap(Context c, int widthDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, widthDp), 1));
        return v;
    }
}
