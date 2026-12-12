package com.screenshot_capture.screenshot_photo;

import android.app.ActivityManager;
import android.content.Context;

/**
 * Classification du device par capacité, utilisée pour durcir le gating ads.
 *
 * Sur les devices « low-end » (1-2 GB RAM, Android Go, CPU lent) les plein écran publicitaires
 * (App Open warm resume, interstitiel) génèrent un CTR 3-5× plus élevé que la moyenne du compte :
 * CPU lent → transitions ralenties → l'utilisateur tape plusieurs fois, et le tap réflexe tombe
 * pile au moment où l'ad apparaît. Ces clics accidentels polluent l'IVT du compte entier (Google
 * invalide les clics globalement, pas device par device). On choisit donc de ne plus servir
 * d'interstitiel ni d'App Open warm à ces devices.
 *
 * Les bannières et le cold-start App Open restent actifs : CTR faible, revenu stable.
 */
public final class DeviceClass {

    // 2 GB couvre les devices Android Go et les ROM anciennes qui déclarent 1.5-2 GB mais rament
    // en pratique. À 1 GB on raterait trop de devices à problèmes.
    private static final long LOW_RAM_THRESHOLD_BYTES = 2L * 1024 * 1024 * 1024;

    // La RAM d'un device ne change pas pendant la vie du process : on calcule une fois, on garde.
    private static volatile Boolean cached;

    private DeviceClass() {}

    public static boolean isLowEnd(Context context) {
        Boolean c = cached;
        if (c != null) return c;
        boolean low = compute(context);
        cached = low;
        return low;
    }

    private static boolean compute(Context context) {
        if (context == null) return false;
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return false;

            // Signal 1 : l'OEM a flaggé le device comme bas de gamme (Android Go, config ROM).
            if (am.isLowRamDevice()) return true;

            // Signal 2 : RAM totale sous le seuil. Capte les devices mal étiquetés par l'OEM.
            ActivityManager.MemoryInfo mem = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mem);
            return mem.totalMem < LOW_RAM_THRESHOLD_BYTES;
        } catch (Exception e) {
            return false;
        }
    }
}
