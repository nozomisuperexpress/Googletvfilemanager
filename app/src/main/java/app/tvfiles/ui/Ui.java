package app.tvfiles.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import app.tvfiles.App;
import java.util.function.Consumer;

/** Dark theme colours and the few widgets the app needs. */
final class Ui {
    static final int BG = 0xFF0E1013;
    static final int PANEL = 0xFF16191F;
    static final int BAR = 0xFF262B36;
    static final int TAB = 0xFF171A21;
    static final int CHIP = 0xFF222733;
    static final int HOVER = 0xFF303747;
    static final int ACCENT = 0xFF4C8DFF;
    static final int FOCUS = 0xFF2F66C8;
    static final int SELECTED = 0x804C8DFF;
    static final int DROP = 0xFF63D68A;
    static final int TEXT = 0xFFE7E9ED;
    static final int DIM = 0xFF949BA8;

    private Ui() {}

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable round(Context c, int color) {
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
        s.addState(new int[] {android.R.attr.state_selected}, round(c, HOVER));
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

    /** A square toolbar button with a picture; the label appears when the mouse rests on it. */
    static ImageView icon(Context c, int drawable, String label, Runnable action) {
        ImageView v = new ImageView(c);
        v.setImageResource(drawable);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setPadding(dp(c, 5), dp(c, 5), dp(c, 5), dp(c, 5));
        v.setBackground(states(c, 0));
        v.setFocusable(true);
        v.setClickable(true);
        v.setContentDescription(label);
        v.setTooltipText(label);
        v.setOnClickListener(x -> action.run());
        return v;
    }

    static boolean isOk(int key) {
        return key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                || key == KeyEvent.KEYCODE_NUMPAD_ENTER || key == KeyEvent.KEYCODE_BUTTON_A;
    }

    /**
     * Click or a short press of OK runs tap. Holding OK for the chosen time or right-clicking
     * runs menu; a middle click runs middle. The last two may be null.
     */
    static void holdable(View view, Runnable tap, Runnable menu, Runnable middle) {
        view.setFocusable(true);
        view.setClickable(true);
        view.setOnClickListener(v -> tap.run());
        boolean[] down = new boolean[1];
        Runnable held = () -> {
            if (!down[0]) return;
            down[0] = false;
            view.setPressed(false);
            if (menu != null) menu.run();
        };
        view.setOnKeyListener((v, key, event) -> {
            if (key == KeyEvent.KEYCODE_MENU && menu != null) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) menu.run();
                return true;
            }
            if (!isOk(key)) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    down[0] = true;
                    v.setPressed(true);
                    v.postDelayed(held, App.get().settings().holdMillis());
                }
            } else {
                v.removeCallbacks(held);
                v.setPressed(false);
                if (down[0]) {
                    down[0] = false;
                    tap.run();
                }
            }
            return true;
        });
        int[] button = new int[1];
        view.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                button[0] = event.getButtonState()
                        & (MotionEvent.BUTTON_SECONDARY | MotionEvent.BUTTON_TERTIARY);
            }
            if (button[0] == 0) return false;
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                Runnable action = (button[0] & MotionEvent.BUTTON_SECONDARY) != 0 ? menu : middle;
                if (action != null) v.post(action);
            }
            return true;
        });
    }

    static LinearLayout.LayoutParams spaced(Context c, int width) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(width, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.setMarginEnd(dp(c, 4));
        return p;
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
            if (event != null && event.getAction() != KeyEvent.ACTION_DOWN) return true;
            if (!dialog.isShowing()) return true;
            dialog.dismiss();
            done.accept(field.getText().toString().trim());
            return true;
        });
        dialog.show();
        field.requestFocus();
    }
}
