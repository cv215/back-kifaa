package com.kifaa.payment.provider;

import java.util.Map;

/**
 * Codes USSD des opérateurs camerounais : à composer sur le téléphone du payeur quand la demande de confirmation
 * Mobile Money n'apparaît pas à l'écran (le client valide alors le paiement en attente dans le menu de son opérateur).
 */
public final class UssdCodes {

    private static final Map<String, String> CODES = Map.of("MTN_MOMO", "*126#", "ORANGE_MONEY", "#150*50#");

    private UssdCodes() {
    }

    /** Code de l'opérateur du moyen de paiement ; null pour un moyen sans téléphone. */
    public static String forMethod(String method) {
        return method == null ? null : CODES.get(method);
    }
}
