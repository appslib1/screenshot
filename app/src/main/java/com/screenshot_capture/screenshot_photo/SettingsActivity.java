package com.screenshot_capture.screenshot_photo;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.AdSize;
import com.google.android.gms.ads.AdView;
import com.google.android.material.switchmaterial.SwitchMaterial;

public class SettingsActivity extends AppCompatActivity {
    private static final String KEY_BTN = "btn";
    private static final String KEY_NOTIFICATION = "notification";
    private static final String KEY_SOUND = "sound";
    private static final String PREFS_NAME = "app_settings";

    private SwitchMaterial notificationSwitch;
    private SwitchMaterial btnSwitch;
    private SwitchMaterial soundSwitch;
    // Empêche l'aller-retour de listeners quand on force l'état de l'autre source de capture.
    private boolean syncingSources = false;
    private SharedPreferences prefs;
    private FrameLayout adContainerView;
    private AdView adView;


    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        adContainerView = findViewById(R.id.ad_view_container);
        loadBanner();

        // Initialisation des préférences (Mode privé)
        this.prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);

        setupToolbar();
        setupSwitches();
    }

    private void setupToolbar() {
        Toolbar toolbar = findViewById(R.id.toolbar);
        LinearLayout contentArea = findViewById(R.id.contentArea);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            toolbar.setPadding(bars.left, bars.top, bars.right, 0);
            contentArea.setPadding(bars.left, 0, bars.right, 0);
            adContainerView.setPadding(bars.left, 0, bars.right, bars.bottom);
            return insets;
        });
        setSupportActionBar(toolbar);
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
            actionBar.setDisplayHomeAsUpEnabled(true);
            actionBar.setDisplayShowHomeEnabled(true);
            actionBar.setTitle(R.string.settings); // Assurez-vous que cette string existe
        }
    }

    private void setupSwitches() {
        notificationSwitch = findViewById(R.id.notificationSwitch);
        btnSwitch = findViewById(R.id.btnSwitch);
        soundSwitch = findViewById(R.id.soundSwitch);

        // Chargement des valeurs sauvegardées. Les deux sources de capture s'excluent :
        // si l'état stocké est incohérent (les deux à on ou les deux à off), on retombe
        // sur le mode overlay (défaut à l'install), sinon « Turn on » n'aurait plus rien à lancer.
        boolean btn = prefs.getBoolean(KEY_BTN, true);
        boolean notification = prefs.getBoolean(KEY_NOTIFICATION, false);
        boolean fixed = (notification == btn);
        if (fixed) {
            btn = true;
            notification = false;
        }
        notificationSwitch.setChecked(notification);
        btnSwitch.setChecked(btn);
        soundSwitch.setChecked(prefs.getBoolean(KEY_SOUND, false));
        if (fixed) savePrefs();

        // Décocher une source coche l'autre, et inversement : il y en a toujours exactement une d'active.
        notificationSwitch.setOnCheckedChangeListener(
                (buttonView, isChecked) -> onCaptureSourceChanged(btnSwitch, isChecked));
        btnSwitch.setOnCheckedChangeListener(
                (buttonView, isChecked) -> onCaptureSourceChanged(notificationSwitch, isChecked));

        // Listener Son
        soundSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> savePrefs());
    }

    /** Applique l'état inverse à l'autre source de capture, sans relancer son propre listener. */
    private void onCaptureSourceChanged(SwitchMaterial other, boolean isChecked) {
        if (syncingSources) return;
        syncingSources = true;
        other.setChecked(!isChecked);
        syncingSources = false;
        savePrefs();
    }

    private void savePrefs() {
        prefs.edit()
                .putBoolean(KEY_NOTIFICATION, notificationSwitch.isChecked())
                .putBoolean(KEY_BTN, btnSwitch.isChecked())
                .putBoolean(KEY_SOUND, soundSwitch.isChecked())
                .apply();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.toolbar, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();

        // Retour flèche toolbar
        if (id == android.R.id.home) {
            finish();
            return true;
        }

        if (id == R.id.rate_us) {
            new RatingModal(this).openRatingDialog();
            return true;
        } else if (id == R.id.share) {
            new RatingModal(this).shareApp();
            return true;
        }

        return super.onOptionsItemSelected(item);
    }



    private void loadBanner() {
        if (adContainerView == null) return;
        // Le conteneur reste GONE (aucun espace réservé) tant qu'une pub n'est pas réellement
        // chargée : on l'affiche dans onAdLoaded, on le laisse masqué si le chargement échoue.
        adContainerView.setVisibility(View.GONE);
        adView = new AdView(this);
        adView.setAdUnitId(getString(R.string.banner));
        adView.setAdSize(getAdSize());
        adView.setAdListener(new com.google.android.gms.ads.AdListener() {
            @Override
            public void onAdLoaded() {
                adContainerView.setVisibility(View.VISIBLE);
            }

            @Override
            public void onAdFailedToLoad(com.google.android.gms.ads.LoadAdError error) {
                adContainerView.setVisibility(View.GONE);
            }
        });
        adContainerView.removeAllViews();
        adContainerView.addView(adView);
        adView.loadAd(new AdRequest.Builder().build());
    }

    private AdSize getAdSize() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int adWidth = (int) (dm.widthPixels / dm.density);
        return AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(this, adWidth);
    }

    @Override
    protected void onPause() {
        if (adView != null) adView.pause();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (adView != null) adView.resume();
        // Consomme la navigation aller depuis MainActivity (click « Settings »).
        InterstitialAdManager.getInstance().showOnNavigationEntry(this);
    }

    @Override
    protected void onDestroy() {
        if (adView != null) {
            adView.destroy();
            adView = null;
        }
        super.onDestroy();
    }

}