package com.screenshot_capture.screenshot_photo;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import com.google.android.gms.ads.MobileAds;

public class App extends Application {

    // Static initializer : s'exécute dès que la classe App est chargée par le ClassLoader,
    // avant même que <init> ou attachBaseContext ne tournent. Garantit que le handler est
    // en place avant que le framework n'installe les ContentProviders (androidx.startup
    // → WorkManagerInitializer).
    static {
        installForegroundServiceTimeoutGuard();
    }

    @Override
    protected void attachBaseContext(Context base) {
        // Double sécurité : réinstalle au cas où quelque chose aurait écrasé le handler
        // entre le class-load et attachBaseContext. Appel AVANT super pour ne pas dépendre
        // de super.attachBaseContext().
        installForegroundServiceTimeoutGuard();
        super.attachBaseContext(base);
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
    private static void installForegroundServiceTimeoutGuard() {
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

    // Filters WorkManager / androidx.startup auto-init crashes thrown from the
    // InitializationProvider ContentProvider before Application.onCreate() runs.
    // Match is message-only (not stack frames): R8 class-merging renames androidx.work.*
    // and androidx.startup.AppInitializer into synthetic classes (e.g. tm1, kp0), which
    // breaks startsWith("androidx.work"/"androidx.startup") checks on StackTraceElement.
    // String constants in exception messages are kept verbatim by R8, so we match those.
    private static boolean isWorkManagerDbCrash(Throwable t) {
        while (t != null) {
            String msg = t.getMessage();
            if (msg != null
                    && (msg.contains("androidx.work.impl.WorkDatabase")
                        || msg.contains("Unable to get provider androidx.startup")
                        || msg.contains("Failed to create an instance of"))) {
                return true;
            }
            if (t.getClass().getName().contains("SQLite")) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }
}
