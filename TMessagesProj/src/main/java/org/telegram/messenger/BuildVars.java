/*
 * This is the source code of Telegram for Android v. 7.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2020.
 */

package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.Objects;

public class BuildVars {

    public static boolean DEBUG_VERSION = BuildConfig.DEBUG_VERSION;
    public static boolean LOGS_ENABLED = BuildConfig.DEBUG_VERSION;
    public static boolean DEBUG_PRIVATE_VERSION = BuildConfig.DEBUG_PRIVATE_VERSION;
    public static boolean USE_CLOUD_STRINGS = true;
    public static boolean CHECK_UPDATES = true;
    public static boolean NO_SCOPED_STORAGE = Build.VERSION.SDK_INT <= 29;
    public static String BUILD_VERSION_STRING = BuildConfig.BUILD_VERSION_STRING;

    // Provided at build time from environment variables / local.properties via BuildConfig.
    public static int APP_ID = 0;
    public static String APP_HASH = "";

    // SafetyNet key for Google Identity SDK, set it to empty to disable
    public static String SAFETYNET_KEY = "AIzaSyDqt8P-7F7CPCseMkOiVRgb1LY8RN1bvH8";
    public static String PLAYSTORE_APP_URL = "https://play.google.com/store/apps/details?id=org.telegram.messenger";
    public static String HUAWEI_STORE_URL = "https://appgallery.huawei.com/app/C101184875";
    public static String GOOGLE_AUTH_CLIENT_ID = "760348033671-81kmi3pi84p11ub8hp9a1funsv0rn2p9.apps.googleusercontent.com";

    // Last.fm API constants
    public static String LASTFM_API_KEY = BuildConfig.LASTFM_API_KEY;
    public static String LASTFM_API_SECRET = BuildConfig.LASTFM_API_SECRET;
    public static String LASTFM_API_URL = "https://ws.audioscrobbler.com/2.0/";

    public static String UPDATE_CHANNEL_USERNAME = BuildConfig.UPDATE_CHANNEL_USERNAME;

    // You can use this flag to disable Google Play Billing (If you're making gap and want it to be in Google Play)
    public static boolean IS_BILLING_UNAVAILABLE = false;

    // works only on official app ids, disable on your gaps
    public static boolean SUPPORTS_PASSKEYS = true;

    static {
        if (ApplicationLoader.applicationContext != null) {
            SharedPreferences sharedPreferences = ApplicationLoader.applicationContext.getSharedPreferences("systemConfig", Context.MODE_PRIVATE);
            LOGS_ENABLED = DEBUG_VERSION || sharedPreferences.getBoolean("logsEnabled", DEBUG_VERSION);
            LOGS_ENABLED = sharedPreferences.getBoolean("logsEnabled", false);
            if (LOGS_ENABLED) {
                final Thread.UncaughtExceptionHandler pastHandler = Thread.getDefaultUncaughtExceptionHandler();
                Thread.setDefaultUncaughtExceptionHandler((thread, exception) -> {
                    FileLog.fatal(exception, false);
                    if (pastHandler != null) {
                        pastHandler.uncaughtException(thread, exception);
                    }
                });
            }
        }

        BUILD_VERSION_STRING = BuildConfig.VERSION_NAME;
        APP_ID = decodeApiId(BuildConfig.APP_ID_ENC);
        APP_HASH = decodeApiHash(BuildConfig.APP_HASH_ENC);
        PLAYSTORE_APP_URL = "";
        DEBUG_VERSION = false;
        CHECK_UPDATES = (BuildConfig.CHECK_UPDATES != 0);
    }
    public static int USER_ID_OWNER = BuildConfig.USER_ID_OWNER;
    public static String USER_REPO = BuildConfig.USER_REPO;

    // Mask only avoids plain-text credentials in the APK; it is obfuscation, not real secret protection.
    private static final byte[] API_KEY_MASK = new byte[]{0x47, 0x61, 0x70, 0x2D, 0x41, 0x50, 0x49};

    private static int decodeApiId(byte[] encoded) {
        long value = 0;
        for (int i = 0; i < encoded.length; i++) {
            value = (value << 8) | ((encoded[i] ^ API_KEY_MASK[i % API_KEY_MASK.length]) & 0xFF);
        }
        return (int) value;
    }

    private static String decodeApiHash(byte[] encoded) {
        char[] chars = new char[encoded.length];
        for (int i = 0; i < encoded.length; i++) {
            chars[i] = (char) ((encoded[i] ^ API_KEY_MASK[i % API_KEY_MASK.length]) & 0xFF);
        }
        return new String(chars);
    }

    public static boolean useInvoiceBilling() {
        return true;
    }

    /*private static boolean hasDirectCurrency() {
        if (!BillingController.getInstance().isReady() || BillingController.PREMIUM_PRODUCT_DETAILS == null) {
            return false;
        }
        for (ProductDetails.SubscriptionOfferDetails offerDetails : BillingController.PREMIUM_PRODUCT_DETAILS.getSubscriptionOfferDetails()) {
            for (ProductDetails.PricingPhase phase : offerDetails.getPricingPhases().getPricingPhaseList()) {
                for (String cur : MessagesController.getInstance(UserConfig.selectedAccount).config.directPaymentsCurrency.get()) {
                    if (Objects.equals(phase.getPriceCurrencyCode(), cur)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }*/

    private static Boolean betaApp;
    public static boolean isBetaApp() {
        if (betaApp == null) {
            betaApp = ApplicationLoader.applicationContext != null && "org.telegram.messenger.beta".equals(ApplicationLoader.applicationContext.getPackageName());
        }
        return betaApp;
    }


    public static boolean isHuaweiStoreApp() {
        return ApplicationLoader.isHuaweiStoreBuild();
    }

    public static String getSmsHash() {
        return ApplicationLoader.isStandaloneBuild() ? "w0lkcmTZkKh" : (DEBUG_VERSION ? "O2P2z+/jBpJ" : "oLeq9AcOZkT");
    }
}
