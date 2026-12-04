package app.tvfiles;

import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.os.Bundle;
import app.tvfiles.core.Loc;
import app.tvfiles.core.Sizes;
import app.tvfiles.core.Undo;
import java.util.ArrayList;
import java.util.List;

public final class App extends Application {
    private static App instance;
    private Settings settings;
    private Places places;
    private Jobs jobs;
    private LocalShare share;
    private WebShare web;
    private Sizes sizes;
    private final Undo undo = new Undo();
    private volatile int undoOffers;
    private List<Loc> clipboard = new ArrayList<>();
    private boolean cut;
    private int started;

    public static App get() { return instance; }
    public Settings settings() { return settings; }
    public Places places() { return places; }
    public Jobs jobs() { return jobs; }
    public LocalShare share() { return share; }
    public WebShare web() { return web; }
    /** Measured folder sizes. */
    public Sizes sizes() { return sizes; }
    public boolean visible() { return started > 0; }

    public Undo undo() { return undo; }
    /** Changes each time something new can be undone, so the screen can offer it. */
    public int undoOffers() { return undoOffers; }

    /** Stops everything that would otherwise carry on after the screen has closed. */
    public void quit() {
        for (Jobs.Job job : jobs.active()) job.cancel();
        web.stop();
        sizes.stop();
        share.shutdown();
        places.forgetAll();
        stopService(new Intent(this, TransferService.class));
    }

    public synchronized void offerUndo(Undo.Step step) {
        undo.push(step);
        undoOffers++;
    }

    // The clipboard is used on the screen's thread only.
    public List<Loc> clipboard() { return clipboard; }
    public boolean clipboardIsCut() { return cut; }

    public void setClipboard(List<Loc> items, boolean move) {
        clipboard = items;
        cut = move;
    }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        settings = new Settings(this);
        places = new Places(this, settings);
        jobs = new Jobs(this);
        share = new LocalShare(this);
        web = new WebShare(this);
        sizes = new Sizes(places::fs);
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override public void onActivityStarted(Activity a) {
                share.resume();
                if (++started == 1) share.update();
            }
            @Override public void onActivityStopped(Activity a) {
                if (--started == 0) share.update();
            }
            @Override public void onActivityResumed(Activity a) { Prompts.resumed(a); }
            @Override public void onActivityPaused(Activity a) { Prompts.paused(a); }
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
    }
}
