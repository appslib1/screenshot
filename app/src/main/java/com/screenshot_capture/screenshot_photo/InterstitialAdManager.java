package com.screenshot_capture.screenshot_photo;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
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
import androidx.core.content.ContextCompat;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;

import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.interstitial.InterstitialAd;
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback;

/**
 * Interstitiel — cap strict : 1 impression toutes les 3 minutes, basé sur l'horloge réelle
 * (dernier affichage persisté en SharedPreferences, donc le cap survit au kill du process).
 *
 * Le timing d'affichage reste événementiel (navigation aller, bouton d'action) pour garder un
 * placement « after completed action » à faible CTR. La fréquence, elle, n'est contrôlée que
 * par le temps : pas de compteur de clics, pas de seuil de navigation.
 */
public class InterstitialAdManager {

    private static final String TAG = "InterstitialAdManager";

    // ⏱ Plafond temporel strict : 1 interstitiel toutes les 3 minutes.
    private static final long FREQUENCY_CAP_MS = 3 * 60 * 1000L;

    // Session cap : filet de sécurité pour les sessions longues où le user navigue en boucle.
    private static final int MAX_PER_SESSION = 6;

    // Overlay opaque posé à l'arrivée sur l'écran de destination : absorbe les taps réflexes
    // hérités du bouton de navigation + couvre la fin de l'animation d'Activity.
    private static final long LOADER_HOLD_MS = 1500L;

    // Garde absolu : l'overlay ne doit jamais rester bloqué plus longtemps que ça après show().
    private static final long LOADER_SAFETY_TIMEOUT_MS = 20_000L;

    // Un interstitiel préchargé est périmé au-delà d'1 h côté Google.
    private static final long AD_VALIDITY_MS = 60 * 60 * 1000L;

    // Fenêtre avant la fin du cap 3-min dans laquelle on autorise le preload.
    // Pendant les 2 premières minutes post-impression, un preload serait très probablement
    // gâché : l'ad expirerait avant la prochaine impression possible, ou (plus fréquent) l'user
    // quitterait l'app sans naviguer. On attend donc d'être à ≤ 1 min du déblocage pour
    // déclencher la requête → fenêtre juste assez large pour qu'un load réseau aboutisse avant
    // que l'user retape sur un bouton de navigation.
    private static final long PRELOAD_WINDOW_MS = 30 * 1000L;

    // Garde isPendingShow si le callback SDK n'arrive jamais.
    private static final long PENDING_SHOW_TIMEOUT_MS = 5000L;

    // Garde isLoading si le SDK reste bloqué sur un load en bad network.
    private static final long LOAD_TIMEOUT_MS = 10_000L;

    private static final String PREFS_NAME = "interstitial_ad_prefs";
    private static final String KEY_LAST_SHOWN_AT = "last_shown_at";

    private static InterstitialAdManager instance;

    private InterstitialAd interstitialAd;
    private long adLoadTime;
    private boolean isLoading = false;
    private int sessionShowCount = 0;
    private boolean isAdShowing = false;
    private boolean isPendingShow = false;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final Runnable pendingShowTimeoutGuard = () -> {
        if (isPendingShow && !isAdShowing) {
            Log.w(TAG, "isPendingShow timeout reached → force reset");
            isPendingShow = false;
        }
    };

    private final Runnable loadTimeoutGuard = () -> {
        if (isLoading) {
            Log.w(TAG, "InterstitialAd.load timeout → force reset isLoading");
            isLoading = false;
        }
    };

    // Armé juste avant startActivity d'une navigation aller, consommé par onResume de la cible.
    private volatile boolean navigationPending = false;

    private InterstitialAdManager() {}

    public static synchronized InterstitialAdManager getInstance() {
        if (instance == null) instance = new InterstitialAdManager();
        return instance;
    }

    private long getLastShownAt(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_LAST_SHOWN_AT, 0L);
    }

    private void setLastShownAt(Context ctx, long value) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_SHOWN_AT, value).apply();
    }

    public boolean isAdShowing() {
        return isAdShowing || isPendingShow;
    }

    private boolean isAdAvailable() {
        return interstitialAd != null
                && System.currentTimeMillis() - adLoadTime < AD_VALIDITY_MS;
    }

    private boolean isForeground(Activity activity) {
        if (!(activity instanceof LifecycleOwner)) return true;
        return ((LifecycleOwner) activity).getLifecycle()
                .getCurrentState().isAtLeast(Lifecycle.State.RESUMED);
    }

    /** ⏱ Cap horaire 3 min : l'ad est-il autorisé maintenant sur le plan fréquence ? */
    private boolean frequencyCapAllows(Context ctx) {
        long last = getLastShownAt(ctx);
        return last == 0 || System.currentTimeMillis() - last >= FREQUENCY_CAP_MS;
    }

    public void preload(Context context, @Nullable Runnable onReady) {
        if (DeviceClass.isLowEnd(context)) return;

        if (interstitialAd != null && !isAdAvailable()) {
            Log.d(TAG, "Cached interstitial expired → discarding");
            interstitialAd = null;
        }

        if (sessionShowCount >= MAX_PER_SESSION || interstitialAd != null || isLoading) {
            if (interstitialAd != null && onReady != null) onReady.run();
            return;
        }

        // Gate anti-gaspillage : trop tôt dans le cap 3 min → l'user risque de quitter avant
        // qu'une impression soit possible. On n'ouvre la fenêtre de preload que dans la dernière
        // minute du cap.
        long last = getLastShownAt(context);
        if (last != 0) {
            long elapsed = System.currentTimeMillis() - last;
            if (elapsed < FREQUENCY_CAP_MS - PRELOAD_WINDOW_MS) {
                Log.d(TAG, "Skip preload: cap window still too far away");
                return;
            }
        }

        isLoading = true;
        mainHandler.removeCallbacks(loadTimeoutGuard);
        mainHandler.postDelayed(loadTimeoutGuard, LOAD_TIMEOUT_MS);

        AdRequest adRequest = new AdRequest.Builder().build();
        String adUnitId = context.getString(R.string.interstitialAd);

        InterstitialAd.load(context.getApplicationContext(), adUnitId, adRequest,
                new InterstitialAdLoadCallback() {
                    @Override
                    public void onAdLoaded(@NonNull InterstitialAd ad) {
                        mainHandler.removeCallbacks(loadTimeoutGuard);
                        interstitialAd = ad;
                        adLoadTime = System.currentTimeMillis();
                        isLoading = false;
                        Log.d(TAG, "Interstitial loaded");
                        if (onReady != null) onReady.run();
                    }

                    @Override
                    public void onAdFailedToLoad(@NonNull LoadAdError loadAdError) {
                        mainHandler.removeCallbacks(loadTimeoutGuard);
                        interstitialAd = null;
                        isLoading = false;
                        Log.e(TAG, "Failed to load interstitial: " + loadAdError.getMessage());
                    }
                });
    }

    public void preloadForNavigation(Context context) {
        preload(context, null);
    }

    /** À appeler juste avant le startActivity() d'une navigation aller. */
    public void armNavigationAd() {
        navigationPending = true;
    }

    /**
     * À appeler dans onResume de chaque Activity cible. Affiche uniquement si :
     *   · une navigation aller était armée
     *   · le cap de 3 minutes est écoulé
     *   · le cross-format cooldown avec l'App Open est respecté
     *   · un ad est prêt
     */
    public void showOnNavigationEntry(Activity activity) {
        if (!navigationPending) return;
        navigationPending = false;
        if (activity == null) return;
        if (DeviceClass.isLowEnd(activity)) return;

        if (!wouldShowAdNow(activity)) {
            // Rien à afficher : on précharge pour la prochaine fenêtre éligible.
            if (!isAdAvailable() && !isLoading) preload(activity, null);
            return;
        }

        final View loader = createAndShowLoader(activity);
        final Handler h = new Handler(Looper.getMainLooper());
        final boolean[] loaderRemoved = {false};
        final Runnable removeLoaderOnce = () -> {
            if (loaderRemoved[0]) return;
            loaderRemoved[0] = true;
            removeLoader(loader);
        };
        h.postDelayed(removeLoaderOnce, LOADER_HOLD_MS + LOADER_SAFETY_TIMEOUT_MS);

        h.postDelayed(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) {
                removeLoaderOnce.run();
                return;
            }
            if (!isForeground(activity)) {
                removeLoaderOnce.run();
                return;
            }
            showWithSafetyLoader(activity, null, removeLoaderOnce);
        }, LOADER_HOLD_MS);
    }

    /** Miroir non-destructif des conditions d'affichage de {@link #showWithSafetyLoader}. */
    private boolean wouldShowAdNow(Activity activity) {
        AppOpenAdManager appOpen = AppOpenAdManager.getInstance();
        if (appOpen != null && appOpen.isShowingAd()) return false;
        if (isPendingShow || isAdShowing) return false;
        if (sessionShowCount >= MAX_PER_SESSION) return false;
        if (activity.isFinishing() || activity.isDestroyed()) return false;

        long now = System.currentTimeMillis();
        if (now - AdControl.lastAppOpenShowTime < AdControl.CROSS_FORMAT_COOLDOWN) return false;

        if (!frequencyCapAllows(activity)) return false;

        return isAdAvailable();
    }

    public void showWithSafetyLoader(Activity activity, Runnable onComplete) {
        showWithSafetyLoader(activity, onComplete, null);
    }

    public void showWithSafetyLoader(Activity activity, Runnable onComplete, Runnable onHideLoader) {
        if (activity != null && DeviceClass.isLowEnd(activity)) {
            if (onHideLoader != null) onHideLoader.run();
            if (onComplete != null) onComplete.run();
            return;
        }

        final boolean[] loaderHidden = {false};
        final Runnable hideLoaderOnce = () -> {
            if (loaderHidden[0]) return;
            loaderHidden[0] = true;
            if (onHideLoader != null) onHideLoader.run();
        };
        final boolean[] completed = {false};
        Runnable fallback = () -> {
            if (completed[0]) return;
            completed[0] = true;
            hideLoaderOnce.run();
            if (onComplete != null) onComplete.run();
        };

        AppOpenAdManager appOpen = AppOpenAdManager.getInstance();
        if (appOpen != null && appOpen.isShowingAd()) {
            fallback.run();
            return;
        }

        if (isPendingShow || isAdShowing
                || sessionShowCount >= MAX_PER_SESSION
                || activity.isFinishing() || activity.isDestroyed()) {
            fallback.run();
            return;
        }

        long now = System.currentTimeMillis();

        if (now - AdControl.lastAppOpenShowTime < AdControl.CROSS_FORMAT_COOLDOWN) {
            Log.d(TAG, "Skip: cross-format cooldown (App Open récent)");
            fallback.run();
            return;
        }

        // ⏱ Cap horaire 3 min — strict, calculé sur le timestamp persisté.
        if (!frequencyCapAllows(activity)) {
            Log.d(TAG, "Skip: 3-min frequency cap not yet elapsed");
            if (!isAdAvailable() && !isLoading) preload(activity, null);
            fallback.run();
            return;
        }

        if (!isAdAvailable()) {
            Log.d(TAG, "Ad not ready or expired → skip, preload for next");
            if (!isLoading) preload(activity, null);
            fallback.run();
            return;
        }

        isPendingShow = true;
        mainHandler.removeCallbacks(pendingShowTimeoutGuard);
        mainHandler.postDelayed(pendingShowTimeoutGuard, PENDING_SHOW_TIMEOUT_MS);
        showAdDirectly(activity, fallback, hideLoaderOnce);
    }

    private void showAdDirectly(Activity activity, Runnable onAdClosed, Runnable onHideLoader) {
        AppOpenAdManager appOpen = AppOpenAdManager.getInstance();

        if (!isPendingShow
                || activity.isFinishing() || activity.isDestroyed()
                || !isForeground(activity)
                || !isAdAvailable()
                || isAdShowing
                || (appOpen != null && appOpen.isShowingAd())
                || System.currentTimeMillis() - AdControl.lastAppOpenShowTime < AdControl.CROSS_FORMAT_COOLDOWN
                || !frequencyCapAllows(activity)) {
            isPendingShow = false;
            mainHandler.removeCallbacks(pendingShowTimeoutGuard);
            if (onHideLoader != null) onHideLoader.run();
            if (onAdClosed != null) onAdClosed.run();
            return;
        }

        interstitialAd.setFullScreenContentCallback(new FullScreenContentCallback() {
            @Override
            public void onAdShowedFullScreenContent() {
                isAdShowing = true;
                isPendingShow = false;
                mainHandler.removeCallbacks(pendingShowTimeoutGuard);
                long now = System.currentTimeMillis();
                // ⏱ Persiste l'horodatage pour que le cap 3 min survive au kill de process.
                setLastShownAt(activity, now);
                AdControl.lastGlobalAdShowTime = now;
                if (onHideLoader != null) onHideLoader.run();
                Log.d(TAG, "Ad Showed");
            }

            @Override
            public void onAdDismissedFullScreenContent() {
                isAdShowing = false;
                interstitialAd = null;
                sessionShowCount++;
                // Pas de preload ici : le cap 3 min vient de s'armer, donc aucune impression
                // possible avant au moins 3 min. Beaucoup d'users quittent l'app pendant cette
                // fenêtre → requête gâchée. Le prochain preloadForNavigation() rechargera au
                // moment où la navigation redevient probable.
                if (onAdClosed != null) onAdClosed.run();
            }

            @Override
            public void onAdFailedToShowFullScreenContent(@NonNull com.google.android.gms.ads.AdError adError) {
                Log.e(TAG, "Interstitial show failed: " + adError.getMessage());
                isAdShowing = false;
                isPendingShow = false;
                mainHandler.removeCallbacks(pendingShowTimeoutGuard);
                interstitialAd = null;
                // Pas de preload ici non plus : même si le cap n'est pas armé (show échoué),
                // la prochaine navigation appellera preloadForNavigation() → inventaire refait
                // au moment utile, pas sur un échec que l'user ne verra plus.
                if (onHideLoader != null) onHideLoader.run();
                if (onAdClosed != null) onAdClosed.run();
            }
        });

        interstitialAd.show(activity);
    }

    @Nullable
    private View createAndShowLoader(@NonNull Activity activity) {
        try {
            final float highZ = 2500f;
            final float density = activity.getResources().getDisplayMetrics().density;

            FrameLayout scrim = new FrameLayout(activity);
            scrim.setBackgroundColor(0xB3000000);
            scrim.setClickable(true);
            scrim.setFocusable(true);
            scrim.setFocusableInTouchMode(true);
            scrim.setElevation(highZ);
            scrim.setTranslationZ(highZ);
            scrim.setOnTouchListener((v, event) -> true);

            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER);
            int padH = (int) (36 * density);
            int padV = (int) (32 * density);
            card.setPadding(padH, padV, padH, padV);

            GradientDrawable cardBg = new GradientDrawable();
            cardBg.setShape(GradientDrawable.RECTANGLE);
            cardBg.setColor(0xFFFFFFFF);
            cardBg.setCornerRadius(28 * density);
            card.setBackground(cardBg);
            card.setElevation(24 * density);

            ProgressBar progress = new ProgressBar(activity);
            progress.setIndeterminate(true);
            int primary = ContextCompat.getColor(activity, R.color.primaryColor);
            progress.setIndeterminateTintList(ColorStateList.valueOf(primary));
            int spinnerSize = (int) (48 * density);
            card.addView(progress, new LinearLayout.LayoutParams(spinnerSize, spinnerSize));

            TextView tv = new TextView(activity);
            tv.setText(R.string.adLoadingWait);
            tv.setTextColor(0xFF202124);
            tv.setTextSize(14);
            tv.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tvParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            tvParams.topMargin = (int) (20 * density);
            card.addView(tv, tvParams);

            FrameLayout.LayoutParams cardParams = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT);
            cardParams.gravity = Gravity.CENTER;
            scrim.addView(card, cardParams);

            ViewGroup content = activity.findViewById(android.R.id.content);
            if (content == null) return null;

            content.addView(scrim, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            scrim.bringToFront();
            return scrim;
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
}
