package com.screenshot_capture.screenshot_photo;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.viewpager2.widget.ViewPager2;

import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.AdSize;
import com.google.android.gms.ads.AdView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class SingleActivity extends AppCompatActivity {

    private ImageButton homeBtn, browseBtn, shareBtn, cropBtn, annotateBtn, deleteBtn;
    private ViewPager2 viewPager;
    private ScreenshotPagerAdapter pagerAdapter;
    private final List<String> mediaList = new ArrayList<>();
    private int currentIndex = 0;
    private String fromList;
    private static final int REQUEST_CROP = 1001;
    private static final int REQUEST_ANNOTATE = 1002;
    private FrameLayout adContainerView;
    private AdView adView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_single);
        adContainerView = findViewById(R.id.ad_view_container);
        loadBanner();

        // Configuration Toolbar
        Toolbar toolbar = findViewById(R.id.toolbar);
        LinearLayout bottomBar = findViewById(R.id.bottomBar);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            toolbar.setPadding(systemBars.left, systemBars.top, systemBars.right, 0);
            bottomBar.setPadding(systemBars.left, 0, systemBars.right, 0);
            adContainerView.setPadding(systemBars.left, 0, systemBars.right, systemBars.bottom);
            return insets;
        });

        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(R.string.shortAppName);
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setDisplayShowHomeEnabled(true);
        }

        // Chargement de la liste des médias pour le swipe
        loadMediaList();

        // Récupération des données de l'Intent
        String imgUriPath = getIntent().getStringExtra("img_uri");
        fromList = getIntent().getStringExtra("fromList");

        if (imgUriPath != null) {
            int idx = mediaList.indexOf(imgUriPath);
            if (idx == -1) {
                // Item pas listé par ScreenshotLoader.loadAll() : typiquement READ_MEDIA_IMAGES
                // pas (encore) accordée, donc la lecture du dossier public « Screenshots » est
                // skippée et la liste peut être vide même après une capture fraîche. On force
                // l'ajout de notre item pour que le pager affiche au moins cette capture →
                // plus de page blanche quand on tape la preview sans avoir donné la perm média.
                mediaList.add(0, imgUriPath);
                currentIndex = 0;
            } else {
                currentIndex = idx;
            }
        }

        // Initialisation des vues
        viewPager = findViewById(R.id.viewPager);
        homeBtn = findViewById(R.id.homeBtn);
        browseBtn = findViewById(R.id.browseBtn);
        shareBtn = findViewById(R.id.shareBtn);
        cropBtn = findViewById(R.id.cropBtn);
        annotateBtn = findViewById(R.id.annotateBtn);
        deleteBtn = findViewById(R.id.deleteBtn);

        // Pager pour le swipe horizontal avec effet de glissement
        pagerAdapter = new ScreenshotPagerAdapter(mediaList);
        viewPager.setAdapter(pagerAdapter);
        viewPager.setCurrentItem(currentIndex, false);
        viewPager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                currentIndex = position;
                updateActionButtons();
            }
        });

        // Listeners des boutons
        homeBtn.setOnClickListener(v -> startActivity(new Intent(this, MainActivity.class)));
        browseBtn.setOnClickListener(v -> startActivity(new Intent(this, ListActivity.class)));
        shareBtn.setOnClickListener(v -> shareImage());
        cropBtn.setOnClickListener(v -> cropImage());
        annotateBtn.setOnClickListener(v -> annotateImage());
        deleteBtn.setOnClickListener(v -> deleteImageDialog());

        // État initial des boutons crop/suppression (masqués pour une capture externe).
        updateActionButtons();
    }

    /** Item courant : chemin de fichier (capture legacy) ou URI content:// (MediaStore). */
    private String getCurrentItem() {
        if (currentIndex >= 0 && currentIndex < mediaList.size()) {
            return mediaList.get(currentIndex);
        }
        return null;
    }

    /** Crop et suppression sont possibles sur les captures dont l'appli est propriétaire. */
    private void updateActionButtons() {
        boolean editable = ScreenshotLoader.isEditable(this, getCurrentItem());
        cropBtn.setVisibility(editable ? View.VISIBLE : View.GONE);
        annotateBtn.setVisibility(editable ? View.VISIBLE : View.GONE);
        deleteBtn.setVisibility(editable ? View.VISIBLE : View.GONE);
    }

    private void loadMediaList() {
        // Fusion des captures MediaStore de l'appli + captures legacy du cache privé
        // + captures externes du dossier « Screenshots » de l'appareil.
        mediaList.clear();
        mediaList.addAll(ScreenshotLoader.loadAll(this));
    }

    private void shareImage() {
        String item = getCurrentItem();
        if (item == null) return;
        try {
            Uri uri;
            if (item.startsWith("content://")) {
                uri = Uri.parse(item);
            } else {
                // Capture legacy : fichier privé → partage via FileProvider.
                File file = new File(item);
                if (!file.exists()) return;
                uri = FileProvider.getUriForFile(this, getPackageName() + ".fileProvider", file);
            }
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("image/*");
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, getString(R.string.shareImg)));
        } catch (Exception e) {
            Toast.makeText(this, "Error sharing image", Toast.LENGTH_SHORT).show();
            Log.e("ShareError", e.getMessage());
        }
    }

    private void cropImage() {
        String item = getCurrentItem();
        if (item == null || !ScreenshotLoader.isEditable(this, item)) return;
        Intent intent = new Intent(this, CropActivity.class);
        intent.putExtra("img_uri", item);
        startActivityForResult(intent, REQUEST_CROP);
    }

    private void annotateImage() {
        String item = getCurrentItem();
        if (item == null || !ScreenshotLoader.isEditable(this, item)) return;
        Intent intent = new Intent(this, AnnotateActivity.class);
        intent.putExtra("img_uri", item);
        startActivityForResult(intent, REQUEST_ANNOTATE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if ((requestCode == REQUEST_CROP || requestCode == REQUEST_ANNOTATE)
                && resultCode == RESULT_OK) {
            // The image was overwritten (crop or annotation) — reload the current page.
            pagerAdapter.notifyItemChanged(currentIndex);
        }
    }

    private void deleteImageDialog() {
        String item = getCurrentItem();
        if (item == null || !ScreenshotLoader.isEditable(this, item)) return;

        new AlertDialog.Builder(this)
                .setTitle(R.string.deleteImage)
                .setMessage(R.string.areYouSure)
                .setPositiveButton(R.string.delete, (dialog, which) -> {
                    boolean deleted;
                    if (item.startsWith("content://")) {
                        try {
                            deleted = getContentResolver().delete(Uri.parse(item), null, null) > 0;
                        } catch (Exception e) {
                            Log.e("DeleteError", "content delete failed", e);
                            deleted = false;
                        }
                    } else {
                        deleted = new File(item).delete();
                    }
                    if (deleted) {
                        Intent intent = new Intent();
                        intent.putExtra("imageDeleted", true);
                        intent.putExtra("deletedImagePath", item);
                        setResult(RESULT_OK, intent);
                        finish();
                    }
                })
                .setNegativeButton(R.string.cancel, (dialog, which) -> dialog.dismiss())
                .show();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.toolbar, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == android.R.id.home) {
            finish();
            return true;
        } else if (id == R.id.rate_us) {
            new RatingModal(this).openRatingDialog();
        } else if (id == R.id.share) {
            new RatingModal(this).shareApp();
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
        // Consomme la navigation aller depuis ListActivity.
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
