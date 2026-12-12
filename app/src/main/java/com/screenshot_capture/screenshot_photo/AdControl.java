package com.screenshot_capture.screenshot_photo;

/**
 * Coordination inter-formats (App Open ↔ Interstitiel).
 *
 * Chaque gestionnaire applique son propre plafond temporel strict :
 *   · App Open    : 1 impression / 1 heure
 *   · Interstitial: 1 impression / 3 minutes
 *
 * En plus de ces plafonds propres, on bloque un enchaînement « A finit → B tombe aussitôt » via
 * {@link #CROSS_FORMAT_COOLDOWN} + {@link #lastAppOpenShowTime} / {@link #lastGlobalAdShowTime}.
 */
public class AdControl {
    // Dernier plein écran affiché, tous formats confondus (interstitial / App Open).
    // L'App Open lit ce champ pour ne pas tomber juste après un interstitiel.
    public static volatile long lastGlobalAdShowTime = 0;

    // Dernier App Open uniquement. L'interstitiel s'appuie sur ce champ (et non sur
    // lastGlobalAdShowTime) pour son cooldown inter-formats, sinon il se bloquerait lui-même
    // pendant CROSS_FORMAT_COOLDOWN après chacun de ses propres affichages.
    public static volatile long lastAppOpenShowTime = 0;

    // Entre deux plein écran de formats différents (App Open ↔ interstitial).
    // 90 s : laisse digérer le 1er sans bloquer trop longtemps la navigation suivante.
    public static final long CROSS_FORMAT_COOLDOWN = 90 * 1000L;
}
