package com.bo.hyperiosnavbar;

import java.util.Locale;

/**
 * Pure, immutable parser &amp; geometry descriptor for the SystemUI gesture pill
 * ({@code NavigationHandle} &amp; {@code QuickswitchOrientedNavHandle}).
 *
 * <p>Settings.Global key: {@code hyper_ios_navbar_handle_style}
 * <ul>
 *   <li>null / blank / {@code ios} - built-in {@link #DEFAULT} (iOS proportion + low 4dp bottom gap
 *       that sits cleanly beneath unadapted apps' bottom tab labels)</li>
 *   <li>{@code stock} / {@code default} / {@code off} / {@code none} - {@link #STOCK} (restore
 *       Xiaomi SystemUI original dimensions &amp; bottom margin)</li>
 *   <li>comma/semicolon separated {@code key=value} pairs in dp (unspecified keys inherit
 *       {@link #DEFAULT}): {@code width=134,landWidth=178,height=4.0,bottom=4.0}
 *       (aliases: {@code w}, {@code lw}, {@code h}, {@code b}; set {@code width=0} or
 *       {@code landWidth=0} to keep Xiaomi's proportional screen-width ratio)</li>
 * </ul>
 */
final class HandleStyleConfig {
    static final float DEFAULT_WIDTH_DP = 134.0f;
    static final float DEFAULT_LAND_WIDTH_DP = 178.0f;
    static final float DEFAULT_HEIGHT_DP = 4.0f;
    static final float DEFAULT_BOTTOM_DP = 4.0f;

    private static final float MIN_WIDTH_DP = 36.0f;
    private static final float MAX_WIDTH_DP = 360.0f;
    private static final float MAX_LAND_WIDTH_DP = 480.0f;
    private static final float MIN_HEIGHT_DP = 1.5f;
    private static final float MAX_HEIGHT_DP = 12.0f;
    private static final float MIN_BOTTOM_DP = 0.0f;
    private static final float MAX_BOTTOM_DP = 24.0f;

    static final HandleStyleConfig DEFAULT = new HandleStyleConfig(
            true,
            DEFAULT_WIDTH_DP,
            DEFAULT_LAND_WIDTH_DP,
            DEFAULT_HEIGHT_DP,
            DEFAULT_BOTTOM_DP);

    static final HandleStyleConfig STOCK = new HandleStyleConfig(
            false,
            0.0f,
            0.0f,
            DEFAULT_HEIGHT_DP,
            DEFAULT_BOTTOM_DP);

    private final boolean mEnabled;
    private final float mWidthDp;
    private final float mLandWidthDp;
    private final float mHeightDp;
    private final float mBottomDp;
    private final String mDescription;

    private HandleStyleConfig(
            boolean enabled,
            float widthDp,
            float landWidthDp,
            float heightDp,
            float bottomDp) {
        mEnabled = enabled;
        mWidthDp = widthDp;
        mLandWidthDp = landWidthDp;
        mHeightDp = heightDp;
        mBottomDp = bottomDp;
        if (!enabled) {
            mDescription = "stock";
        } else {
            mDescription = "w=" + trimFloat(widthDp)
                    + "dp lw=" + trimFloat(landWidthDp)
                    + "dp h=" + trimFloat(heightDp)
                    + "dp bottom=" + trimFloat(bottomDp) + "dp";
        }
    }

    static HandleStyleConfig fromSettingValue(String raw) {
        if (raw == null) return DEFAULT;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || "ios".equalsIgnoreCase(trimmed)) {
            return DEFAULT;
        }
        if ("stock".equalsIgnoreCase(trimmed)
                || "default".equalsIgnoreCase(trimmed)
                || "off".equalsIgnoreCase(trimmed)
                || "none".equalsIgnoreCase(trimmed)) {
            return STOCK;
        }

        float w = DEFAULT_WIDTH_DP;
        float lw = DEFAULT_LAND_WIDTH_DP;
        float h = DEFAULT_HEIGHT_DP;
        float b = DEFAULT_BOTTOM_DP;
        boolean explicitLandWidth = false;
        boolean explicitWidth = false;
        boolean sawAny = false;

        String[] tokens = trimmed.split("[,;\\r\\n]+");
        for (String rawTok : tokens) {
            String tok = rawTok.trim();
            if (tok.isEmpty() || tok.startsWith("#")) continue;
            if ("stock".equalsIgnoreCase(tok) || "off".equalsIgnoreCase(tok) || "none".equalsIgnoreCase(tok)) {
                return STOCK;
            }
            if ("ios".equalsIgnoreCase(tok)) {
                w = DEFAULT_WIDTH_DP;
                lw = DEFAULT_LAND_WIDTH_DP;
                h = DEFAULT_HEIGHT_DP;
                b = DEFAULT_BOTTOM_DP;
                sawAny = true;
                continue;
            }
            int eq = tok.indexOf('=');
            if (eq <= 0 || eq >= tok.length() - 1) continue;
            String key = tok.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String valStr = tok.substring(eq + 1).trim().toLowerCase(Locale.ROOT);
            if (valStr.endsWith("dp")) {
                valStr = valStr.substring(0, valStr.length() - 2).trim();
            }
            float val;
            try {
                val = Float.parseFloat(valStr);
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (Float.isNaN(val) || Float.isInfinite(val)) continue;

            switch (key) {
                case "w":
                case "width":
                case "length":
                    w = val <= 0.0f ? 0.0f : clamp(val, MIN_WIDTH_DP, MAX_WIDTH_DP);
                    explicitWidth = true;
                    sawAny = true;
                    break;
                case "lw":
                case "landwidth":
                case "land_width":
                    lw = val <= 0.0f ? 0.0f : clamp(val, MIN_WIDTH_DP, MAX_LAND_WIDTH_DP);
                    explicitLandWidth = true;
                    sawAny = true;
                    break;
                case "h":
                case "height":
                case "thickness":
                    h = clamp(val, MIN_HEIGHT_DP, MAX_HEIGHT_DP);
                    sawAny = true;
                    break;
                case "b":
                case "bottom":
                case "gap":
                    b = clamp(val, MIN_BOTTOM_DP, MAX_BOTTOM_DP);
                    sawAny = true;
                    break;
                default:
                    break;
            }
        }

        if (!sawAny) return DEFAULT;
        if (explicitWidth && !explicitLandWidth && w == 0.0f) {
            lw = 0.0f;
        }
        return new HandleStyleConfig(true, w, lw, h, b);
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private static String trimFloat(float v) {
        if (v == (int) v) return Integer.toString((int) v);
        return String.format(Locale.ROOT, "%.1f", v);
    }

    boolean isEnabled() {
        return mEnabled;
    }

    float getWidthDp() {
        return mWidthDp;
    }

    float getLandWidthDp() {
        return mLandWidthDp;
    }

    float getHeightDp() {
        return mHeightDp;
    }

    float getRadiusDp() {
        return mHeightDp * 0.5f;
    }

    float getBottomDp() {
        return mBottomDp;
    }

    String describe() {
        return mDescription;
    }
}
