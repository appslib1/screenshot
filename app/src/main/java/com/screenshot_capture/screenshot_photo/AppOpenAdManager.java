package com.screenshot_capture.screenshot_photo;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ProcessLifecycleOwner;

import com.google.android.gms.ads.AdError;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.appopen.AppOpenAd;

import java.util.ArrayList;
import java.util.List;

/**
 * App Open Ad — cap strict : 1 impression par heure, pour éviter de servir une pub de lancement
 * à chaque retour en avant-plan (clics accidentels, désinstalls).
 *
 * Le timestamp du dernier affichage est persisté en SharedPreferences : sinon le cap repartirait
 * de zéro à chaque kill de process → multi-pubs par jour sur un même utilisateur.
 */
public class AppOpenAdManager implements Application.ActivityLifecycleCallbacks, DefaultLifecycleObserver {

    private static final String TAG = "AppOpenAdManager";

    // Durée minimale en arrière-plan avant qu'un App Open puisse re-fire au retour.
    // Filtre les pulls de notif panel et les app switches très brefs.
    private static final long MIN_BACKGROUND_TIME_MS = 15_000;

    // Mesure d'urgence si onAdShowed / onAdFailed n'arrivent jamais : on retire le loader.
    private static final long SHOW_SAFETY_TIMEOUT_MS = 5000;

    // ⏱ Plafond temporel strict : 1 App Open toutes les 1 heure, calculé à partir du dernier
    // affichage réel (persisté). Pas de compteur de clics, pas de seuil de session.
    private static final long COOLDOWN_MS = 60 * 60 * 1000L; // 1 heure

    // Validité de l'ad en cache côté Google (4 h). Au-delà, show() échoue → autant le jeter avant.
    private static final long AD_VALIDITY_MS = 4 * 60 * 60 * 1000L;

    // Temps min pendant lequel l'overlay reste visible AVANT le show, même si l'ad arrive
    // instantanément. Évite l'effet "l'ad pop au moment pile où l'user touche l'écran".
    private static final long LOADER_HOLD_MS = 1500;

    // Temps max d'attente que le load termine. Au-delà, on retire l'overlay et on abandonne —
    // l'ad servira à la prochaine ouverture. Les objets AppOpenAd ne sont pas persistés sur
    // disque, donc après un process kill il faut toujours re-loader.
    private static final long LOAD_WAIT_TIMEOUT_MS = 5000;

    static final String PREFS_NAME = "AppOpenAdManager";
    private static final String KEY_HAS_LAUNCHED_BEFORE = "hasLaunchedBefore";
    private static final String KEY_LAST_SHOWN_AT = "lastShownAt";

    private static AppOpenAdManager instance;

    private final Application app;

    private AppOpenAd appOpenAd;
    private long adLoadTime;
    private boolean isLoadingAd;
    private boolean isShowingAd;

    private long lastAdShownTime;
    private long appBackgroundedTime;
    private boolean isFirstResume = true;

    private boolean skipNextResume;

    private boolean isForeground;
    private boolean isActivityResumed;

    private final List<Runnable> pendingLoadCallbacks = new ArrayList<>();

    @Nullable private Activity currentActivity;

    private AppOpenAdManager(Application app) {
        this.app = app;
        // Restaure le dernier timestamp d'affichage pour que le cap horaire survive au kill
        // de process : sans ça, chaque cold start pourrait retomber dans la fenêtre d'un
        // précédent affichage et spammer l'utilisateur.
        this.lastAdShownTime = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_LAST_SHOWN_AT, 0L);
    }

    public static synchronized void init(Application app) {
        if (instance != null) return;
        instance = new AppOpenAdManager(app);
        app.registerActivityLifecycleCallbacks(instance);
        ProcessLifecycleOwner.get().getLifecycle().addObserver(instance);
    }

    public static AppOpenAdManager getInstance() {
        return instance;
    }

    /**
     * À appeler quand une Activity vient au premier plan pour une raison « fonctionnelle » et
     * qu'on ne veut PAS afficher d'App Open (ex: CaptureTriggerActivity — l'user tapote le
     * bouton flottant pour capturer, pas pour ouvrir l'app).
     */
    public static void disableNext() {
        if (instance != null) instance.skipNextResume = true;
    }

    private boolean isAdAvailable() {
        if (appOpenAd == null) return false;
        return System.currentTimeMillis() - adLoadTime < AD_VALIDITY_MS;
    }

    public void loadAd(@Nullable Runnable onComplete) {
        if (isAdAvailable()) {
            if (onComplete != null) onComplete.run();
            return;
        }
        if (onComplete != null) pendingLoadCallbacks.add(onComplete);
        if (isLoadingAd) return;
        isLoadingAd = true;

        String adUnitId = app.getString(R.string.appOpenAd);
        AppOpenAd.load(
                app,
                adUnitId,
                new AdRequest.Builder().build(),
                new AppOpenAd.AppOpenAdLoadCallback() {
                    @Override
                    public void onAdLoaded(@NonNull AppOpenAd ad) {
                        appOpenAd = ad;
                        adLoadTime = System.currentTimeMillis();
                        isLoadingAd = false;
                        Log.d(TAG, "App Open Ad loaded successfully");
                        flushLoadCallbacks();
                    }

                    @Override
                    public void onAdFailedToLoad(@NonNull LoadAdError loadAdError) {
                        appOpenAd = null;
                        isLoadingAd = false;
                        Log.e(TAG, "Failed to load App Open Ad: " + loadAdError.getMessage());
                        flushLoadCallbacks();
                    }
                });
    }

    private void flushLoadCallbacks() {
        if (pendingLoadCallbacks.isEmpty()) return;
        List<Runnable> cbs = new ArrayList<>(pendingLoadCallbacks);
        pendingLoadCallbacks.clear();
        for (Runnable r : cbs) r.run();
    }

    private boolean consumeSkipFlag() {
        if (skipNextResume) {
            skipNextResume = false;
            Log.d(TAG, "Skip: skipNextResume flag set");
            return true;
        }
        return false;
    }

    private boolean canShowNow() {
        if (currentActivity == null) return false;
        if (!isForeground) return false;
        if (!isActivityResumed) return false;
        if (isShowingAd) return false;
        if (InterstitialAdManager.getInstance().isAdShowing()) return false;
        long now = System.currentTimeMillis();
        if (now - AdControl.lastGlobalAdShowTime < AdControl.CROSS_FORMAT_COOLDOWN) return false;
        // ⏱ Cap horaire strict : 1 App Open / 1 h, basé sur le dernier affichage persisté.
        if (lastAdShownTime > 0 && now - lastAdShownTime < COOLDOWN_MS) {
            Log.d(TAG, "Skip: 1h frequency cap not yet elapsed");
            return false;
        }
        return true;
    }

    /**
     * Pose un overlay opaque immédiatement, lance un load si nécessaire, puis show dès que l'ad
     * arrive (en respectant un minimum de {@link #LOADER_HOLD_MS} d'overlay affiché). Si rien
     * n'arrive dans {@link #LOAD_WAIT_TIMEOUT_MS}, l'overlay est retiré et l'app redevient
     * interactive sans qu'aucun ad ne tombe tardivement.
     *
     * Garantie clé : entre le trigger (onStart) et le show, l'écran est couvert en permanence
     * par l'overlay opaque → zéro fenêtre tap-active, impossible qu'un ad "pop" pendant que
     * l'user tapote.
     */
    private void attemptShowWithLoader() {
        if (consumeSkipFlag()) return;
        if (!canShowNow()) return;

        final Activity activity = currentActivity;
        if (activity == null) return;

        final View loader = createAndShowLoader(activity);
        final Handler handler = new Handler(Looper.getMainLooper());
        final boolean[] loaderRemoved = {false};
        final Runnable removeLoaderOnce = () -> {
            if (loaderRemoved[0]) return;
            loaderRemoved[0] = true;
            removeLoader(loader);
        };
        // Garde-fou absolu : jamais d'overlay bloqué au-delà du timeout, quoi qu'il arrive.
        handler.postDelayed(removeLoaderOnce, LOAD_WAIT_TIMEOUT_MS);

        final long overlayStart = System.currentTimeMillis();

        Runnable attemptShow = () -> {
            if (loaderRemoved[0]) return; // timeout déjà passé : trop tard pour show

            // Respecter l'attente minimum avant show, même si l'ad est arrivé immédiatement
            // (évite le "pop" abrupt au moment pile où l'user touche l'écran).
            long elapsed = System.currentTimeMillis() - overlayStart;
            long waitMore = Math.max(0, LOADER_HOLD_MS - elapsed);

            handler.postDelayed(() -> {
                if (loaderRemoved[0]) return;

                if (consumeSkipFlag()
                        || currentActivity != activity
                        || activity.isFinishing() || activity.isDestroyed()
                        || !canShowNow()
                        || !isAdAvailable()) {
                    removeLoaderOnce.run();
                    return;
                }

                appOpenAd.setFullScreenContentCallback(new FullScreenContentCallback() {
                    @Override
                    public void onAdShowedFullScreenContent() {
                        isShowingAd = true;
                        long now = System.currentTimeMillis();
                        lastAdShownTime = now;
                        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                                .edit().putLong(KEY_LAST_SHOWN_AT, now).apply();
                        AdControl.lastGlobalAdShowTime = now;
                        AdControl.lastAppOpenShowTime = now;
                        removeLoaderOnce.run();
                        Log.d(TAG, "App Open Ad showed");
                    }

                    @Override
                    public void onAdDismissedFullScreenContent() {
                        appOpenAd = null;
                        isShowingAd = false;
                        removeLoaderOnce.run();
                        Log.d(TAG, "App Open Ad dismissed");
                    }

                    @Override
                    public void onAdFailedToShowFullScreenContent(@NonNull AdError adError) {
                        appOpenAd = null;
                        isShowingAd = false;
                        removeLoaderOnce.run();
                        Log.e(TAG, "Failed to show App Open Ad: " + adError.getMessage());
                    }
                });

                // Safety séparé : si onAdShowed/onAdFailed n'arrive pas, on force le retrait.
                handler.postDelayed(removeLoaderOnce, SHOW_SAFETY_TIMEOUT_MS);
                appOpenAd.show(activity);
            }, waitMore);
        };

        // Si déjà en cache → go. Sinon load puis go quand prêt.
        if (isAdAvailable()) {
            attemptShow.run();
        } else {
            loadAd(attemptShow);
        }
    }

    @Nullable
    private View createAndShowLoader(@NonNull Activity activity) {
        try {
            final float highZ = 2500f;
            FrameLayout container = new FrameLayout(activity);
            container.setBackgroundColor(0xEE000000);
            container.setClickable(true);
            container.setFocusable(true);
            container.setFocusableInTouchMode(true);
            container.setElevation(highZ);
            container.setTranslationZ(highZ);
            container.setOnTouchListener((v, event) -> true);

            float density = activity.getResources().getDisplayMetrics().density;

            LinearLayout box = new LinearLayout(activity);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setGravity(Gravity.CENTER);

            ProgressBar pb = new ProgressBar(activity);
            pb.setIndeterminateTintList(ColorStateList.valueOf(Color.WHITE));
            int sizePx = (int) (48 * density);
            box.addView(pb, new LinearLayout.LayoutParams(sizePx, sizePx));

            TextView tv = new TextView(activity);
            tv.setText(R.string.adLoadingWait);
            tv.setTextColor(Color.WHITE);
            tv.setTextSize(14);
            LinearLayout.LayoutParams tvParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            tvParams.topMargin = (int) (16 * density);
            box.addView(tv, tvParams);

            FrameLayout.LayoutParams boxParams = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT);
            boxParams.gravity = Gravity.CENTER;
            container.addView(box, boxParams);

            ViewGroup content = activity.findViewById(android.R.id.content);
            if (content == null) return null;

            content.addView(container, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            container.bringToFront();
            return container;
        } catch (Exception e) {
            Log.e(TAG, "Failed to create loader: " + e.getMessage());
            return null;
        }
    }

    private void removeLoader(@Nullable View loader) {
        if (loader == null) return;
        try {
            ViewGroup parent = (ViewGroup) loader.getParent();
            if (parent != null) parent.removeView(loader);
        } catch (Exception e) {
            Log.e(TAG, "Failed to remove loader: " + e.getMessage());
        }
    }

    @Override
    public void onStart(@NonNull LifecycleOwner owner) {
        isForeground = true;
        if (isFirstResume) {
            isFirstResume = false;

            SharedPreferences prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            if (!prefs.getBoolean(KEY_HAS_LAUNCHED_BEFORE, false)) {
                prefs.edit().putBoolean(KEY_HAS_LAUNCHED_BEFORE, true).apply();
                Log.d(TAG, "Skip: first launch after install");
                // Preload en avance pour la prochaine ouverture.
                loadAd(null);
                return;
            }

            // Cold start : overlay posé immédiatement, load + attente dans la foulée.
            new Handler(Looper.getMainLooper()).post(this::attemptShowWithLoader);
            return;
        }

        long backgroundDuration = System.currentTimeMillis() - appBackgroundedTime;
        if (backgroundDuration < MIN_BACKGROUND_TIME_MS) return;

        // Low-end : on coupe la branche warm resume — c'est celle qui génère le plus de
        // clics accidentels (user revient d'une distraction, tape vite).
        if (DeviceClass.isLowEnd(app)) {
            Log.d(TAG, "Skip warm resume: low-end device");
            return;
        }

        // Petit délai avant le trigger : évite d'empiler le travail SDK sur le TTID du warm start.
        new Handler(Looper.getMainLooper()).postDelayed(this::attemptShowWithLoader, 200);
    }

    @Override
    public void onStop(@NonNull LifecycleOwner owner) {
        isForeground = false;
        appBackgroundedTime = System.currentTimeMillis();
    }

    @Override public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {}

    @Override
    public void onActivityStarted(@NonNull Activity activity) {
        if (!isShowingAd) currentActivity = activity;
    }

    @Override
    public void onActivityResumed(@NonNull Activity activity) {
        if (!isShowingAd) {
            currentActivity = activity;
            isActivityResumed = true;
        }
    }

    @Override
    public void onActivityPaused(@NonNull Activity activity) {
        isActivityResumed = false;
    }

    @Override public void onActivityStopped(@NonNull Activity activity) {}
    @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {}

    @Override
    public void onActivityDestroyed(@NonNull Activity activity) {
        if (currentActivity == activity) {
            currentActivity = null;
            isActivityResumed = false;
        }
    }

    public void preload() {
        loadAd(null);
    }

    public boolean isShowingAd() {
        return isShowingAd;
    }
}
