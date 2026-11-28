package app.tvfiles;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;

public final class App extends Application {
    private static App instance;
    private Settings settings;
    private Places places;
    private Jobs jobs;
    private LocalShare share;
    private int started;

    public static App get() { return instance; }
    public Settings settings() { return settings; }
    public Places places() { return places; }
    public Jobs jobs() { return jobs; }
    public LocalShare share() { return share; }
    public boolean visible() { return started > 0; }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        settings = new Settings(this);
        places = new Places(this, settings);
        jobs = new Jobs(this);
        share = new LocalShare(this);
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override public void onActivityStarted(Activity a) {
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
