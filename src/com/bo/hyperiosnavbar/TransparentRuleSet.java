package com.bo.hyperiosnavbar;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Pure, immutable package/Activity rule matcher for targeted zero-navBar-inset transparent mode.
 *
 * <p>Rule syntax (separated by ',', ';', or newline):
 * <ul>
 *   <li>{@code pkg} - include all Activities in {@code pkg}</li>
 *   <li>{@code pkg/ActivityClass} or {@code pkg/.ShortActivity} - include one Activity</li>
 *   <li>{@code !pkg} - exclude entire package (overrides package inclusion)</li>
 *   <li>{@code !pkg/ActivityClass} or {@code !pkg/.ShortActivity} - exclude one Activity</li>
 * </ul>
 *
 * <p>Settings.Global override semantics ({@code hyper_ios_navbar_transparent_rules}):
 * <ul>
 *   <li>null / blank - use built-in {@link #DEFAULT}</li>
 *   <li>{@code none} / {@code off} - disable all transparent rules ({@link #EMPTY})</li>
 *   <li>prefix {@code +} - start from {@link #DEFAULT} and append/override with listed tokens</li>
 *   <li>otherwise - replace {@link #DEFAULT} with listed tokens</li>
 * </ul>
 */
final class TransparentRuleSet {
    static final String DEFAULT_SPEC =
            "com.android.chrome,"
                    + "gov.pianzong.androidnga,"
                    + "!gov.pianzong.androidnga/com.donews.nga.activitys.MainActivity";

    static final TransparentRuleSet EMPTY = new TransparentRuleSet(
            Collections.emptySet(),
            Collections.emptySet(),
            Collections.emptySet(),
            Collections.emptySet(),
            Collections.emptySet(),
            "none");

    static final TransparentRuleSet DEFAULT = parseSpec(DEFAULT_SPEC);

    private final Set<String> mIncludePackages;
    private final Set<String> mExcludePackages;
    private final Set<String> mIncludeActivities; // canonical "pkg/fullClassName"
    private final Set<String> mExcludeActivities; // canonical "pkg/fullClassName"
    private final Set<String> mPackagesWithActivityExclusions;
    private final String mDescription;

    private TransparentRuleSet(
            Set<String> includePackages,
            Set<String> excludePackages,
            Set<String> includeActivities,
            Set<String> excludeActivities,
            Set<String> packagesWithActivityExclusions,
            String description) {
        mIncludePackages = includePackages;
        mExcludePackages = excludePackages;
        mIncludeActivities = includeActivities;
        mExcludeActivities = excludeActivities;
        mPackagesWithActivityExclusions = packagesWithActivityExclusions;
        mDescription = description;
    }

    static TransparentRuleSet fromSettingValue(String raw) {
        if (raw == null) return DEFAULT;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return DEFAULT;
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

        String[] tokens = spec.split("[,;\\r\\n]+");
        for (String rawTok : tokens) {
            String tok = rawTok.trim();
            if (tok.isEmpty() || tok.startsWith("#")) continue;

            boolean exclude = false;
            if (tok.startsWith("!")) {
                exclude = true;
                tok = tok.substring(1).trim();
            }
            if (tok.isEmpty()) continue;

            int slash = tok.indexOf('/');
            if (slash < 0) {
                if (exclude) {
                    excPkg.add(tok);
                    incPkg.remove(tok);
                    String prefix = tok + "/";
                    incAct.removeIf(k -> k.startsWith(prefix));
                } else {
                    incPkg.add(tok);
                    excPkg.remove(tok);
                }
            } else {
                String pkg = tok.substring(0, slash).trim();
                String cls = normalizeClassName(pkg, tok.substring(slash + 1).trim());
                if (pkg.isEmpty() || cls == null || cls.isEmpty()) continue;
                String key = pkg + "/" + cls;
                if (exclude) {
                    excAct.add(key);
                    incAct.remove(key);
                } else {
                    incAct.add(key);
                    excAct.remove(key);
                }
            }
        }

        if (incPkg.isEmpty() && incAct.isEmpty()) {
            return EMPTY;
        }

        Set<String> pkgsWithActExc = new HashSet<>();
        for (String key : excAct) {
            int slash = key.indexOf('/');
            if (slash > 0) {
                pkgsWithActExc.add(key.substring(0, slash));
            }
        }

        String desc = "incPkg=" + incPkg.size()
                + " incAct=" + incAct.size()
                + " excPkg=" + excPkg.size()
                + " excAct=" + excAct.size();
        return new TransparentRuleSet(
                Collections.unmodifiableSet(incPkg),
                Collections.unmodifiableSet(excPkg),
                Collections.unmodifiableSet(incAct),
                Collections.unmodifiableSet(excAct),
                Collections.unmodifiableSet(pkgsWithActExc),
                desc);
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
        // Reject arbitrary titles containing whitespace
        if (rawCls.indexOf(' ') >= 0) return null;
        return normalizeClassName(expectedPkg, rawCls);
    }

    boolean isEmpty() {
        return mIncludePackages.isEmpty() && mIncludeActivities.isEmpty();
    }

    String describe() {
        return mDescription;
    }

    boolean matches(String pkg, String rawClassName) {
        if (pkg == null || pkg.isEmpty() || isEmpty()) return false;
        String cls = normalizeClassName(pkg, rawClassName);

        if (cls != null) {
            String key = pkg + "/" + cls;
            if (mExcludeActivities.contains(key)) return false;
            if (mIncludeActivities.contains(key)) return true;
            if (mExcludePackages.contains(pkg)) return false;
            return mIncludePackages.contains(pkg);
        }

        // Unknown activity class (e.g. floating dialog without ActivityRecord):
        // never match if the package has exclusions (e.g. NGA excludes MainActivity).
        if (mExcludePackages.contains(pkg)) return false;
        if (mPackagesWithActivityExclusions.contains(pkg)) return false;
        return mIncludePackages.contains(pkg);
    }
}
