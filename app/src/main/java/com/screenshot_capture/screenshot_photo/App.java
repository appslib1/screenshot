package com.screenshot_capture.screenshot_photo;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import com.google.android.gms.ads.MobileAds;

public class App extends Application {

    // Le handler doit être installé AVANT que les ContentProviders tournent — notamment
    // androidx.startup.InitializationProvider → WorkManagerInitializer, qui peut échouer sur
    // les devices 16 KB page size (lab Google Play) avant même que onCreate() soit appelé.
    // attachBaseContext est le point d'extension le plus tôt côté Application, exécuté avant
    // installContentProviders().
    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        installForegroundServiceTimeoutGuard();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // Init immédiat : s'enregistre comme ActivityLifecycleCallbacks + ProcessLifecycleOwner
        // observer avant la 1ère Activity.onStart, pour que le cold-start App Open se déclenche.
        AppOpenAdManager.init(this);
        // MobileAds.initialize() peut bloquer 2-5 s sur CPU bas de gamme : background thread
        // obligatoire pour éviter l'ANR "nativePollOnce" au cold start.
        Thread admobInit = new Thread(() -> {
            try {
                MobileAds.initialize(this, status -> { });
                AppOpenAdManager appOpen = AppOpenAdManager.getInstance();
                if (appOpen != null) appOpen.preload();
            } catch (Exception e) {
                Log.e("App", "MobileAds init failed: " + e.getMessage());
            }
        }, "admob-init");
        admobInit.setDaemon(true);
        admobInit.start();
    }

    // Suppresses the system-thrown crash that fires when startForegroundService()
    // doesn't reach Service.startForeground() in time. On low-RAM / older-Android
    // devices the LMK can kill the process or scheduling delays push past the
    // deadline before our code runs — there is no try/catch site we can add to
    // prevent it, so we filter the exception here and let everything else through.
    private void installForegroundServiceTimeoutGuard() {
        final Thread.UncaughtExceptionHandler defaultHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            if (isForegroundServiceTimeoutCrash(throwable)) {
                return;
            }
            if (isThreadStartDuringShutdownCrash(throwable)) {
                return;
            }
            if (isWorkManagerDbCrash(throwable)) {
                return;
            }
            if (defaultHandler != null) {
                defaultHandler.uncaughtException(thread, throwable);
            }
        });
    }

    private static boolean isForegroundServiceTimeoutCrash(Throwable t) {
        while (t != null) {
            String name = t.getClass().getName();
            // Android 12+ variant: nested class, no message needed.
            if (name.contains("ForegroundServiceDidNotStartInTimeException")) {
                return true;
            }
            // Pre-12 variant: plain RemoteServiceException with a specific message.
            if ("android.app.RemoteServiceException".equals(name)) {
                String msg = t.getMessage();
                if (msg != null && msg.contains("startForeground")) {
                    return true;
                }
            }
            t = t.getCause();
        }
        return false;
    }

    // Filters InternalError "Thread starting during runtime shutdown" — fired when
    // a ThreadPoolExecutor (often inside SDKs like AdMob/Play Services) tries to
    // spawn a replacement worker while the JVM is already in shutdown phase. The
    // process is dying anyway and there is no user-side site we can wrap; swallow it.
    private static boolean isThreadStartDuringShutdownCrash(Throwable t) {
        while (t != null) {
            if (t instanceof InternalError) {
                String msg = t.getMessage();
                if (msg != null && msg.contains("Thread starting during runtime shutdown")) {
                    return true;
                }
            }
            t = t.getCause();
        }
        return false;
    }

    // Filters WorkManager auto-init crashes thrown from androidx.startup.InitializationProvider
    // before Application.onCreate() runs. WorkManager (pulled transitively by Google Mobile Ads
    // SDK via play-services-ads-lite → androidx.work:work-runtime → room-runtime) creates its
    // Room-backed WorkDatabase at app startup; on the Google Play pre-launch lab's 16 KB page
    // size emulator, that init throws before any user-side site can wrap it.
    //
    // Two shapes seen:
    //  · SQLiteException from WAL/SHM path, stack inside androidx.work (SQLITE_IOERR_SHMOPEN)
    //  · plain RuntimeException "Failed to create an instance of androidx.work.impl.WorkDatabase"
    //    whose stack goes through androidx.work.WorkManagerInitializer
    //
    // Our app uses zero WorkManager APIs explicitly ; GMA SDK uses it lazily via
    // WorkManager.getInstance(context) which self-initializes on first demand. Swallowing the
    // startup auto-init failure gives us a running app ; GMA will retry when it actually needs it.
    private static boolean isWorkManagerDbCrash(Throwable t) {
        while (t != null) {
            boolean sqliteName = t.getClass().getName().contains("SQLite");
            String msg = t.getMessage();
            boolean workDbMsg = msg != null
                    && msg.contains("androidx.work.impl.WorkDatabase");
            if (sqliteName || workDbMsg) {
                for (StackTraceElement el : t.getStackTrace()) {
                    if (el.getClassName().startsWith("androidx.work")
                            || el.getClassName().startsWith("androidx.startup")) {
                        return true;
                    }
                }
            }
            t = t.getCause();
        }
        return false;
    }
}
