package com.bo.hyperiosnavbar;

import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.database.ContentObserver;
import android.graphics.Insets;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.SurfaceControl;
import android.view.WindowInsetsController;
import android.view.WindowManager;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainHook extends XposedModule {
    private static final String TAG = "HyperIosNavBar";
    private static final String VERSION = "v1.9.0";

    private static final String PKG_SYSTEMUI = "com.android.systemui";
    private static final String PKG_HOME = "com.miui.home";

    // system_server Transition constants (verified on HyperOS 4 / Android 17)
    private static final int TRANSIT_FLAG_IS_RECENTS = 0x80;
    private static final int TRANSIT_OPEN = 1;
    private static final int TRANSIT_CLOSE = 2;
    private static final int TRANSIT_TO_FRONT = 3;
    private static final int TRANSIT_TO_BACK = 4;
    private static final int TRANSIT_CHANGE = 6;
    private static final int ACTIVITY_TYPE_STANDARD = 1;
    private static final int ACTIVITY_TYPE_HOME = 2;

    private static final int STATE_STARTED = 1;
    private static final int STATE_PLAYING = 2;

    // SystemUI NavigationBar constants (verified in MiuiSystemUI classes2.dex)
    private static final int NAV_BAR_MODE_GESTURAL = 2;
    private static final int BAR_MODE_SEMI_TRANSPARENT = 1;
    private static final int BAR_MODE_OPAQUE = 4;
    private static final int GESTURAL_TINT_DURATION_MS = 100;
    private static final long SYSUI_LAUNCH_PRETINT_WINDOW_MS = 350L;
    private static final long SYSUI_LUMA_PAUSE_SAFETY_TTL_MS = 2500L;

    // Native HyperOS 4 NBI wildcard rule for Route 1A:
    // - mode=-1 (DEFAULT, preserves 65px safe area, zero text overlap)
    // - sf_sampling_mode=1 (hardware SurfaceFlinger pixel sampling)
    // - dialogMode=1, popupMode=1, appNavColorDisabled=1
    private static final String DEFAULT_SF_ACTIVITY_RULES_JSON =
            "{\"*\":{\"mode\":-1,\"sf_sampling_mode\":1,\"dialogMode\":1,\"popupMode\":1,\"appNavColorDisabled\":1}}";
    private static final int PER_USER_RANGE = 100000;
    private static final int FIRST_APPLICATION_UID = 10000;

    // Targeted transparent zero-inset constants (verified on HyperOS 4 / Android 17)
    private static final String SETTING_TRANSPARENT_RULES = "hyper_ios_navbar_transparent_rules";
    private static final int FIRST_APPLICATION_WINDOW = 1;
    private static final int LAST_SUB_WINDOW = 1999;
    private static final int NAV_BAR_OPACITY_FORCE_TRANSPARENT = 0;
    private static final int INSETS_TYPE_NAVIGATION_BARS = 1 << 1;
    private static final int INSETS_TYPE_IME = 1 << 3;
    private static final int INSETS_FLAG_SUPPRESS_SCRIM = 1;
    private static final int INSETS_FLAG_FORCE_CONSUMING = 4;

    // Tristate for NavigationBar0 WindowToken alpha managed in system_server
    private static final int NAV_ALPHA_UNKNOWN = -1;
    private static final int NAV_ALPHA_VISIBLE = 0;
    private static final int NAV_ALPHA_HIDDEN = 1;

    private volatile ClassLoader mProcessClassLoader;
    private final AtomicBoolean mSystemUiHooksInstalled = new AtomicBoolean(false);
    private final AtomicBoolean mAppHooksInstalled = new AtomicBoolean(false);

    // ---- system_server runtime state ----
    private volatile WeakReference<Object> mAttachedOwner = new WeakReference<>(null);
    private volatile WeakReference<Object> mAttachedTarget = new WeakReference<>(null);
    private volatile int mNavBarAlphaState = NAV_ALPHA_UNKNOWN;
    private volatile TransparentRuleSet mTransparentRules = TransparentRuleSet.DEFAULT;
    private final AtomicBoolean mTransparentObserverStarted = new AtomicBoolean(false);
    private volatile HandlerThread mTransparentRulesThread;
    private volatile ContentObserver mTransparentRulesObserver;
    private volatile Context mTransparentRulesContext;

    // ---- system_server cached reflection handles ----
    private Field fDpNavigationBar;
    private Field fDpFocusedWindow;
    private Field fDpSystemUiControllingWindow;
    private Field fDpNavBarOpacityMode;
    private Field fDpContext;
    private Field fTransFlags;
    private Field fTransRecentsDisplayId;
    private Field fTransController;
    private Field fTransState;
    private Field fTransSyncId;
    private Field fTransTargets;
    private Field fTransStub;
    private Field fChangeInfoContainer;
    private Field fTcNavBarAttached;
    private Field fTcAtm;
    private Field fAtmRootWindowContainer;
    private Field fWsToken;
    private Field fWsAttrs;
    private Field fWsIsImWindow;
    private Field fWsActivityRecord;
    private Field fWtWindowType;
    private Field fArActivityComponent;
    private Field fWcDisplayContent;
    private Field fWcTransitionController;
    private Field fDcWmService;
    private Field fDcIsDefaultDisplay;
    private Field fDcDisplayId;
    private Field fTaskInfoDisplayId;

    private Method mTransStubIsHomeLaunchApp;
    private Method mDcGetDisplayPolicy;
    private Method mDcGetAsyncRotationController;
    private Method mDcGetImeContainer;
    private Method mDcGetPendingTransaction;
    private Method mDpShouldAttachNavBar;
    private Method mDpGetNavigationBar;
    private Method mDpHasSideGestures;
    private Method mRwcGetDisplayContent;
    private Method mWmsScheduleAnimationLocked;
    private Method mWsIsActivityTypeHome;
    private Method mWsSetSurfaceTranslationY;
    private Method mWtCancelAnimation;
    private Method mWtGetPendingTransaction;
    private Method mWtGetSurfaceControl;
    private Method mWtGetParent;
    private Method mWtGetLastLayer;
    private Method mWtAsActivityRecord;
    private Method mWcFromBinder;
    private Method mWcInMultiWindowMode;
    private Method mWcGetSurfaceControl;
    private Method mWcAsTask;
    private Method mWcIsActivityTypeHomeOrRecents;
    private Method mTaskIsVisibleRequested;
    private Method mImeIsVisible;
    private Method mImeGetSurfaceControl;
    private Method mTransSendLumaSampling;
    private Method mInfoGetChanges;
    private Method mChangeGetTaskInfo;
    private Method mChangeGetMode;
    private Method mChangeGetContainer;
    private Method mWctAsBinder;
    private Method mTaskInfoGetActivityType;
    private Method mScTxReparent;
    private Method mScTxShow;
    private Method mScTxSetLayer;
    private Method mScTxSetRelativeLayer;
    private Method mScTxSetAlpha;

    // Cached reflection handles for HyperOS 4 native MiuiNBIController (Route 1A - system_server)
    private Field fNbiContext;
    private Method mNbiHasConfigForPackage;

    // Cached reflection handles for targeted InsetsPolicy transparent mode (Route A - system_server)
    private Field fIpDisplayContent;
    private Field fIpPolicy;
    private Field fSrcInsetsBoundingRects;
    private Constructor<?> cInsetsStateCopy;
    private Constructor<?> cInsetsSourceCopy;
    private Method mIsSourceSize;
    private Method mIsSourceAt;
    private Method mIsAddSource;
    private Method mSrcGetType;
    private Method mSrcGetFrame;
    private Method mSrcGetVisibleFrame;
    private Method mSrcIsVisible;
    private Method mSrcSetFrame;
    private Method mSrcSetVisibleFrame;
    private Method mSrcGetAttachedInsets;
    private Method mSrcSetAttachedInsets;
    private Method mSrcSetBoundingRects;
    private Method mSrcSetFlags;

    // ---- com.android.systemui runtime state & reflection handles ----
    private volatile boolean mLumaSamplingAllowed = true;
    private volatile long mLumaPausedUptimeMs = 0L;
    private volatile String mCurrentSysUiPkg = null;
    private volatile boolean mCurrentSysUiNight = false;
    private volatile long mCurrentAppEntryUptimeMs = 0L;
    private volatile boolean mPreTintLockedForEntry = false;
    private final ConcurrentHashMap<String, Boolean> mLastSettledDarkByPkg = new ConcurrentHashMap<>();

    private Class<?> clsSysUiNavBar;
    private Field fNbtNavBarMode;
    private Field fNbtListeners;
    private Field fNbtLightTransCtrl;
    private Field fNbNavBarTransitions;
    private Field fNbRegionSamplingHelper;
    private Field fNbSamplingBounds;
    private Field fNbNavBarMode;
    private Field fNbContext;
    private Field fLbtcDarkIntensity;
    private Method mBarApplyModeBackground;
    private Method mNbtApplyLightsOut;
    private Method mRshStart;
    private Method mLbtcSetIconsDark;

    // ---- Opt-in App-process E2E bypass & NBI init reflection handles ----
    private Method mDecorGetPhoneWindow;
    private Field fPwEdgeToEdgeEnforced;
    private Method mNbiStubGetInstance;
    private Method mNbiStubIsEnable;
    private Method mNbiStubInit;
    private Field fNbiImplIsEnable;
    private Field fNbiImplActivityRules;
    private Method mNbiImplParseActivityRules;
    private Method mNbiImplRegisterGlobalObservers;

    public MainHook() {
        super();
    }

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        info("module loaded: " + VERSION + " process=" + param.getProcessName()
                + " systemServer=" + param.isSystemServer()
                + " api=" + getApiVersion()
                + " fw=" + getFrameworkName() + " " + getFrameworkVersion());
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        ClassLoader cl = param.getClassLoader();
        mProcessClassLoader = cl;
        info("onSystemServerStarting: installing hooks (" + VERSION + ")");
        installSystemServerHooks(cl);
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        if (param == null || !param.isFirstPackage()) return;
        String pkg = param.getPackageName();
        if (pkg == null || pkg.isEmpty()
                || "android".equals(pkg)
                || "system".equals(pkg)
                || PKG_HOME.equals(pkg)) {
            return;
        }

        ClassLoader cl = param.getDefaultClassLoader();
        if (cl == null) cl = MainHook.class.getClassLoader();

        if (PKG_SYSTEMUI.equals(pkg)) {
            mProcessClassLoader = cl;
            if (mSystemUiHooksInstalled.compareAndSet(false, true)) {
                info("onPackageLoaded: installing SystemUI tint/anti-flash hooks (" + VERSION + ")");
                installSystemUiHooks(cl);
            }
            return;
        }

        ApplicationInfo ai = param.getApplicationInfo();
        if (ai != null) {
            int appId = ai.uid % PER_USER_RANGE;
            if (appId < FIRST_APPLICATION_UID || (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) {
                return;
            }
        }
        mProcessClassLoader = cl;
        if (!mAppHooksInstalled.compareAndSet(false, true)) return;
        info("onPackageLoaded: installing opt-in E2E bypass & NBI init hooks for " + pkg + " (" + VERSION + ")");
        installOptInAppHooks(cl, pkg);
    }

    @Override
    public boolean onHotReloading(HotReloadingParam param) {
        stopTransparentRulesObserver();
        param.setSavedInstanceState(mProcessClassLoader);
        info("onHotReloading: saving ClassLoader");
        return true;
    }

    @Override
    public void onHotReloaded(HotReloadedParam param) {
        String proc = param.getProcessName();
        info("onHotReloaded: " + VERSION + " process=" + proc + " systemServer=" + param.isSystemServer());
        ClassLoader cl = null;
        Object saved = param.getSavedInstanceState();
        if (saved instanceof ClassLoader) {
            cl = (ClassLoader) saved;
        }
        List<XposedInterface.HookHandle> oldHandles = param.getOldHookHandles();
        if (oldHandles != null) {
            for (XposedInterface.HookHandle handle : oldHandles) {
                if (handle == null) continue;
                if (cl == null && handle.getExecutable() != null) {
                    cl = handle.getExecutable().getDeclaringClass().getClassLoader();
                }
                try {
                    handle.unhook();
                } catch (Throwable t) {
                    warn("unhook old handle failed: " + t.getMessage());
                }
            }
        }

        mAttachedOwner.clear();
        mAttachedTarget.clear();
        mNavBarAlphaState = NAV_ALPHA_UNKNOWN;
        stopTransparentRulesObserver();
        mTransparentRules = TransparentRuleSet.DEFAULT;
        mLumaSamplingAllowed = true;
        mLumaPausedUptimeMs = 0L;
        mCurrentSysUiPkg = null;
        mCurrentSysUiNight = false;
        mCurrentAppEntryUptimeMs = 0L;
        mPreTintLockedForEntry = false;

        if (param.isSystemServer()) {
            if (cl != null) {
                mProcessClassLoader = cl;
                installSystemServerHooks(cl);
            } else {
                error("onHotReloaded: unable to recover system_server ClassLoader", null);
            }
        } else if (PKG_SYSTEMUI.equals(proc)) {
            mSystemUiHooksInstalled.set(false);
            ClassLoader uiCl = cl != null ? cl : MainHook.class.getClassLoader();
            mProcessClassLoader = uiCl;
            if (mSystemUiHooksInstalled.compareAndSet(false, true)) {
                installSystemUiHooks(uiCl);
            }
        } else {
            mAppHooksInstalled.set(false);
            ClassLoader appCl = cl != null ? cl : MainHook.class.getClassLoader();
            mProcessClassLoader = appCl;
            if (mAppHooksInstalled.compareAndSet(false, true)) {
                installOptInAppHooks(appCl, proc);
            }
        }
    }

    // ============================================================================================
    // PART 1: system_server hooks (pill follow, parallel launch transfer, hide on Home, native NBI)
    // ============================================================================================

    private void installSystemServerHooks(ClassLoader cl) {
        int ok = 0;
        if (initCoreReflection(cl)) {
            if (hookForceAttachNavBar()) ok++;
            if (hookLaunchAttachNavBar(cl)) ok++;
            if (hookHomeHandleVisibility(cl)) ok++;
            if (hookRestoreNavBarWithoutFade(cl)) ok++;
            ok += hookNativeNbiSfSampling(cl);
            ok += hookTargetedTransparentInsets(cl);
        }
        info("system_server hook installation finished: " + ok + "/8 active");
    }

    private boolean initCoreReflection(ClassLoader cl) {
        try {
            Class<?> clsDisplayPolicy = ReflectUtil.loadClass(cl, "com.android.server.wm.DisplayPolicy");
            Class<?> clsTransition = ReflectUtil.loadClass(cl, "com.android.server.wm.Transition");
            Class<?> clsChangeInfo = ReflectUtil.loadClass(cl, "com.android.server.wm.Transition$ChangeInfo");
            Class<?> clsTransitionController = ReflectUtil.loadClass(cl, "com.android.server.wm.TransitionController");
            Class<?> clsAtm = ReflectUtil.loadClass(cl, "com.android.server.wm.ActivityTaskManagerService");
            Class<?> clsRwc = ReflectUtil.loadClass(cl, "com.android.server.wm.RootWindowContainer");
            Class<?> clsDisplayContent = ReflectUtil.loadClass(cl, "com.android.server.wm.DisplayContent");
            Class<?> clsWms = ReflectUtil.loadClass(cl, "com.android.server.wm.WindowManagerService");
            Class<?> clsWindowState = ReflectUtil.loadClass(cl, "com.android.server.wm.WindowState");
            Class<?> clsWindowToken = ReflectUtil.loadClass(cl, "com.android.server.wm.WindowToken");
            Class<?> clsActivityRecord = ReflectUtil.loadClass(cl, "com.android.server.wm.ActivityRecord");
            Class<?> clsWindowContainer = ReflectUtil.loadClass(cl, "com.android.server.wm.WindowContainer");
            Class<?> clsTask = ReflectUtil.loadClass(cl, "com.android.server.wm.Task");
            Class<?> clsImeContainer = ReflectUtil.loadClass(cl, "com.android.server.wm.ImeContainer");
            Class<?> clsTransitionInfo = ReflectUtil.loadClass(cl, "android.window.TransitionInfo");
            Class<?> clsChange = ReflectUtil.loadClass(cl, "android.window.TransitionInfo$Change");
            Class<?> clsWct = ReflectUtil.loadClass(cl, "android.window.WindowContainerToken");
            Class<?> clsTaskInfo = ReflectUtil.loadClass(cl, "android.app.ActivityManager$RunningTaskInfo");

            fDpNavigationBar = ReflectUtil.findField(clsDisplayPolicy, "mNavigationBar");
            fDpFocusedWindow = ReflectUtil.findField(clsDisplayPolicy, "mFocusedWindow");
            fDpSystemUiControllingWindow = ReflectUtil.findField(clsDisplayPolicy, "mSystemUiControllingWindow");
            fTransFlags = ReflectUtil.findField(clsTransition, "mFlags");
            fTransRecentsDisplayId = ReflectUtil.findField(clsTransition, "mRecentsDisplayId");
            fTransController = ReflectUtil.findField(clsTransition, "mController");
            fTransState = ReflectUtil.findField(clsTransition, "mState");
            fTransSyncId = ReflectUtil.findField(clsTransition, "mSyncId");
            fTransTargets = ReflectUtil.findField(clsTransition, "mTargets");
            try {
                fTransStub = ReflectUtil.findField(clsTransition, "mTransitionStub");
                Class<?> clsTransStub = ReflectUtil.loadClass(cl, "com.android.server.wm.TransitionStub");
                mTransStubIsHomeLaunchApp = ReflectUtil.findMethod(clsTransStub, "isHomeLaunchApp");
            } catch (Throwable t) {
                warn("TransitionStub.isHomeLaunchApp reflection unavailable: " + t.getMessage());
            }
            fChangeInfoContainer = ReflectUtil.findField(clsChangeInfo, "mContainer");
            fTcNavBarAttached = ReflectUtil.findField(clsTransitionController, "mNavigationBarAttachedToApp");
            fTcAtm = ReflectUtil.findField(clsTransitionController, "mAtm");
            fAtmRootWindowContainer = ReflectUtil.findField(clsAtm, "mRootWindowContainer");
            fWsToken = ReflectUtil.findField(clsWindowState, "mToken");
            fWcDisplayContent = ReflectUtil.findField(clsWindowContainer, "mDisplayContent");
            fWcTransitionController = ReflectUtil.findField(clsWindowContainer, "mTransitionController");
            fDcWmService = ReflectUtil.findField(clsDisplayContent, "mWmService");
            fDcIsDefaultDisplay = ReflectUtil.findField(clsDisplayContent, "isDefaultDisplay");
            fDcDisplayId = ReflectUtil.findField(clsDisplayContent, "mDisplayId");
            fTaskInfoDisplayId = ReflectUtil.findField(clsTaskInfo, "displayId");

            mDcGetDisplayPolicy = ReflectUtil.findMethod(clsDisplayContent, "getDisplayPolicy");
            mDcGetAsyncRotationController = ReflectUtil.findMethod(clsDisplayContent, "getAsyncRotationController");
            mDcGetImeContainer = ReflectUtil.findMethod(clsDisplayContent, "getImeContainer");
            mDcGetPendingTransaction = ReflectUtil.findMethod(clsDisplayContent, "getPendingTransaction");
            mDpShouldAttachNavBar = ReflectUtil.findMethod(clsDisplayPolicy, "shouldAttachNavBarToAppDuringTransition");
            mDpGetNavigationBar = ReflectUtil.findMethod(clsDisplayPolicy, "getNavigationBar");
            mRwcGetDisplayContent = ReflectUtil.findMethod(clsRwc, "getDisplayContent", int.class);
            mWmsScheduleAnimationLocked = ReflectUtil.findMethod(clsWms, "scheduleAnimationLocked");
            mWsIsActivityTypeHome = ReflectUtil.findMethod(clsWindowState, "isActivityTypeHome");
            mWsSetSurfaceTranslationY = ReflectUtil.findMethod(clsWindowState, "setSurfaceTranslationY", int.class);
            mWtCancelAnimation = ReflectUtil.findMethod(clsWindowToken, "cancelAnimation");
            mWtGetPendingTransaction = ReflectUtil.findMethod(clsWindowToken, "getPendingTransaction");
            mWtGetSurfaceControl = ReflectUtil.findMethod(clsWindowToken, "getSurfaceControl");
            mWtGetParent = ReflectUtil.findMethod(clsWindowToken, "getParent");
            mWtGetLastLayer = ReflectUtil.findMethod(clsWindowToken, "getLastLayer");
            mWcFromBinder = ReflectUtil.findMethod(clsWindowContainer, "fromBinder", IBinder.class);
            mWcInMultiWindowMode = ReflectUtil.findMethod(clsWindowContainer, "inMultiWindowMode");
            mWcGetSurfaceControl = ReflectUtil.findMethod(clsWindowContainer, "getSurfaceControl");
            mWcAsTask = ReflectUtil.findMethod(clsWindowContainer, "asTask");
            mWcIsActivityTypeHomeOrRecents = ReflectUtil.findMethod(clsWindowContainer, "isActivityTypeHomeOrRecents");
            mTaskIsVisibleRequested = ReflectUtil.findMethod(clsTask, "isVisibleRequested");
            mImeIsVisible = ReflectUtil.findMethod(clsImeContainer, "isVisible");
            mImeGetSurfaceControl = ReflectUtil.findMethod(clsImeContainer, "getSurfaceControl");
            mTransSendLumaSampling = ReflectUtil.findMethod(
                    clsTransition, "sendLumaSamplingEnabledToStatusBarInternal", clsDisplayContent, boolean.class);
            mInfoGetChanges = ReflectUtil.findMethod(clsTransitionInfo, "getChanges");
            mChangeGetTaskInfo = ReflectUtil.findMethod(clsChange, "getTaskInfo");
            mChangeGetMode = ReflectUtil.findMethod(clsChange, "getMode");
            mChangeGetContainer = ReflectUtil.findMethod(clsChange, "getContainer");
            mWctAsBinder = ReflectUtil.findMethod(clsWct, "asBinder");
            mTaskInfoGetActivityType = ReflectUtil.findMethod(clsTaskInfo, "getActivityType");

            Class<?> clsTx = SurfaceControl.Transaction.class;
            mScTxReparent = ReflectUtil.findMethod(clsTx, "reparent", SurfaceControl.class, SurfaceControl.class);
            mScTxShow = ReflectUtil.findMethod(clsTx, "show", SurfaceControl.class);
            mScTxSetLayer = ReflectUtil.findMethod(clsTx, "setLayer", SurfaceControl.class, int.class);
            mScTxSetRelativeLayer = ReflectUtil.findMethod(
                    clsTx, "setRelativeLayer", SurfaceControl.class, SurfaceControl.class, int.class);
            mScTxSetAlpha = ReflectUtil.findMethod(clsTx, "setAlpha", SurfaceControl.class, float.class);
            return true;
        } catch (Throwable t) {
            error("initCoreReflection failed", t);
            return false;
        }
    }

    // Hook 1: Always allow attaching NavigationBar0 to App during transitions
    private boolean hookForceAttachNavBar() {
        try {
            hook(mDpShouldAttachNavBar)
                    .setId("force_attach_navbar")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            Object dp = chain.getThisObject();
                            if (dp != null) {
                                return ReflectUtil.getObject(fDpNavigationBar, dp) != null;
                            }
                        } catch (Throwable t) {
                            warn("force_attach_navbar error: " + t.getMessage());
                        }
                        return chain.proceed();
                    });
            info("hook installed: DisplayPolicy.shouldAttachNavBarToAppDuringTransition");
            return true;
        } catch (Throwable t) {
            error("hookForceAttachNavBar failed", t);
            return false;
        }
    }

    // Hook 2: Attach NavigationBar0 directly onto the opening App Task during Home/Recents launch,
    // including HyperOS 4 parallel launches (isParallel=true, flags=0x0, isHomeLaunchApp=true) where
    // NavigationBar0 was still glued to the previous closing App Task.
    private boolean hookLaunchAttachNavBar(ClassLoader cl) {
        try {
            Class<?> clsTransition = ReflectUtil.loadClass(cl, "com.android.server.wm.Transition");
            Class<?> clsDc = ReflectUtil.loadClass(cl, "com.android.server.wm.DisplayContent");
            Class<?> clsInfo = ReflectUtil.loadClass(cl, "android.window.TransitionInfo");
            Method target = ReflectUtil.findMethod(clsTransition, "handleLegacyRecentsStartBehavior", clsDc, clsInfo);

            hook(target)
                    .setId("launch_attach_navbar")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            onAfterHandleLegacyRecentsStart(
                                    chain.getThisObject(), chain.getArg(0), chain.getArg(1));
                        } catch (Throwable t) {
                            warn("launch_attach_navbar error: " + t.getMessage());
                        }
                        return result;
                    });
            info("hook installed: Transition.handleLegacyRecentsStartBehavior");
            return true;
        } catch (Throwable t) {
            error("hookLaunchAttachNavBar failed", t);
            return false;
        }
    }

    private void onAfterHandleLegacyRecentsStart(Object transition, Object dc, Object info) throws Throwable {
        if (transition == null || dc == null || info == null) return;

        int flags = ReflectUtil.getInt(fTransFlags, transition);
        if ((flags & TRANSIT_FLAG_IS_RECENTS) == 0) {
            handleNonRecentsHomeLaunch(transition, dc, info);
            return;
        }

        int recentsDisplayId = ReflectUtil.getInt(fTransRecentsDisplayId, transition);
        if (recentsDisplayId < 0) return;

        Object controller = ReflectUtil.getObject(fTransController, transition);
        if (controller == null) return;

        Object dp = mDcGetDisplayPolicy.invoke(dc);
        if (dp == null) return;

        // If native AOSP matched a CLOSE/TO_BACK standard task (App -> Home swipe), record ownership
        // and ensure alpha=1.0f so the pill rides the dragged App card cleanly.
        Object closingWC = findStandardTaskWC(info, recentsDisplayId, true);
        if (closingWC != null) {
            if (ReflectUtil.getBoolean(fTcNavBarAttached, controller)) {
                mAttachedOwner = new WeakReference<>(transition);
                mAttachedTarget = new WeakReference<>(closingWC);
                ensureNavTokenAlphaOnPendingTx(dc, dp, 1.0f, false);
            }
            return;
        }

        // Home/Recents -> App launch with TRANSIT_FLAG_IS_RECENTS: attach directly to openingWC
        if (!Boolean.TRUE.equals(mDpShouldAttachNavBar.invoke(dp))) return;
        if (mDcGetAsyncRotationController.invoke(dc) != null) return;

        Object openingWC = findStandardTaskWC(info, recentsDisplayId, false);
        if (openingWC == null) return;
        if (Boolean.TRUE.equals(mWcInMultiWindowMode.invoke(openingWC))) return;

        boolean wasAttached = ReflectUtil.getBoolean(fTcNavBarAttached, controller);
        int syncId = ReflectUtil.getInt(fTransSyncId, transition);
        if (attachNavBarToOpeningContainerLocked(transition, controller, dc, dp, openingWC, true)) {
            info("attached navBar on launch transition syncId=" + syncId
                    + (wasAttached ? " (transfer)" : ""));
        }
    }

    // Handles HyperOS 4 Home -> App transitions with flags=0x0 (including parallel launches such as
    // swiping out of App A and tapping App B within ~0.5s, where Home has mode=CHANGE and navBar
    // is still attached to the closing App A).
    private void handleNonRecentsHomeLaunch(Object transition, Object dc, Object info) throws Throwable {
        if (!ReflectUtil.getBoolean(fDcIsDefaultDisplay, dc)) return;
        int displayId = ReflectUtil.getInt(fDcDisplayId, dc);

        Object controller = ReflectUtil.getObject(fTransController, transition);
        if (controller == null) return;
        boolean wasAttached = ReflectUtil.getBoolean(fTcNavBarAttached, controller);

        boolean isHomeLaunch = isTransitionHomeLaunchApp(transition);
        if (!isHomeLaunch) {
            boolean homeClosing = hasTaskChange(info, displayId, ACTIVITY_TYPE_HOME, true);
            boolean homeChangedDuringParallel = wasAttached
                    && hasTaskChangeExactMode(info, displayId, ACTIVITY_TYPE_HOME, TRANSIT_CHANGE);
            isHomeLaunch = homeClosing || homeChangedDuringParallel;
        }
        if (!isHomeLaunch) return;

        Object dp = mDcGetDisplayPolicy.invoke(dc);
        if (dp == null) return;
        if (!Boolean.TRUE.equals(mDpShouldAttachNavBar.invoke(dp))) return;
        if (mDcGetAsyncRotationController.invoke(dc) != null) return;

        Object openingWC = findStandardTaskWC(info, displayId, false);
        if (openingWC == null) return;
        if (Boolean.TRUE.equals(mWcInMultiWindowMode.invoke(openingWC))) return;

        int syncId = ReflectUtil.getInt(fTransSyncId, transition);
        if (attachNavBarToOpeningContainerLocked(transition, controller, dc, dp, openingWC, true)) {
            info("attached navBar on home launch transition syncId=" + syncId
                    + (wasAttached ? " (parallel transfer)" : ""));
        }
    }

    private boolean isTransitionHomeLaunchApp(Object transition) {
        if (transition == null || fTransStub == null || mTransStubIsHomeLaunchApp == null) return false;
        try {
            Object stub = ReflectUtil.getObject(fTransStub, transition);
            if (stub != null) {
                return Boolean.TRUE.equals(mTransStubIsHomeLaunchApp.invoke(stub));
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean attachNavBarToOpeningContainerLocked(
            Object transition, Object controller, Object dc, Object dp, Object openingWC, boolean applyImmediately)
            throws Throwable {
        if (mAttachedOwner.get() == transition
                && mAttachedTarget.get() == openingWC
                && ReflectUtil.getBoolean(fTcNavBarAttached, controller)) {
            return false;
        }

        Object navWindow = mDpGetNavigationBar.invoke(dp);
        if (navWindow == null) return false;
        Object navToken = ReflectUtil.getObject(fWsToken, navWindow);
        if (navToken == null) return false;

        SurfaceControl navSc = (SurfaceControl) mWtGetSurfaceControl.invoke(navToken);
        SurfaceControl topSc = (SurfaceControl) mWcGetSurfaceControl.invoke(openingWC);
        if (navSc == null || !navSc.isValid() || topSc == null || !topSc.isValid()) return false;

        Object tx = mWtGetPendingTransaction.invoke(navToken);
        if (tx == null) return false;

        ReflectUtil.setBoolean(fTcNavBarAttached, controller, true);
        mAttachedOwner = new WeakReference<>(transition);
        mAttachedTarget = new WeakReference<>(openingWC);
        mWtCancelAnimation.invoke(navToken);

        mScTxReparent.invoke(tx, navSc, topSc);
        mScTxSetAlpha.invoke(tx, navSc, 1.0f);
        mScTxShow.invoke(tx, navSc);
        mNavBarAlphaState = NAV_ALPHA_VISIBLE;

        Object imeContainer = mDcGetImeContainer.invoke(dc);
        boolean imeVisible = imeContainer != null && Boolean.TRUE.equals(mImeIsVisible.invoke(imeContainer));
        SurfaceControl imeSc = null;
        if (imeVisible) {
            imeSc = (SurfaceControl) mImeGetSurfaceControl.invoke(imeContainer);
            if (imeSc != null && imeSc.isValid()) {
                mScTxSetRelativeLayer.invoke(tx, navSc, imeSc, 1);
            } else {
                imeSc = null;
                mScTxSetLayer.invoke(tx, navSc, Integer.MAX_VALUE);
            }
        } else {
            mScTxSetLayer.invoke(tx, navSc, Integer.MAX_VALUE);
        }

        if (applyImmediately) {
            SurfaceControl.Transaction immediateTx = new SurfaceControl.Transaction();
            try {
                immediateTx.reparent(navSc, topSc);
                immediateTx.setAlpha(navSc, 1.0f);
                mScTxShow.invoke(immediateTx, navSc);
                if (imeSc != null) {
                    mScTxSetRelativeLayer.invoke(immediateTx, navSc, imeSc, 1);
                } else {
                    immediateTx.setLayer(navSc, Integer.MAX_VALUE);
                }
                immediateTx.apply();
            } finally {
                immediateTx.close();
            }
            Object wms = ReflectUtil.getObject(fDcWmService, dc);
            if (wms != null) {
                mWmsScheduleAnimationLocked.invoke(wms);
            }
        }

        // Pause hardware luma sampling during the transition so dark desktop wallpaper cannot tint
        // the pill white mid-flight; SystemUI pre-tint hook handles instant accurate color instead.
        mTransSendLumaSampling.invoke(transition, dc, Boolean.FALSE);
        return true;
    }

    private void ensureNavTokenAlphaOnPendingTx(Object dc, Object dp, float alpha, boolean isHidden) throws Throwable {
        if (dc == null || dp == null) return;
        Object navWindow = mDpGetNavigationBar.invoke(dp);
        if (navWindow == null) return;
        Object navToken = ReflectUtil.getObject(fWsToken, navWindow);
        if (navToken == null) return;
        SurfaceControl navSc = (SurfaceControl) mWtGetSurfaceControl.invoke(navToken);
        if (navSc == null || !navSc.isValid()) return;
        Object tx = mWtGetPendingTransaction.invoke(navToken);
        if (tx == null) tx = mDcGetPendingTransaction.invoke(dc);
        if (tx == null) return;
        mScTxSetAlpha.invoke(tx, navSc, alpha);
        mNavBarAlphaState = isHidden ? NAV_ALPHA_HIDDEN : NAV_ALPHA_VISIBLE;
    }

    private Object findStandardTaskWC(Object info, int displayId, boolean closingMode) throws Throwable {
        List<?> changes = (List<?>) mInfoGetChanges.invoke(info);
        if (changes == null) return null;
        for (int i = 0; i < changes.size(); i++) {
            Object change = changes.get(i);
            if (change == null) continue;
            Object taskInfo = mChangeGetTaskInfo.invoke(change);
            if (taskInfo == null) continue;
            if (ReflectUtil.getInt(fTaskInfoDisplayId, taskInfo) != displayId) continue;
            int activityType = (Integer) mTaskInfoGetActivityType.invoke(taskInfo);
            if (activityType != ACTIVITY_TYPE_STANDARD) continue;

            int mode = (Integer) mChangeGetMode.invoke(change);
            boolean match = closingMode
                    ? (mode == TRANSIT_CLOSE || mode == TRANSIT_TO_BACK)
                    : (mode == TRANSIT_OPEN || mode == TRANSIT_TO_FRONT);
            if (!match) continue;

            Object containerToken = mChangeGetContainer.invoke(change);
            if (containerToken == null) continue;
            IBinder binder = (IBinder) mWctAsBinder.invoke(containerToken);
            if (binder == null) continue;
            Object wc = mWcFromBinder.invoke(null, binder);
            if (wc != null) return wc;
        }
        return null;
    }

    private boolean hasTaskChange(Object info, int displayId, int targetActivityType, boolean closingMode) throws Throwable {
        List<?> changes = (List<?>) mInfoGetChanges.invoke(info);
        if (changes == null) return false;
        for (int i = 0; i < changes.size(); i++) {
            Object change = changes.get(i);
            if (change == null) continue;
            Object taskInfo = mChangeGetTaskInfo.invoke(change);
            if (taskInfo == null) continue;
            if (ReflectUtil.getInt(fTaskInfoDisplayId, taskInfo) != displayId) continue;
            int activityType = (Integer) mTaskInfoGetActivityType.invoke(taskInfo);
            if (activityType != targetActivityType) continue;
            int mode = (Integer) mChangeGetMode.invoke(change);
            boolean match = closingMode
                    ? (mode == TRANSIT_CLOSE || mode == TRANSIT_TO_BACK)
                    : (mode == TRANSIT_OPEN || mode == TRANSIT_TO_FRONT);
            if (match) return true;
        }
        return false;
    }

    private boolean hasTaskChangeExactMode(Object info, int displayId, int targetActivityType, int exactMode) throws Throwable {
        List<?> changes = (List<?>) mInfoGetChanges.invoke(info);
        if (changes == null) return false;
        for (int i = 0; i < changes.size(); i++) {
            Object change = changes.get(i);
            if (change == null) continue;
            Object taskInfo = mChangeGetTaskInfo.invoke(change);
            if (taskInfo == null) continue;
            if (ReflectUtil.getInt(fTaskInfoDisplayId, taskInfo) != displayId) continue;
            int activityType = (Integer) mTaskInfoGetActivityType.invoke(taskInfo);
            if (activityType != targetActivityType) continue;
            int mode = (Integer) mChangeGetMode.invoke(change);
            if (mode == exactMode) return true;
        }
        return false;
    }

    // Hook 3A: Hide pill on Home via WindowToken SurfaceControl alpha; never hides while attached to App.
    private boolean hookHomeHandleVisibility(ClassLoader cl) {
        try {
            Class<?> clsStubImpl = ReflectUtil.loadClass(cl, "com.android.server.wm.DisplayPolicyStubImpl");
            Class<?> clsWs = ReflectUtil.loadClass(cl, "com.android.server.wm.WindowState");
            Method target = ReflectUtil.findMethod(clsStubImpl, "getExtraNavigationBarAppearance", clsWs, clsWs);

            hook(target)
                    .setId("home_handle_visibility")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object resObj = chain.proceed();
                        try {
                            updateHomeNavBarTokenAlpha(chain.getArg(0));
                        } catch (Throwable t) {
                            warn("home_handle_visibility error: " + t.getMessage());
                        }
                        return resObj;
                    });
            info("hook installed: DisplayPolicyStubImpl.getExtraNavigationBarAppearance (SurfaceControl alpha)");
            return true;
        } catch (Throwable t) {
            error("hookHomeHandleVisibility failed", t);
            return false;
        }
    }

    private void updateHomeNavBarTokenAlpha(Object winCandidate) throws Throwable {
        if (winCandidate == null) return;
        Object dc = ReflectUtil.getObject(fWcDisplayContent, winCandidate);
        if (dc == null) return;
        if (!ReflectUtil.getBoolean(fDcIsDefaultDisplay, dc)) return;

        Object tc = ReflectUtil.getObject(fWcTransitionController, winCandidate);
        boolean attached = tc != null && ReflectUtil.getBoolean(fTcNavBarAttached, tc);

        boolean shouldHide = !attached && Boolean.TRUE.equals(mWsIsActivityTypeHome.invoke(winCandidate));
        int desiredState = shouldHide ? NAV_ALPHA_HIDDEN : NAV_ALPHA_VISIBLE;
        boolean stateChanged = (mNavBarAlphaState != desiredState);
        if (!stateChanged && !shouldHide) {
            return;
        }

        Object dp = mDcGetDisplayPolicy.invoke(dc);
        if (dp == null) return;
        Object navWindow = mDpGetNavigationBar.invoke(dp);
        if (navWindow == null) return;
        Object navToken = ReflectUtil.getObject(fWsToken, navWindow);
        if (navToken == null) return;
        SurfaceControl navSc = (SurfaceControl) mWtGetSurfaceControl.invoke(navToken);
        if (navSc == null || !navSc.isValid()) return;
        Object tx = mDcGetPendingTransaction.invoke(dc);
        if (tx == null) return;

        mScTxSetAlpha.invoke(tx, navSc, shouldHide ? 0.0f : 1.0f);
        mNavBarAlphaState = desiredState;
        if (stateChanged) {
            Object wms = ReflectUtil.getObject(fDcWmService, dc);
            if (wms != null) {
                mWmsScheduleAnimationLocked.invoke(wms);
            }
        }
    }

    // Hook 3B: Direct reparent restore without 266ms fade-in leash + atomic alpha=0f on Home return,
    // with stale-owner guard so a closing transition finishing before a merged parallel launch
    // never detaches the new App's pill prematurely.
    private boolean hookRestoreNavBarWithoutFade(ClassLoader cl) {
        try {
            Class<?> clsTransition = ReflectUtil.loadClass(cl, "com.android.server.wm.Transition");
            Method target = ReflectUtil.findMethod(clsTransition, "legacyRestoreNavigationBarFromApp");

            hook(target)
                    .setId("restore_navbar_direct")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            if (handleDirectRestore(chain.getThisObject())) {
                                return null;
                            }
                        } catch (Throwable t) {
                            warn("restore_navbar_direct fallback to original: " + t.getMessage());
                        }
                        return chain.proceed();
                    });
            info("hook installed: Transition.legacyRestoreNavigationBarFromApp");
            return true;
        } catch (Throwable t) {
            error("hookRestoreNavBarWithoutFade failed", t);
            return false;
        }
    }

    private boolean handleDirectRestore(Object transition) throws Throwable {
        if (transition == null) return false;
        Object controller = ReflectUtil.getObject(fTransController, transition);
        if (controller == null) return false;
        if (!ReflectUtil.getBoolean(fTcNavBarAttached, controller)) {
            return true;
        }

        // Prevent a stale finishing transition (e.g. closing App A #4242) from detaching a newer
        // active parallel launch transition's navbar (#4243) while #4243 is still STARTED/PLAYING.
        Object owner = mAttachedOwner.get();
        if (owner != null && owner != transition) {
            int ownerState = ReflectUtil.getInt(fTransState, owner);
            if (ownerState == STATE_STARTED || ownerState == STATE_PLAYING) {
                info("skip stale restore syncId=" + ReflectUtil.getInt(fTransSyncId, transition)
                        + " ownedBy=" + ReflectUtil.getInt(fTransSyncId, owner));
                return true;
            }
        }

        int displayId = ReflectUtil.getInt(fTransRecentsDisplayId, transition);
        if (displayId == -1) displayId = 0;

        Object atm = ReflectUtil.getObject(fTcAtm, controller);
        Object rwc = atm != null ? ReflectUtil.getObject(fAtmRootWindowContainer, atm) : null;
        Object dc = rwc != null ? mRwcGetDisplayContent.invoke(rwc, displayId) : null;
        if (dc == null) {
            mAttachedOwner.clear();
            mAttachedTarget.clear();
            return false;
        }

        Object dp = mDcGetDisplayPolicy.invoke(dc);
        Object navWindow = dp != null ? mDpGetNavigationBar.invoke(dp) : null;
        if (navWindow == null) {
            ReflectUtil.setBoolean(fTcNavBarAttached, controller, false);
            mAttachedOwner.clear();
            mAttachedTarget.clear();
            mTransSendLumaSampling.invoke(transition, dc, Boolean.TRUE);
            return true;
        }

        Object navToken = ReflectUtil.getObject(fWsToken, navWindow);
        if (navToken == null) {
            ReflectUtil.setBoolean(fTcNavBarAttached, controller, false);
            mAttachedOwner.clear();
            mAttachedTarget.clear();
            mTransSendLumaSampling.invoke(transition, dc, Boolean.TRUE);
            mWsSetSurfaceTranslationY.invoke(navWindow, 0);
            return true;
        }

        Object parent = mWtGetParent.invoke(navToken);
        SurfaceControl navSc = (SurfaceControl) mWtGetSurfaceControl.invoke(navToken);
        SurfaceControl parentSc = parent != null ? (SurfaceControl) mWcGetSurfaceControl.invoke(parent) : null;
        Object tx = mDcGetPendingTransaction.invoke(dc);
        if (tx == null || navSc == null || !navSc.isValid() || parentSc == null || !parentSc.isValid()) {
            mAttachedOwner.clear();
            mAttachedTarget.clear();
            return false;
        }

        boolean hideNow = isReturningToHomeOrRecents(transition, dp);

        ReflectUtil.setBoolean(fTcNavBarAttached, controller, false);
        mAttachedOwner.clear();
        mAttachedTarget.clear();
        mTransSendLumaSampling.invoke(transition, dc, Boolean.TRUE);
        mWsSetSurfaceTranslationY.invoke(navWindow, 0);
        mWtCancelAnimation.invoke(navToken);

        int lastLayer = (Integer) mWtGetLastLayer.invoke(navToken);
        mScTxSetAlpha.invoke(tx, navSc, hideNow ? 0.0f : 1.0f);
        mScTxSetLayer.invoke(tx, navSc, lastLayer);
        mScTxReparent.invoke(tx, navSc, parentSc);
        mNavBarAlphaState = hideNow ? NAV_ALPHA_HIDDEN : NAV_ALPHA_VISIBLE;

        Object wms = ReflectUtil.getObject(fDcWmService, dc);
        if (wms != null) {
            mWmsScheduleAnimationLocked.invoke(wms);
        }
        return true;
    }

    private boolean isReturningToHomeOrRecents(Object transition, Object dp) throws Throwable {
        boolean hasVisibleHomeTask = false;
        boolean hasVisibleStandardTask = false;
        List<?> targets = (List<?>) ReflectUtil.getObject(fTransTargets, transition);
        if (targets != null) {
            for (int i = 0; i < targets.size(); i++) {
                Object ci = targets.get(i);
                if (ci == null) continue;
                Object container = ReflectUtil.getObject(fChangeInfoContainer, ci);
                if (container == null) continue;
                Object task = mWcAsTask.invoke(container);
                if (task == null) continue;
                boolean vis = Boolean.TRUE.equals(mTaskIsVisibleRequested.invoke(task));
                if (!vis) continue;
                if (Boolean.TRUE.equals(mWcIsActivityTypeHomeOrRecents.invoke(task))) {
                    hasVisibleHomeTask = true;
                } else {
                    hasVisibleStandardTask = true;
                }
            }
        }
        if (hasVisibleStandardTask) return false;
        if (hasVisibleHomeTask) return true;

        if (dp != null) {
            Object win = ReflectUtil.getObject(fDpFocusedWindow, dp);
            if (win == null) {
                win = ReflectUtil.getObject(fDpSystemUiControllingWindow, dp);
            }
            if (win != null && Boolean.TRUE.equals(mWsIsActivityTypeHome.invoke(win))) {
                return true;
            }
        }
        return false;
    }

    // Hooks 4A & 4B (Route 1A): Drive HyperOS 4's native NavigationBarImmersiveController and
    // SurfaceFlinger hardware pixel color sampling purely from system_server.
    private int hookNativeNbiSfSampling(ClassLoader cl) {
        int installed = 0;
        try {
            logNativeNbiSysProps(cl);

            Class<?> clsNbiController = ReflectUtil.loadClass(cl, "com.android.nbi.MiuiNBIController");
            fNbiContext = ReflectUtil.findField(clsNbiController, "mContext");
            mNbiHasConfigForPackage = ReflectUtil.findMethod(clsNbiController, "hasNBIConfigForPackage", String.class);

            Method mGetSystemRules = ReflectUtil.findMethod(clsNbiController, "getSystemNBIRules", String.class);
            hook(mGetSystemRules)
                    .setId("nbi_system_rules")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        try {
                            Object controller = chain.getThisObject();
                            Object arg0 = chain.getArg(0);
                            if (!(arg0 instanceof String)) return res;
                            String pkgName = (String) arg0;
                            if (pkgName.isEmpty()) return res;

                            Bundle bundle = (res instanceof Bundle) ? (Bundle) res : null;
                            // Respect Xiaomi official NBI rules verbatim when a package is configured
                            // (including per-Activity rules, disableVersionCode, or explicit enable=false).
                            if (bundle != null && !bundle.isEmpty()) {
                                return res;
                            }

                            if (!isThirdPartyPackage(controller, pkgName)) {
                                return res;
                            }

                            // For unadapted third-party packages not in Xiaomi's official table:
                            // preserve 65px safe area (mode=-1) and enable SurfaceFlinger sampling
                            // 2px above the safe area (sf_sampling_mode=1). Apps that already implement
                            // their own immersive/E2E layout are skipped natively by DecorViewImmersiveImpl
                            // and NavigationBarImmersiveController.isNavBarHidden().
                            Bundle defaultBundle = new Bundle();
                            defaultBundle.putBoolean("enable", true);
                            defaultBundle.putString("versionCode", "");
                            defaultBundle.putString("activityRules", DEFAULT_SF_ACTIVITY_RULES_JSON);
                            return defaultBundle;
                        } catch (Throwable t) {
                            warn("nbi_system_rules error: " + t.getMessage());
                            return res;
                        }
                    });
            info("hook installed: MiuiNBIController.getSystemNBIRules (Route 1A native NBI + SF sampling)");
            installed++;

            Method mIsEnable = ReflectUtil.findMethod(clsNbiController, "isEnableNavigationBarImmersive", String.class);
            hook(mIsEnable)
                    .setId("nbi_enable_query")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        if (Boolean.TRUE.equals(res)) return Boolean.TRUE;
                        try {
                            Object controller = chain.getThisObject();
                            Object arg0 = chain.getArg(0);
                            if (!(arg0 instanceof String)) return res;
                            String pkgName = (String) arg0;
                            if (pkgName.isEmpty()) return res;
                            if (Boolean.TRUE.equals(mNbiHasConfigForPackage.invoke(controller, pkgName))) {
                                return res;
                            }
                            if (isThirdPartyPackage(controller, pkgName)) {
                                return Boolean.TRUE;
                            }
                        } catch (Throwable t) {
                            warn("nbi_enable_query error: " + t.getMessage());
                        }
                        return res;
                    });
            info("hook installed: MiuiNBIController.isEnableNavigationBarImmersive (Route 1A fallback)");
            installed++;
        } catch (Throwable t) {
            error("hookNativeNbiSfSampling failed", t);
        }
        return installed;
    }

    private void logNativeNbiSysProps(ClassLoader cl) {
        try {
            Class<?> clsSysProps = ReflectUtil.loadClass(cl, "android.os.SystemProperties");
            Method mGetBool = ReflectUtil.findMethod(clsSysProps, "getBoolean", String.class, boolean.class);
            boolean sfEnabled = Boolean.TRUE.equals(mGetBool.invoke(null, "persist.navcolor.sf_sampling", Boolean.TRUE));
            boolean cloudEnabled = Boolean.TRUE.equals(mGetBool.invoke(null, "persist.navcolor.cloud", Boolean.TRUE));
            info("native NBI sysprops: persist.navcolor.sf_sampling=" + sfEnabled
                    + " persist.navcolor.cloud=" + cloudEnabled);
        } catch (Throwable t) {
            warn("unable to read persist.navcolor.* sysprops: " + t.getMessage());
        }
    }

    private boolean isThirdPartyPackage(Object controller, String pkgName) {
        if (controller == null || pkgName == null || pkgName.isEmpty()) return false;
        try {
            Context ctx = (Context) ReflectUtil.getObject(fNbiContext, controller);
            if (ctx == null) return false;
            PackageManager pm = ctx.getPackageManager();
            if (pm == null) return false;
            ApplicationInfo ai = pm.getApplicationInfo(pkgName, 0);
            if (ai == null) return false;
            int appId = ai.uid % PER_USER_RANGE;
            return appId >= FIRST_APPLICATION_UID && (ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0;
        } catch (PackageManager.NameNotFoundException ignored) {
            return false;
        } catch (Throwable t) {
            warn("isThirdPartyPackage error for " + pkgName + ": " + t.getMessage());
            return false;
        }
    }

    // Hooks 5A & 5B (Route A): Targeted zero-navBar-inset true transparent mode at InsetsPolicy.
    // Strips TYPE_NAVIGATION_BARS ONLY for configured packages/Activities (defaults: Chrome and
    // NGA secondary pages excluding MainActivity) when in gesture mode, not in multi-window/freeform,
    // and IME is not visible. Runs purely in system_server with zero third-party app injection.
    private int hookTargetedTransparentInsets(ClassLoader cl) {
        int installed = 0;
        try {
            Class<?> clsDisplayPolicy = ReflectUtil.loadClass(cl, "com.android.server.wm.DisplayPolicy");
            Class<?> clsInsetsPolicy = ReflectUtil.loadClass(cl, "com.android.server.wm.InsetsPolicy");
            Class<?> clsWindowState = ReflectUtil.loadClass(cl, "com.android.server.wm.WindowState");
            Class<?> clsWindowToken = ReflectUtil.loadClass(cl, "com.android.server.wm.WindowToken");
            Class<?> clsActivityRecord = ReflectUtil.loadClass(cl, "com.android.server.wm.ActivityRecord");
            Class<?> clsInsetsState = ReflectUtil.loadClass(cl, "android.view.InsetsState");
            Class<?> clsInsetsSource = ReflectUtil.loadClass(cl, "android.view.InsetsSource");

            fDpNavBarOpacityMode = ReflectUtil.findField(clsDisplayPolicy, "mNavBarOpacityMode");
            mDpHasSideGestures = ReflectUtil.findMethod(clsDisplayPolicy, "hasSideGestures");
            try {
                fDpContext = ReflectUtil.findField(clsDisplayPolicy, "mContext");
            } catch (Throwable t) {
                warn("DisplayPolicy.mContext unavailable: " + t.getMessage());
            }
            fWsAttrs = ReflectUtil.findField(clsWindowState, "mAttrs");
            fWsIsImWindow = ReflectUtil.findField(clsWindowState, "mIsImWindow");
            fWsActivityRecord = ReflectUtil.findField(clsWindowState, "mActivityRecord");
            fWtWindowType = ReflectUtil.findField(clsWindowToken, "windowType");
            mWtAsActivityRecord = ReflectUtil.findMethod(clsWindowToken, "asActivityRecord");
            fArActivityComponent = ReflectUtil.findField(clsActivityRecord, "mActivityComponent");

            fIpDisplayContent = ReflectUtil.findField(clsInsetsPolicy, "mDisplayContent");
            fIpPolicy = ReflectUtil.findField(clsInsetsPolicy, "mPolicy");

            cInsetsStateCopy = ReflectUtil.findConstructor(clsInsetsState, clsInsetsState);
            cInsetsSourceCopy = ReflectUtil.findConstructor(clsInsetsSource, clsInsetsSource);

            mIsSourceSize = ReflectUtil.findMethod(clsInsetsState, "sourceSize");
            mIsSourceAt = ReflectUtil.findMethod(clsInsetsState, "sourceAt", int.class);
            mIsAddSource = ReflectUtil.findMethod(clsInsetsState, "addSource", clsInsetsSource);

            mSrcGetType = ReflectUtil.findMethod(clsInsetsSource, "getType");
            mSrcGetFrame = ReflectUtil.findMethod(clsInsetsSource, "getFrame");
            mSrcGetVisibleFrame = ReflectUtil.findMethod(clsInsetsSource, "getVisibleFrame");
            mSrcIsVisible = ReflectUtil.findMethod(clsInsetsSource, "isVisible");
            mSrcSetFrame = ReflectUtil.findMethod(clsInsetsSource, "setFrame",
                    int.class, int.class, int.class, int.class);
            mSrcSetVisibleFrame = ReflectUtil.findMethod(clsInsetsSource, "setVisibleFrame", Rect.class);

            try {
                mSrcGetAttachedInsets = ReflectUtil.findMethod(clsInsetsSource, "getAttachedInsets");
                mSrcSetAttachedInsets = ReflectUtil.findMethod(clsInsetsSource, "setAttachedInsets", Insets.class);
            } catch (NoSuchMethodException ignored) {
                mSrcGetAttachedInsets = null;
                mSrcSetAttachedInsets = null;
            }
            try {
                mSrcSetBoundingRects = ReflectUtil.findMethod(clsInsetsSource, "setBoundingRects", Rect[].class);
            } catch (NoSuchMethodException ignored) {
                mSrcSetBoundingRects = null;
            }
            try {
                fSrcInsetsBoundingRects = ReflectUtil.findField(clsInsetsSource, "mInsetsBoundingRects");
            } catch (NoSuchFieldException ignored) {
                fSrcInsetsBoundingRects = null;
            }
            try {
                mSrcSetFlags = ReflectUtil.findMethod(clsInsetsSource, "setFlags", int.class, int.class);
            } catch (NoSuchMethodException ignored) {
                mSrcSetFlags = null;
            }

            Method mAdjustForWindow = ReflectUtil.findMethod(
                    clsInsetsPolicy, "adjustInsetsForWindow", clsWindowState, clsInsetsState, boolean.class);
            hook(mAdjustForWindow)
                    .setId("targeted_transparent_insets_window")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        if (result == null) return null;
                        try {
                            Object policy = chain.getThisObject();
                            Object targetWin = chain.getArg(0);
                            if (shouldStripNavBarInsetsForWindow(policy, targetWin, result)) {
                                return stripNavBarInsets(result, true);
                            }
                        } catch (Throwable t) {
                            warn("targeted_transparent_insets_window error: " + t.getMessage());
                        }
                        return result;
                    });
            info("hook installed: InsetsPolicy.adjustInsetsForWindow (targeted transparent mode: "
                    + mTransparentRules.describe() + ")");
            installed++;

            Method mGetForMetrics = ReflectUtil.findMethod(
                    clsInsetsPolicy, "getInsetsForWindowMetrics", clsWindowToken, clsInsetsState);
            hook(mGetForMetrics)
                    .setId("targeted_transparent_insets_metrics")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        try {
                            Object policy = chain.getThisObject();
                            Object token = chain.getArg(0);
                            Object outState = chain.getArg(1);
                            if (outState != null && shouldStripNavBarInsetsForToken(policy, token, outState)) {
                                stripNavBarInsets(outState, false);
                            }
                        } catch (Throwable t) {
                            warn("targeted_transparent_insets_metrics error: " + t.getMessage());
                        }
                        return res;
                    });
            info("hook installed: InsetsPolicy.getInsetsForWindowMetrics (targeted transparent mode)");
            installed++;
        } catch (Throwable t) {
            error("hookTargetedTransparentInsets failed", t);
        }
        return installed;
    }

    private void ensureTransparentRulesObserverStarted(Object dp) {
        if (dp == null || fDpContext == null) return;
        if (!mTransparentObserverStarted.compareAndSet(false, true)) return;
        try {
            Object ctxObj = ReflectUtil.getObject(fDpContext, dp);
            if (!(ctxObj instanceof Context)) {
                mTransparentObserverStarted.set(false);
                return;
            }
            Context ctx = (Context) ctxObj;
            HandlerThread ht = new HandlerThread("HyperIosNavBar-Rules");
            ht.setDaemon(true);
            ht.start();
            Handler handler = new Handler(ht.getLooper());
            mTransparentRulesThread = ht;
            mTransparentRulesContext = ctx;

            handler.post(() -> {
                if (mTransparentRulesThread != ht) return;
                reloadTransparentRulesFromSettings(ctx);
                if (mTransparentRulesThread != ht) return;
                try {
                    ContentResolver cr = ctx.getContentResolver();
                    if (cr != null) {
                        Uri uri = Settings.Global.getUriFor(SETTING_TRANSPARENT_RULES);
                        ContentObserver observer = new ContentObserver(handler) {
                            @Override
                            public void onChange(boolean selfChange) {
                                reloadTransparentRulesFromSettings(ctx);
                            }
                        };
                        cr.registerContentObserver(uri, false, observer);
                        if (mTransparentRulesThread != ht) {
                            cr.unregisterContentObserver(observer);
                            return;
                        }
                        mTransparentRulesObserver = observer;
                    }
                } catch (Throwable t) {
                    warn("register transparent rules observer failed: " + t.getMessage());
                }
            });
        } catch (Throwable t) {
            mTransparentObserverStarted.set(false);
            warn("start transparent rules thread failed: " + t.getMessage());
        }
    }

    private void reloadTransparentRulesFromSettings(Context ctx) {
        if (ctx == null) return;
        try {
            ContentResolver cr = ctx.getContentResolver();
            String raw = cr != null ? Settings.Global.getString(cr, SETTING_TRANSPARENT_RULES) : null;
            TransparentRuleSet next = TransparentRuleSet.fromSettingValue(raw);
            mTransparentRules = next;
            info("transparent rules active: " + next.describe()
                    + (raw != null && !raw.trim().isEmpty() ? " (override)" : " (default)"));
        } catch (Throwable t) {
            warn("reload transparent rules failed: " + t.getMessage());
        }
    }

    private void stopTransparentRulesObserver() {
        ContentObserver obs = mTransparentRulesObserver;
        Context ctx = mTransparentRulesContext;
        HandlerThread ht = mTransparentRulesThread;
        mTransparentRulesObserver = null;
        mTransparentRulesContext = null;
        mTransparentRulesThread = null;
        mTransparentObserverStarted.set(false);
        if (obs != null && ctx != null) {
            try {
                ContentResolver cr = ctx.getContentResolver();
                if (cr != null) cr.unregisterContentObserver(obs);
            } catch (Throwable ignored) {
            }
        }
        if (ht != null) {
            try {
                ht.quitSafely();
            } catch (Throwable ignored) {
            }
        }
    }

    private boolean isGestureNavOnDefaultDisplay(Object insetsPolicy) throws Throwable {
        if (insetsPolicy == null) return false;
        Object dc = ReflectUtil.getObject(fIpDisplayContent, insetsPolicy);
        if (dc == null || !ReflectUtil.getBoolean(fDcIsDefaultDisplay, dc)) return false;
        Object dp = ReflectUtil.getObject(fIpPolicy, insetsPolicy);
        if (dp == null) return false;
        ensureTransparentRulesObserverStarted(dp);
        if (mDpHasSideGestures != null && Boolean.TRUE.equals(mDpHasSideGestures.invoke(dp))) {
            return true;
        }
        return fDpNavBarOpacityMode != null
                && ReflectUtil.getInt(fDpNavBarOpacityMode, dp) == NAV_BAR_OPACITY_FORCE_TRANSPARENT;
    }

    private boolean isImeVisibleForState(Object dc, Object state) throws Throwable {
        if (dc != null && mDcGetImeContainer != null && mImeIsVisible != null) {
            Object imeContainer = mDcGetImeContainer.invoke(dc);
            if (imeContainer != null && Boolean.TRUE.equals(mImeIsVisible.invoke(imeContainer))) {
                return true;
            }
        }
        if (state != null && mSrcIsVisible != null) {
            int size = (Integer) mIsSourceSize.invoke(state);
            for (int i = size - 1; i >= 0; i--) {
                Object src = mIsSourceAt.invoke(state, i);
                if (src == null) continue;
                int type = (Integer) mSrcGetType.invoke(src);
                if (type != INSETS_TYPE_IME) continue;
                if (Boolean.TRUE.equals(mSrcIsVisible.invoke(src))) {
                    Rect frame = (Rect) mSrcGetFrame.invoke(src);
                    if (frame != null && !frame.isEmpty()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean shouldStripNavBarInsetsForWindow(Object insetsPolicy, Object targetWin, Object state)
            throws Throwable {
        if (targetWin == null) return false;
        TransparentRuleSet rules = mTransparentRules;
        if (rules == null || (rules.isEmpty() && mTransparentObserverStarted.get())) return false;
        if (!isGestureNavOnDefaultDisplay(insetsPolicy)) return false;
        rules = mTransparentRules;
        if (rules == null || rules.isEmpty()) return false;
        if (ReflectUtil.getBoolean(fWsIsImWindow, targetWin)) return false;
        WindowManager.LayoutParams attrs = (WindowManager.LayoutParams) ReflectUtil.getObject(fWsAttrs, targetWin);
        if (attrs == null) return false;
        int type = attrs.type;
        if (type < FIRST_APPLICATION_WINDOW || type > LAST_SUB_WINDOW) return false;
        if (Boolean.TRUE.equals(mWcIsActivityTypeHomeOrRecents.invoke(targetWin))) return false;
        if (Boolean.TRUE.equals(mWcInMultiWindowMode.invoke(targetWin))) return false;

        Object dc = ReflectUtil.getObject(fIpDisplayContent, insetsPolicy);
        if (isImeVisibleForState(dc, state)) return false;

        String pkg = null;
        String cls = null;
        Object ar = ReflectUtil.getObject(fWsActivityRecord, targetWin);
        if (ar != null) {
            ComponentName cn = (ComponentName) ReflectUtil.getObject(fArActivityComponent, ar);
            if (cn != null) {
                pkg = cn.getPackageName();
                cls = cn.getClassName();
            }
        }
        if (pkg == null || pkg.isEmpty()) {
            pkg = attrs.packageName;
            cls = TransparentRuleSet.extractClassNameFromTitle(pkg, attrs.getTitle());
        }
        return rules.matches(pkg, cls);
    }

    private boolean shouldStripNavBarInsetsForToken(Object insetsPolicy, Object token, Object state)
            throws Throwable {
        if (token == null) return false;
        TransparentRuleSet rules = mTransparentRules;
        if (rules == null || (rules.isEmpty() && mTransparentObserverStarted.get())) return false;
        if (!isGestureNavOnDefaultDisplay(insetsPolicy)) return false;
        rules = mTransparentRules;
        if (rules == null || rules.isEmpty()) return false;
        int windowType = ReflectUtil.getInt(fWtWindowType, token);
        if (windowType < FIRST_APPLICATION_WINDOW || windowType > LAST_SUB_WINDOW) return false;
        if (Boolean.TRUE.equals(mWcIsActivityTypeHomeOrRecents.invoke(token))) return false;
        if (Boolean.TRUE.equals(mWcInMultiWindowMode.invoke(token))) return false;

        Object dc = ReflectUtil.getObject(fIpDisplayContent, insetsPolicy);
        if (isImeVisibleForState(dc, state)) return false;

        Object ar = mWtAsActivityRecord != null ? mWtAsActivityRecord.invoke(token) : null;
        if (ar == null) return false;
        ComponentName cn = (ComponentName) ReflectUtil.getObject(fArActivityComponent, ar);
        if (cn == null) return false;
        return rules.matches(cn.getPackageName(), cn.getClassName());
    }

    private Object stripNavBarInsets(Object state, boolean cloneStateBeforeMutate) throws Throwable {
        int size = (Integer) mIsSourceSize.invoke(state);
        if (size <= 0) return state;

        Object out = state;
        boolean stateCloned = !cloneStateBeforeMutate;
        for (int i = size - 1; i >= 0; i--) {
            Object src = mIsSourceAt.invoke(out, i);
            if (src == null) continue;
            int type = (Integer) mSrcGetType.invoke(src);
            if (type != INSETS_TYPE_NAVIGATION_BARS) continue;

            Rect frame = (Rect) mSrcGetFrame.invoke(src);
            Rect visFrame = (Rect) mSrcGetVisibleFrame.invoke(src);
            Object attached = mSrcGetAttachedInsets != null ? mSrcGetAttachedInsets.invoke(src) : null;
            boolean alreadyZero = (frame == null || frame.isEmpty())
                    && (visFrame == null || visFrame.isEmpty())
                    && (attached == null || Insets.NONE.equals(attached));
            if (alreadyZero) continue;

            if (!stateCloned) {
                out = cInsetsStateCopy.newInstance(out);
                stateCloned = true;
            }
            Object copy = cInsetsSourceCopy.newInstance(src);
            mSrcSetFrame.invoke(copy, 0, 0, 0, 0);
            mSrcSetVisibleFrame.invoke(copy, (Object) null);
            if (mSrcSetAttachedInsets != null) {
                mSrcSetAttachedInsets.invoke(copy, (Object) null);
            }
            if (mSrcSetBoundingRects != null) {
                mSrcSetBoundingRects.invoke(copy, (Object) null);
            }
            if (fSrcInsetsBoundingRects != null) {
                fSrcInsetsBoundingRects.set(copy, null);
            }
            if (mSrcSetFlags != null) {
                mSrcSetFlags.invoke(copy, INSETS_FLAG_SUPPRESS_SCRIM,
                        INSETS_FLAG_SUPPRESS_SCRIM | INSETS_FLAG_FORCE_CONSUMING);
            }
            mIsAddSource.invoke(out, copy);
        }
        return out;
    }

    // ============================================================================================
    // PART 2: com.android.systemui hooks (instant pre-tint, 100ms tint duration, anti-white-flash)
    // ============================================================================================

    private void installSystemUiHooks(ClassLoader cl) {
        int ok = 0;
        try {
            Class<?> clsNbt = ReflectUtil.loadClass(cl, "com.android.systemui.navigationbar.views.NavigationBarTransitions");
            Class<?> clsBarTrans = ReflectUtil.loadClass(cl, "com.android.systemui.shared.statusbar.phone.BarTransitions");
            clsSysUiNavBar = ReflectUtil.loadClass(cl, "com.android.systemui.navigationbar.views.NavigationBar");
            Class<?> clsLbtc = ReflectUtil.loadClass(cl, "com.android.systemui.statusbar.phone.LightBarTransitionsController");
            Class<?> clsRsh = ReflectUtil.loadClass(cl, "com.android.wm.shell.shared.handles.RegionSamplingHelper");

            fNbtNavBarMode = ReflectUtil.findField(clsNbt, "mNavBarMode");
            fNbtListeners = ReflectUtil.findField(clsNbt, "mListeners");
            fNbtLightTransCtrl = ReflectUtil.findField(clsNbt, "mLightTransitionsController");
            fNbNavBarTransitions = ReflectUtil.findField(clsSysUiNavBar, "mNavigationBarTransitions");
            fNbRegionSamplingHelper = ReflectUtil.findField(clsSysUiNavBar, "mRegionSamplingHelper");
            fNbSamplingBounds = ReflectUtil.findField(clsSysUiNavBar, "mSamplingBounds");
            fNbNavBarMode = ReflectUtil.findField(clsSysUiNavBar, "mNavBarMode");
            try {
                fNbContext = ReflectUtil.findField(clsSysUiNavBar, "mContext");
            } catch (Throwable t) {
                warn("NavigationBar.mContext unavailable: " + t.getMessage());
            }
            try {
                fLbtcDarkIntensity = ReflectUtil.findField(clsLbtc, "mDarkIntensity");
            } catch (Throwable t) {
                warn("LightBarTransitionsController.mDarkIntensity unavailable: " + t.getMessage());
            }

            mBarApplyModeBackground = ReflectUtil.findMethod(clsBarTrans, "applyModeBackground", int.class, boolean.class);
            mNbtApplyLightsOut = ReflectUtil.findMethod(clsNbt, "applyLightsOut", boolean.class, boolean.class);
            mRshStart = ReflectUtil.findMethod(clsRsh, "start", Rect.class);
            mLbtcSetIconsDark = ReflectUtil.findMethod(clsLbtc, "setIconsDark", boolean.class, boolean.class, boolean.class);

            // SysUI Hook 1: Shorten gestural pill tint animation duration from 400ms -> 100ms
            Method mGetTintDur = ReflectUtil.findMethod(clsNbt, "getTintAnimationDuration");
            hook(mGetTintDur)
                    .setId("sysui_tint_duration")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        if (res instanceof Integer && ((Integer) res) > 120) {
                            return GESTURAL_TINT_DURATION_MS;
                        }
                        return res;
                    });
            info("sysui hook installed: NavigationBarTransitions.getTintAnimationDuration (400ms -> 100ms)");
            ok++;

            // SysUI Hook 2: Prevent MODE_OPAQUE / MODE_SEMI_TRANSPARENT in gestural mode from
            // stopping RegionSamplingHelper & hard-resetting pill to white (fixes Black->White->Black),
            // and never restart RegionSamplingHelper mid-transition while luma sampling is paused.
            Method mOnTransition = ReflectUtil.findMethod(clsNbt, "onTransition", int.class, int.class, boolean.class);
            hook(mOnTransition)
                    .setId("sysui_anti_opaque_white_reset")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            Object nbt = chain.getThisObject();
                            if (nbt != null && ReflectUtil.getInt(fNbtNavBarMode, nbt) == NAV_BAR_MODE_GESTURAL) {
                                int newMode = (Integer) chain.getArg(1);
                                boolean animate = Boolean.TRUE.equals(chain.getArg(2));
                                mBarApplyModeBackground.invoke(nbt, newMode, animate);
                                mNbtApplyLightsOut.invoke(nbt, animate, Boolean.FALSE);

                                // Only keep sampling active when allowed by system_server (not mid-transition).
                                // Never stop sampling or blast setIconsDark(false, false, false) on transient
                                // MODE_OPAQUE (4) / MODE_SEMI_TRANSPARENT (1) bar mode changes in gestural mode.
                                if (isLumaSamplingCurrentlyAllowed()
                                        && newMode != BAR_MODE_OPAQUE
                                        && newMode != BAR_MODE_SEMI_TRANSPARENT) {
                                    restartSamplingListeners(nbt);
                                }
                                return null;
                            }
                        } catch (Throwable t) {
                            warn("sysui_anti_opaque_white_reset fallback: " + t.getMessage());
                        }
                        return chain.proceed();
                    });
            info("sysui hook installed: NavigationBarTransitions.onTransition (anti-white-flash)");
            ok++;

            // SysUI Hook 3A: Track luma sampling pause/resume sent by system_server during transitions
            Method mSetLuma = findLumaSamplingMethod(cl);
            if (mSetLuma != null) {
                hook(mSetLuma)
                        .setId("sysui_track_luma_sampling")
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            try {
                                int displayId = (Integer) chain.getArg(0);
                                boolean enable = Boolean.TRUE.equals(chain.getArg(1));
                                if (displayId == 0) {
                                    mLumaSamplingAllowed = enable;
                                    mLumaPausedUptimeMs = enable ? 0L : SystemClock.uptimeMillis();
                                }
                            } catch (Throwable t) {
                                warn("sysui_track_luma_sampling error: " + t.getMessage());
                            }
                            return chain.proceed();
                        });
                info("sysui hook installed: " + mSetLuma.getDeclaringClass().getSimpleName()
                        + ".setNavigationBarLumaSamplingEnabled");
                ok++;
            }

            // SysUI Hook 3B: Cache real hardware-sampled pill color per settled app & drop stale
            // mid-transition callbacks while luma sampling is paused.
            Method mOnRegionDarkness = findSamplingCallbackMethod(cl);
            if (mOnRegionDarkness != null) {
                hook(mOnRegionDarkness)
                        .setId("sysui_sampling_cache_and_guard")
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            try {
                                if (!isLumaSamplingCurrentlyAllowed()) {
                                    // Drop late in-flight dark wallpaper callback during transition
                                    return null;
                                }
                                boolean isRegionDark = Boolean.TRUE.equals(chain.getArg(0));
                                String pkg = mCurrentSysUiPkg;
                                if (pkg != null && !pkg.isEmpty() && !PKG_HOME.equals(pkg)) {
                                    mLastSettledDarkByPkg.put(
                                            buildTintCacheKey(pkg, mCurrentSysUiNight), !isRegionDark);
                                }
                            } catch (Throwable t) {
                                warn("sysui_sampling_cache_and_guard error: " + t.getMessage());
                            }
                            return chain.proceed();
                        });
                info("sysui hook installed: " + mOnRegionDarkness.getDeclaringClass().getSimpleName()
                        + ".onRegionDarknessChanged");
                ok++;
            }

            // SysUI Hook 4: Instant 0ms pre-tint on App launch using LIGHT_NAVIGATION_BARS / settled cache
            // so a pill resting white on dark Home wallpaper never appears white-on-white when opening a light App.
            Method mOnSysBarAttrs = ReflectUtil.findMethodByName(clsSysUiNavBar, "onSystemBarAttributesChanged", 8);
            hook(mOnSysBarAttrs)
                    .setId("sysui_launch_pretint")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        try {
                            onAfterSystemBarAttributesChanged(
                                    chain.getThisObject(),
                                    (Integer) chain.getArg(0),
                                    (Integer) chain.getArg(1),
                                    Boolean.TRUE.equals(chain.getArg(3)),
                                    (String) chain.getArg(6));
                        } catch (Throwable t) {
                            warn("sysui_launch_pretint error: " + t.getMessage());
                        }
                        return res;
                    });
            info("sysui hook installed: NavigationBar.onSystemBarAttributesChanged (0ms launch pre-tint)");
            ok++;
        } catch (Throwable t) {
            error("installSystemUiHooks failed", t);
        }
        info("SystemUI hook installation finished: " + ok + "/5 active");
    }

    private boolean isLumaSamplingCurrentlyAllowed() {
        if (mLumaSamplingAllowed) return true;
        long pausedAt = mLumaPausedUptimeMs;
        if (pausedAt > 0L && (SystemClock.uptimeMillis() - pausedAt) > SYSUI_LUMA_PAUSE_SAFETY_TTL_MS) {
            mLumaSamplingAllowed = true;
            mLumaPausedUptimeMs = 0L;
            return true;
        }
        return false;
    }

    private void restartSamplingListeners(Object nbt) throws Throwable {
        Object listenersObj = ReflectUtil.getObject(fNbtListeners, nbt);
        if (!(listenersObj instanceof List)) return;
        List<?> listeners = (List<?>) listenersObj;
        for (int i = 0; i < listeners.size(); i++) {
            Object listener = listeners.get(i);
            if (listener == null) continue;
            Object nb = extractNavigationBarFromListener(listener);
            if (nb == null) continue;
            Object rsh = ReflectUtil.getObject(fNbRegionSamplingHelper, nb);
            Object bounds = ReflectUtil.getObject(fNbSamplingBounds, nb);
            if (rsh != null && bounds instanceof Rect) {
                mRshStart.invoke(rsh, bounds);
            }
        }
    }

    private Object extractNavigationBarFromListener(Object listener) {
        for (Field f : listener.getClass().getDeclaredFields()) {
            try {
                f.setAccessible(true);
                Object val = f.get(listener);
                if (val != null && clsSysUiNavBar.isInstance(val)) {
                    return val;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private Method findLumaSamplingMethod(ClassLoader cl) {
        try {
            Class<?> clsCb = ReflectUtil.loadClass(
                    cl, "com.android.systemui.navigationbar.NavigationBarControllerImpl$1");
            return ReflectUtil.findMethod(clsCb, "setNavigationBarLumaSamplingEnabled", int.class, boolean.class);
        } catch (Throwable ignored) {
        }
        try {
            Class<?> clsCq = ReflectUtil.loadClass(cl, "com.android.systemui.statusbar.CommandQueue");
            return ReflectUtil.findMethod(clsCq, "setNavigationBarLumaSamplingEnabled", int.class, boolean.class);
        } catch (Throwable t) {
            warn("findLumaSamplingMethod failed: " + t.getMessage());
            return null;
        }
    }

    private Method findSamplingCallbackMethod(ClassLoader cl) {
        try {
            Class<?> clsCb = ReflectUtil.loadClass(
                    cl, "com.android.systemui.navigationbar.views.NavigationBar$9");
            return ReflectUtil.findMethod(clsCb, "onRegionDarknessChanged", boolean.class);
        } catch (Throwable ignored) {
        }
        // Fallback: probe NavigationBar$1..$20 for RegionSamplingHelper$SamplingCallback
        for (int i = 1; i <= 20; i++) {
            try {
                Class<?> c = ReflectUtil.loadClass(
                        cl, "com.android.systemui.navigationbar.views.NavigationBar$" + i);
                return ReflectUtil.findMethod(c, "onRegionDarknessChanged", boolean.class);
            } catch (Throwable ignored) {
            }
        }
        warn("findSamplingCallbackMethod failed: NavigationBar$* callback not found");
        return null;
    }

    private static String buildTintCacheKey(String pkg, boolean nightMode) {
        return pkg + (nightMode ? "#dark" : "#light");
    }

    private boolean isNightMode(Object navBar) {
        if (navBar == null || fNbContext == null) return mCurrentSysUiNight;
        try {
            Object ctxObj = ReflectUtil.getObject(fNbContext, navBar);
            if (ctxObj instanceof Context) {
                int uiMode = ((Context) ctxObj).getResources().getConfiguration().uiMode;
                boolean night = (uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
                mCurrentSysUiNight = night;
                return night;
            }
        } catch (Throwable ignored) {
        }
        return mCurrentSysUiNight;
    }

    private void onAfterSystemBarAttributesChanged(
            Object navBar, int displayId, int appearance, boolean navbarColorManagedByIme, String pkg)
            throws Throwable {
        if (navBar == null || displayId != 0) return;
        if (ReflectUtil.getInt(fNbNavBarMode, navBar) != NAV_BAR_MODE_GESTURAL) return;
        if (pkg == null || pkg.isEmpty()) return;

        boolean nightMode = isNightMode(navBar);
        String prevPkg = mCurrentSysUiPkg;
        mCurrentSysUiPkg = pkg;

        if (PKG_HOME.equals(pkg)) {
            mPreTintLockedForEntry = false;
            return;
        }

        boolean isNewAppEntry = !pkg.equals(prevPkg);
        long now = SystemClock.uptimeMillis();
        if (isNewAppEntry) {
            mCurrentAppEntryUptimeMs = now;
            mPreTintLockedForEntry = false;
        }

        // Single-shot per app entry: never flip pill color back and forth across subsequent
        // StartingWindow/MainActivity attribute updates during the same launch.
        if (mPreTintLockedForEntry) return;

        boolean inLaunchWindow = !isLumaSamplingCurrentlyAllowed()
                || (now - mCurrentAppEntryUptimeMs) < SYSUI_LAUNCH_PRETINT_WINDOW_MS;
        if (!inLaunchWindow) return;

        mPreTintLockedForEntry = true;

        // Priority 1: Real hardware-sampled color cache (keyed by package + day/night mode).
        // Never let legacy/stale APPEARANCE_LIGHT_NAVIGATION_BARS override a confirmed white pill (FALSE).
        Boolean cached = mLastSettledDarkByPkg.get(buildTintCacheKey(pkg, nightMode));
        Boolean wantDark = null;
        if (cached != null) {
            wantDark = cached;
        } else if (!nightMode && !navbarColorManagedByIme) {
            // Priority 2 (cold cache only, day mode): trust explicit LIGHT_NAVIGATION_BARS,
            // never guess bottom color from LIGHT_STATUS_BARS.
            boolean lightNav = (appearance & WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS) != 0;
            if (lightNav) {
                wantDark = Boolean.TRUE;
            }
        }

        if (wantDark == null) return;

        Object nbt = ReflectUtil.getObject(fNbNavBarTransitions, navBar);
        if (nbt == null) return;
        Object lbtc = ReflectUtil.getObject(fNbtLightTransCtrl, nbt);
        if (lbtc == null) return;

        if (fLbtcDarkIntensity != null) {
            float curIntensity = fLbtcDarkIntensity.getFloat(lbtc);
            if ((wantDark && curIntensity >= 0.99f) || (!wantDark && curIntensity <= 0.01f)) {
                return;
            }
        }

        mLbtcSetIconsDark.invoke(lbtc, wantDark, Boolean.FALSE, Boolean.FALSE);
    }

    // ============================================================================================
    // PART 3: Opt-in App-process E2E bypass & NBI init (unchanged, only for explicitly scoped apps)
    // ============================================================================================

    private void installOptInAppHooks(ClassLoader cl, String pkg) {
        int ok = 0;
        try {
            Class<?> clsPhoneWindow = ReflectUtil.loadClass(cl, "com.android.internal.policy.PhoneWindow");
            Class<?> clsDecorView = ReflectUtil.loadClass(cl, "com.android.internal.policy.DecorView");
            Class<?> clsDecorImmersive = ReflectUtil.loadClass(cl, "com.android.internal.policy.DecorViewImmersiveImpl");

            mDecorGetPhoneWindow = ReflectUtil.findMethod(clsDecorView, "getPhoneWindow");
            fPwEdgeToEdgeEnforced = ReflectUtil.findField(clsPhoneWindow, "mEdgeToEdgeEnforced");

            try {
                Class<?> clsNbiStub = ReflectUtil.loadClass(cl, "com.miui.nbi.MiuiNBIManagerStub");
                Class<?> clsNbiImpl = ReflectUtil.loadClass(cl, "com.android.internal.policy.MiuiNBIManagerImpl");
                mNbiStubGetInstance = ReflectUtil.findMethod(clsNbiStub, "getInstance");
                mNbiStubIsEnable = ReflectUtil.findMethod(clsNbiStub, "isNBIEnable", Context.class);
                mNbiStubInit = ReflectUtil.findMethod(clsNbiStub, "init", Context.class);
                fNbiImplIsEnable = ReflectUtil.findField(clsNbiImpl, "mIsNBIEnable");
                fNbiImplActivityRules = ReflectUtil.findField(clsNbiImpl, "mActivityRules");
                mNbiImplParseActivityRules = ReflectUtil.findMethod(clsNbiImpl, "parseActivityRules", String.class);
                mNbiImplRegisterGlobalObservers = ReflectUtil.findMethod(
                        clsNbiImpl, "registerGlobalObserversIfNeeded", Context.class);
            } catch (Throwable t) {
                warn("opt-in NBI impl reflection partial: " + t.getMessage());
            }

            Method mIsE2eEnforced = ReflectUtil.findMethod(
                    clsPhoneWindow, "isEdgeToEdgeEnforced",
                    ApplicationInfo.class, boolean.class, TypedArray.class);
            hook(mIsE2eEnforced)
                    .setId("app_bypass_e2e")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> Boolean.FALSE);
            info("opt-in app hook installed [" + pkg + "]: PhoneWindow.isEdgeToEdgeEnforced -> false");
            ok++;

            Method mOnAttached = ReflectUtil.findMethod(
                    clsDecorImmersive, "onAttachedToWindow", clsDecorView, Context.class);
            hook(mOnAttached)
                    .setId("app_nbi_attach")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            clearPhoneWindowEdgeToEdge(chain.getArg(0));
                            ensureAppNbiReady(chain.getArg(1));
                        } catch (Throwable t) {
                            warn("app_nbi_attach prep error: " + t.getMessage());
                        }
                        return chain.proceed();
                    });
            info("opt-in app hook installed [" + pkg + "]: DecorViewImmersiveImpl.onAttachedToWindow");
            ok++;
        } catch (Throwable t) {
            error("installOptInAppHooks failed for " + pkg, t);
        }
        info("opt-in app hook installation finished [" + pkg + "]: " + ok + "/2 active");
    }

    private void clearPhoneWindowEdgeToEdge(Object decorView) throws Throwable {
        if (decorView == null || mDecorGetPhoneWindow == null || fPwEdgeToEdgeEnforced == null) return;
        Object pw = mDecorGetPhoneWindow.invoke(decorView);
        if (pw != null) {
            ReflectUtil.setBoolean(fPwEdgeToEdgeEnforced, pw, false);
        }
    }

    private void ensureAppNbiReady(Object ctxObj) throws Throwable {
        if (!(ctxObj instanceof Context) || mNbiStubGetInstance == null) return;
        Context ctx = (Context) ctxObj;
        Object nbi = mNbiStubGetInstance.invoke(null);
        if (nbi == null) return;

        boolean enabled = mNbiStubIsEnable != null && Boolean.TRUE.equals(mNbiStubIsEnable.invoke(nbi, ctx));
        if (!enabled && mNbiStubInit != null) {
            mNbiStubInit.invoke(nbi, ctx);
            enabled = mNbiStubIsEnable != null && Boolean.TRUE.equals(mNbiStubIsEnable.invoke(nbi, ctx));
        }

        if (fNbiImplIsEnable != null && fNbiImplIsEnable.getDeclaringClass().isInstance(nbi)) {
            if (!enabled) {
                ReflectUtil.setBoolean(fNbiImplIsEnable, nbi, true);
                if (mNbiImplRegisterGlobalObservers != null) {
                    mNbiImplRegisterGlobalObservers.invoke(nbi, ctx);
                }
            }
            if (fNbiImplActivityRules != null && mNbiImplParseActivityRules != null) {
                Object rulesObj = ReflectUtil.getObject(fNbiImplActivityRules, nbi);
                boolean hasWildcard = (rulesObj instanceof Map) && ((Map<?, ?>) rulesObj).containsKey("*");
                if (!hasWildcard) {
                    mNbiImplParseActivityRules.invoke(nbi, DEFAULT_SF_ACTIVITY_RULES_JSON);
                }
            }
        }
    }

    private void info(String msg) {
        try {
            log(Log.INFO, TAG, msg);
        } catch (Throwable ignored) {
            Log.i(TAG, msg);
        }
    }

    private void warn(String msg) {
        try {
            log(Log.WARN, TAG, msg);
        } catch (Throwable ignored) {
            Log.w(TAG, msg);
        }
    }

    private void error(String msg, Throwable tr) {
        try {
            if (tr != null) log(Log.ERROR, TAG, msg, tr);
            else log(Log.ERROR, TAG, msg);
        } catch (Throwable ignored) {
            Log.e(TAG, msg, tr);
        }
    }
}
