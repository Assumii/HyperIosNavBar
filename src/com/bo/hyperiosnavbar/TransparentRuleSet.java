package com.bo.hyperiosnavbar;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure, immutable package/Activity rule &amp; inset-size resolver for {@code InsetsPolicy}
 * (Plan B + C Fusion: portrait 32px compact safe area + landscape/whitelist 0px transparent +
 * blacklist fallback to native 65px safe area).
 *
 * <p>Return contract of {@link #resolveTargetInsetPx(String, String, boolean)}:
 * <ul>
 *   <li>{@code -1} - do not touch {@code TYPE_NAVIGATION_BARS} (keep stock 65px safe area)</li>
 *   <li>{@code 0} - strip {@code TYPE_NAVIGATION_BARS} to 0px (true transparent, suppress scrim)</li>
 *   <li>{@code 1} - shrink {@code TYPE_NAVIGATION_BARS} to 1px edge-anchored (compat transparent, suppress scrim)</li>
 *   <li>{@code >= 2} (e.g. {@code 32}) - shrink {@code TYPE_NAVIGATION_BARS} to compact safe area
 *       while preserving stock {@code FORCE_CONSUMING} flags so {@code DecorView} reserves a slim
 *       non-overlapping margin and {@code NavigationBarImmersiveController} ({@code sf_sampling_mode=-1})
 *       seamlessly extends bottom bar color or auto-triggers {@code ForceImmersive} on tab-less WebViews</li>
 * </ul>
 */
final class TransparentRuleSet {
    static final int DEFAULT_PORTRAIT_COMPACT_PX = 32;
    static final int DEFAULT_LANDSCAPE_INSET_PX = 0;
    static final int MAX_CUSTOM_INSET_PX = 160;

    static final String WHITELIST_PRESET_SPEC =
            "!portrait,land=0px,"
                    + "0px:com.android.chrome,"
                    + "0px:gov.pianzong.androidnga,"
                    + "!gov.pianzong.androidnga/com.donews.nga.activitys.MainActivity";

    static final String DEFAULT_SPEC =
            "port=" + DEFAULT_PORTRAIT_COMPACT_PX + "px,land=" + DEFAULT_LANDSCAPE_INSET_PX + "px,"
                    + "0px:com.android.chrome,"
                    + "0px:gov.pianzong.androidnga,"
                    + "compact:gov.pianzong.androidnga/com.donews.nga.activitys.MainActivity";

    private static final String TOKEN_ALL = "all";
    private static final String TOKEN_PORTRAIT = "portrait";
    private static final String TOKEN_LANDSCAPE = "landscape";
    private static final String TOKEN_WHITELIST = "whitelist";
    private static final String TOKEN_FUSION = "fusion";
    private static final String TOKEN_DEFAULT = "default";

    static final TransparentRuleSet EMPTY = new TransparentRuleSet(
            Collections.emptySet(),
            Collections.emptySet(),
            Collections.emptySet(),
            Collections.emptySet(),
            Collections.emptySet(),
            Collections.emptySet(),
            Collections.emptySet(),
            Collections.emptyMap(),
            Collections.emptyMap(),
            -1,
            -1,
            0,
            "none");

    static final TransparentRuleSet DEFAULT = parseSpec(DEFAULT_SPEC);

    private final Set<String> mIncludePackages;
    private final Set<String> mExcludePackages;
    private final Set<String> mIncludeActivities; // canonical "pkg/fullClassName"
    private final Set<String> mExcludeActivities; // canonical "pkg/fullClassName" -> returns -1
    private final Set<String> mCompactActivities; // canonical "pkg/fullClassName" -> follows orientation default
    private final Set<String> mPackagesWithExcludedActivities;
    private final Set<String> mPackagesWithCompactActivities;
    private final Map<String, Integer> mPackageInsetPxOverrides;
    private final Map<String, Integer> mActivityInsetPxOverrides;
    private final int mPortraitInsetPx;  // -1 = stock 65px, 0 = 0px, 1 = 1px, >=2 = compact px
    private final int mLandscapeInsetPx; // -1 = stock 65px, 0 = 0px, 1 = 1px, >=2 = compact px
    private final int mZeroInsetPx;      // 0 or 1 for bare package/Activity transparent inclusions
    private final String mDescription;

    private TransparentRuleSet(
            Set<String> includePackages,
            Set<String> excludePackages,
            Set<String> includeActivities,
            Set<String> excludeActivities,
            Set<String> compactActivities,
            Set<String> packagesWithExcludedActivities,
            Set<String> packagesWithCompactActivities,
            Map<String, Integer> packageInsetPxOverrides,
            Map<String, Integer> activityInsetPxOverrides,
            int portraitInsetPx,
            int landscapeInsetPx,
            int zeroInsetPx,
            String description) {
        mIncludePackages = includePackages;
        mExcludePackages = excludePackages;
        mIncludeActivities = includeActivities;
        mExcludeActivities = excludeActivities;
        mCompactActivities = compactActivities;
        mPackagesWithExcludedActivities = packagesWithExcludedActivities;
        mPackagesWithCompactActivities = packagesWithCompactActivities;
        mPackageInsetPxOverrides = packageInsetPxOverrides;
        mActivityInsetPxOverrides = activityInsetPxOverrides;
        mPortraitInsetPx = portraitInsetPx;
        mLandscapeInsetPx = landscapeInsetPx;
        mZeroInsetPx = zeroInsetPx;
        mDescription = description;
    }

    static TransparentRuleSet fromSettingValue(String raw) {
        if (raw == null) return DEFAULT;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()
                || TOKEN_DEFAULT.equalsIgnoreCase(trimmed)
                || TOKEN_FUSION.equalsIgnoreCase(trimmed)) {
            return DEFAULT;
        }
        if ("none".equalsIgnoreCase(trimmed) || "off".equalsIgnoreCase(trimmed)) {
            return EMPTY;
        }
        if (trimmed.startsWith("+")) {
            String extra = trimmed.substring(1).trim();
            if (extra.isEmpty()) return DEFAULT;
            return parseSpec(DEFAULT_SPEC + "," + extra);
        }
        return parseSpec(trimmed);
    }

    static TransparentRuleSet parseSpec(String spec) {
        if (spec == null || spec.trim().isEmpty()) return EMPTY;
        Set<String> incPkg = new HashSet<>();
        Set<String> excPkg = new HashSet<>();
        Set<String> incAct = new HashSet<>();
        Set<String> excAct = new HashSet<>();
        Set<String> cmpAct = new HashSet<>();
        Map<String, Integer> pkgPx = new HashMap<>();
        Map<String, Integer> actPx = new HashMap<>();

        int portraitPx = -1;
        int landscapePx = DEFAULT_LANDSCAPE_INSET_PX;
        int zeroInsetPx = 0;
        boolean sawValidToken = false;

        String[] tokens = spec.split("[,;\\r\\n]+");
        for (String rawTok : tokens) {
            String tok = rawTok.trim();
            if (tok.isEmpty() || tok.startsWith("#")) continue;

            String lower = tok.toLowerCase(Locale.ROOT);
            if (TOKEN_FUSION.equals(lower) || TOKEN_DEFAULT.equals(lower)) {
                portraitPx = DEFAULT_PORTRAIT_COMPACT_PX;
                landscapePx = DEFAULT_LANDSCAPE_INSET_PX;
                applyTargetInclusionAndPx("com.android.chrome", 0, incPkg, excPkg, incAct, excAct, cmpAct, pkgPx, actPx);
                applyTargetInclusionAndPx("gov.pianzong.androidnga", 0, incPkg, excPkg, incAct, excAct, cmpAct, pkgPx, actPx);
                applyCompactTarget("gov.pianzong.androidnga/com.donews.nga.activitys.MainActivity",
                        incAct, excAct, cmpAct, actPx);
                sawValidToken = true;
                continue;
            }
            if (TOKEN_WHITELIST.equals(lower)) {
                portraitPx = -1;
                landscapePx = DEFAULT_LANDSCAPE_INSET_PX;
                applyTargetInclusionAndPx("com.android.chrome", 0, incPkg, excPkg, incAct, excAct, cmpAct, pkgPx, actPx);
                applyTargetInclusionAndPx("gov.pianzong.androidnga", 0, incPkg, excPkg, incAct, excAct, cmpAct, pkgPx, actPx);
                String ngaMain = "gov.pianzong.androidnga/com.donews.nga.activitys.MainActivity";
                excAct.add(ngaMain);
                incAct.remove(ngaMain);
                cmpAct.remove(ngaMain);
                actPx.remove(ngaMain);
                sawValidToken = true;
                continue;
            }
            if (lower.startsWith("compact:")) {
                String target = tok.substring("compact:".length()).trim();
                if (applyCompactTarget(target, incAct, excAct, cmpAct, actPx)) {
                    sawValidToken = true;
                }
                continue;
            }
            if (lower.startsWith("port=") || lower.startsWith("portrait=")) {
                String valStr = lower.substring(lower.indexOf('=') + 1).trim();
                Integer parsed = parseOrientationPxValue(valStr);
                if (parsed != null) {
                    portraitPx = parsed;
                    sawValidToken = true;
                }
                continue;
            }
            if (lower.startsWith("land=") || lower.startsWith("landscape=")) {
                String valStr = lower.substring(lower.indexOf('=') + 1).trim();
                Integer parsed = parseOrientationPxValue(valStr);
                if (parsed != null) {
                    landscapePx = parsed;
                    sawValidToken = true;
                }
                continue;
            }
            if (lower.startsWith("inset=")) {
                Integer px = parseNonNegativePx(lower.substring("inset=".length()).trim());
                if (px != null) {
                    if (px <= 1) {
                        zeroInsetPx = px;
                        if (portraitPx == 0 || portraitPx == 1) portraitPx = px;
                        if (landscapePx == 0 || landscapePx == 1) landscapePx = px;
                    } else {
                        portraitPx = px;
                    }
                    sawValidToken = true;
                }
                continue;
            }

            // Check "<N>px:<target>" per-package / per-Activity pixel override
            int colonIdx = lower.indexOf(':');
            if (colonIdx > 0 && lower.substring(0, colonIdx).endsWith("px")) {
                Integer px = parseNonNegativePx(lower.substring(0, colonIdx));
                String target = tok.substring(colonIdx + 1).trim();
                if (px != null && applyTargetInclusionAndPx(
                        target, px, incPkg, excPkg, incAct, excAct, cmpAct, pkgPx, actPx)) {
                    sawValidToken = true;
                    continue;
                }
            }

            // Check bare "<N>px" token (e.g. "0px", "1px", "28px", "32px", "36px")
            if (lower.endsWith("px") && colonIdx < 0 && lower.indexOf('/') < 0) {
                Integer px = parseNonNegativePx(lower);
                if (px != null) {
                    if (px <= 1) {
                        zeroInsetPx = px;
                        if (portraitPx == 0 || portraitPx == 1) portraitPx = px;
                        if (landscapePx == 0 || landscapePx == 1) landscapePx = px;
                    } else {
                        portraitPx = px;
                    }
                    sawValidToken = true;
                    continue;
                }
            }

            boolean exclude = false;
            if (tok.startsWith("!")) {
                exclude = true;
                tok = tok.substring(1).trim();
            }
            if (tok.isEmpty()) continue;

            String tokLower = tok.toLowerCase(Locale.ROOT);
            if (TOKEN_ALL.equals(tokLower)) {
                portraitPx = exclude ? -1 : zeroInsetPx;
                landscapePx = exclude ? -1 : zeroInsetPx;
                sawValidToken = true;
                continue;
            }
            if (TOKEN_PORTRAIT.equals(tokLower)) {
                portraitPx = exclude ? -1 : zeroInsetPx;
                sawValidToken = true;
                continue;
            }
            if (TOKEN_LANDSCAPE.equals(tokLower)) {
                landscapePx = exclude ? -1 : zeroInsetPx;
                sawValidToken = true;
                continue;
            }

            int slash = tok.indexOf('/');
            if (slash < 0) {
                sawValidToken = true;
                if (exclude) {
                    excPkg.add(tok);
                    incPkg.remove(tok);
                    pkgPx.remove(tok);
                    String prefix = tok + "/";
                    incAct.removeIf(k -> k.startsWith(prefix));
                    cmpAct.removeIf(k -> k.startsWith(prefix));
                    actPx.keySet().removeIf(k -> k.startsWith(prefix));
                } else {
                    incPkg.add(tok);
                    excPkg.remove(tok);
                    pkgPx.remove(tok);
                }
            } else {
                String pkg = tok.substring(0, slash).trim();
                String cls = normalizeClassName(pkg, tok.substring(slash + 1).trim());
                if (pkg.isEmpty() || cls == null || cls.isEmpty()) continue;
                sawValidToken = true;
                String key = pkg + "/" + cls;
                if (exclude) {
                    excAct.add(key);
                    incAct.remove(key);
                    cmpAct.remove(key);
                    actPx.remove(key);
                } else {
                    incAct.add(key);
                    excAct.remove(key);
                    cmpAct.remove(key);
                    actPx.remove(key);
                }
            }
        }

        if (!sawValidToken || (portraitPx < 0 && landscapePx < 0 && incPkg.isEmpty() && incAct.isEmpty())) {
            return EMPTY;
        }

        Set<String> pkgsWithExcAct = new HashSet<>();
        for (String key : excAct) {
            int slash = key.indexOf('/');
            if (slash > 0) pkgsWithExcAct.add(key.substring(0, slash));
        }

        Set<String> pkgsWithCmpAct = new HashSet<>();
        for (String key : cmpAct) {
            int slash = key.indexOf('/');
            if (slash > 0) pkgsWithCmpAct.add(key.substring(0, slash));
        }
        for (Map.Entry<String, Integer> e : actPx.entrySet()) {
            if (e.getValue() != null && e.getValue() >= 2) {
                int slash = e.getKey().indexOf('/');
                if (slash > 0) pkgsWithCmpAct.add(e.getKey().substring(0, slash));
            }
        }

        String desc = "port=" + formatPx(portraitPx)
                + " land=" + formatPx(landscapePx)
                + " zero=" + zeroInsetPx + "px"
                + " incPkg=" + incPkg.size()
                + " incAct=" + incAct.size()
                + " cmpAct=" + cmpAct.size()
                + " excPkg=" + excPkg.size()
                + " excAct=" + excAct.size();
        return new TransparentRuleSet(
                Collections.unmodifiableSet(incPkg),
                Collections.unmodifiableSet(excPkg),
                Collections.unmodifiableSet(incAct),
                Collections.unmodifiableSet(excAct),
                Collections.unmodifiableSet(cmpAct),
                Collections.unmodifiableSet(pkgsWithExcAct),
                Collections.unmodifiableSet(pkgsWithCmpAct),
                Collections.unmodifiableMap(pkgPx),
                Collections.unmodifiableMap(actPx),
                portraitPx,
                landscapePx,
                zeroInsetPx,
                desc);
    }

    private static String formatPx(int px) {
        return px < 0 ? "stock" : (px + "px");
    }

    private static Integer parseOrientationPxValue(String valStr) {
        if (valStr == null || valStr.isEmpty()) return null;
        if ("off".equals(valStr) || "none".equals(valStr) || "stock".equals(valStr) || "false".equals(valStr)) {
            return -1;
        }
        if ("on".equals(valStr) || "true".equals(valStr)) {
            return 0;
        }
        if ("compact".equals(valStr)) {
            return DEFAULT_PORTRAIT_COMPACT_PX;
        }
        return parseNonNegativePx(valStr);
    }

    private static Integer parseNonNegativePx(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.endsWith("px")) {
            s = s.substring(0, s.length() - 2).trim();
        }
        if (s.isEmpty()) return null;
        try {
            int v = Integer.parseInt(s);
            if (v < 0) return -1;
            return Math.min(v, MAX_CUSTOM_INSET_PX);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static boolean applyCompactTarget(
            String target,
            Set<String> incAct,
            Set<String> excAct,
            Set<String> cmpAct,
            Map<String, Integer> actPx) {
        if (target == null || target.isEmpty()) return false;
        int slash = target.indexOf('/');
        if (slash <= 0 || slash >= target.length() - 1) return false;
        String pkg = target.substring(0, slash).trim();
        String cls = normalizeClassName(pkg, target.substring(slash + 1).trim());
        if (pkg.isEmpty() || cls == null || cls.isEmpty()) return false;
        String key = pkg + "/" + cls;
        cmpAct.add(key);
        incAct.remove(key);
        excAct.remove(key);
        actPx.remove(key);
        return true;
    }

    private static boolean applyTargetInclusionAndPx(
            String target,
            int px,
            Set<String> incPkg,
            Set<String> excPkg,
            Set<String> incAct,
            Set<String> excAct,
            Set<String> cmpAct,
            Map<String, Integer> pkgPx,
            Map<String, Integer> actPx) {
        if (target == null || target.isEmpty()) return false;
        int slash = target.indexOf('/');
        if (slash < 0) {
            incPkg.add(target);
            excPkg.remove(target);
            pkgPx.put(target, px);
            return true;
        }
        String pkg = target.substring(0, slash).trim();
        String cls = normalizeClassName(pkg, target.substring(slash + 1).trim());
        if (pkg.isEmpty() || cls == null || cls.isEmpty()) return false;
        String key = pkg + "/" + cls;
        incAct.add(key);
        excAct.remove(key);
        cmpAct.remove(key);
        actPx.put(key, px);
        return true;
    }

    static String normalizeClassName(String pkg, String rawClass) {
        if (rawClass == null) return null;
        String cls = rawClass.trim();
        if (cls.isEmpty()) return null;
        if (cls.startsWith(".") && pkg != null && !pkg.isEmpty()) {
            return pkg + cls;
        }
        return cls;
    }

    /**
     * Parses a window title like {@code pkg/className} when {@code ActivityRecord} is absent.
     * Returns null if the title does not look like a component name for {@code expectedPkg}.
     */
    static String extractClassNameFromTitle(String expectedPkg, CharSequence title) {
        if (expectedPkg == null || expectedPkg.isEmpty() || title == null) return null;
        String s = title.toString().trim();
        int slash = s.indexOf('/');
        if (slash <= 0 || slash >= s.length() - 1) return null;
        String titlePkg = s.substring(0, slash).trim();
        if (!expectedPkg.equals(titlePkg)) return null;
        String rawCls = s.substring(slash + 1).trim();
        if (rawCls.indexOf(' ') >= 0) return null;
        return normalizeClassName(expectedPkg, rawCls);
    }

    boolean isEmpty() {
        return mPortraitInsetPx < 0 && mIncludePackages.isEmpty() && mIncludeActivities.isEmpty();
    }

    boolean isPortraitDefaultEnabled() {
        return mPortraitInsetPx >= 0;
    }

    boolean isLandscapeDefaultEnabled() {
        return mLandscapeInsetPx >= 0;
    }

    int getPortraitInsetPx() {
        return mPortraitInsetPx;
    }

    int getLandscapeInsetPx() {
        return mLandscapeInsetPx;
    }

    int getDefaultInsetPx() {
        return mZeroInsetPx;
    }

    boolean isDisabled() {
        return mPortraitInsetPx < 0
                && mLandscapeInsetPx < 0
                && mIncludePackages.isEmpty()
                && mIncludeActivities.isEmpty();
    }

    String describe() {
        return mDescription;
    }

    boolean matches(String pkg, String rawClassName) {
        return resolveTargetInsetPx(pkg, rawClassName, false) >= 0;
    }

    boolean matchesForOrientation(String pkg, String rawClassName, boolean isLandscape) {
        return resolveTargetInsetPx(pkg, rawClassName, isLandscape) >= 0;
    }

    /**
     * Resolves target navigationBar inset height in pixels:
     * <ul>
     *   <li>{@code -1}: keep stock 65px safe area untouched</li>
     *   <li>{@code 0} or {@code 1}: true/1px-compat transparent bottom</li>
     *   <li>{@code >= 2}: compact safe area in px (default portrait {@code 32px})</li>
     * </ul>
     */
    int resolveTargetInsetPx(String pkg, String rawClassName, boolean isLandscape) {
        if (pkg == null || pkg.isEmpty() || isDisabled()) return -1;
        int orientationDefaultPx = isLandscape ? mLandscapeInsetPx : mPortraitInsetPx;
        String cls = normalizeClassName(pkg, rawClassName);

        if (cls != null) {
            String key = pkg + "/" + cls;
            if (mExcludeActivities.contains(key)) return -1;
            if (mCompactActivities.contains(key)) return orientationDefaultPx;
            if (mIncludeActivities.contains(key)) {
                return resolveExplicitPx(pkg, key, isLandscape, orientationDefaultPx);
            }
            if (mExcludePackages.contains(pkg)) return -1;
            if (mIncludePackages.contains(pkg)) {
                return resolveExplicitPx(pkg, null, isLandscape, orientationDefaultPx);
            }
            return orientationDefaultPx;
        }

        // Unknown activity class (e.g. floating dialog without ActivityRecord):
        if (mExcludePackages.contains(pkg)) return -1;
        if (mPackagesWithExcludedActivities.contains(pkg)) return -1;
        if (mPackagesWithCompactActivities.contains(pkg)) return orientationDefaultPx;
        if (mIncludePackages.contains(pkg)) {
            return resolveExplicitPx(pkg, null, isLandscape, orientationDefaultPx);
        }
        return orientationDefaultPx;
    }

    private int resolveExplicitPx(String pkg, String activityKey, boolean isLandscape, int orientationDefaultPx) {
        Integer explicit = null;
        if (activityKey != null) {
            explicit = mActivityInsetPxOverrides.get(activityKey);
        }
        if (explicit == null) {
            explicit = mPackageInsetPxOverrides.get(pkg);
        }
        int px = explicit != null ? explicit : mZeroInsetPx;
        // In landscape, if landscape default is 0px/1px true transparent, do not leave a >=2px
        // portrait compact bar at the bottom unless landscape itself is configured >=2px.
        if (isLandscape && px >= 2 && orientationDefaultPx >= 0 && orientationDefaultPx <= 1) {
            return orientationDefaultPx;
        }
        return px;
    }
}
