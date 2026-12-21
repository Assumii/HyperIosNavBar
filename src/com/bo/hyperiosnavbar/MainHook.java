package com.bo.hyperiosnavbar;

import android.graphics.Insets;
import android.graphics.Rect;
import android.os.IBinder;
import android.util.Log;
import android.view.SurfaceControl;
import android.view.WindowManager;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

public final class MainHook extends XposedModule {
    private static final String TAG = "HyperIosNavBar";

    private static final int TRANSIT_FLAG_IS_RECENTS = 0x80;
    private static final int TRANSIT_OPEN = 1;
    private static final int TRANSIT_CLOSE = 2;
    private static final int TRANSIT_TO_FRONT = 3;
    private static final int TRANSIT_TO_BACK = 4;
    private static final int ACTIVITY_TYPE_STANDARD = 1;

    private static final int STATE_STARTED = 1;
    private static final int STATE_PLAYING = 2;

    // WindowManager.LayoutParams window type ranges & WindowInsets.Type / InsetsSource flags
    private static final int FIRST_APPLICATION_WINDOW = 1;
    private static final int LAST_SUB_WINDOW = 1999;
    private static final int NAV_BAR_OPACITY_FORCE_TRANSPARENT = 2;
    private static final int INSETS_TYPE_NAVIGATION_BARS = 1 << 1;
    private static final int INSETS_FLAG_SUPPRESS_SCRIM = 1;
    private static final int INSETS_FLAG_FORCE_CONSUMING = 4;

    // Tristate for NavigationBar0 WindowToken alpha managed by this module
    private static final int NAV_ALPHA_UNKNOWN = -1;
    private static final int NAV_ALPHA_VISIBLE = 0;
    private static final int NAV_ALPHA_HIDDEN = 1;

    private volatile ClassLoader mSystemClassLoader;
    private volatile WeakReference<Object> mAttachedOwner = new WeakReference<>(null);
    private volatile int mNavBarAlphaState = NAV_ALPHA_UNKNOWN;

    // Cached reflection handles for Transition / DisplayPolicy / WindowState / SurfaceControl.Transaction
    private Field fDpNavigationBar;
    private Field fDpFocusedWindow;
    private Field fDpSystemUiControllingWindow;
    private Field fDpNavBarOpacityMode;
    private Field fTransFlags;
    private Field fTransRecentsDisplayId;
    private Field fTransController;
    private Field fTransState;
    private Field fTransSyncId;
    private Field fTransTargets;
    private Field fChangeInfoContainer;
    private Field fTcNavBarAttached;
    private Field fTcAtm;
    private Field fAtmRootWindowContainer;
    private Field fWsToken;
    private Field fWsAttrs;
    private Field fWsIsImWindow;
    private Field fWtWindowType;
    private Field fWcDisplayContent;
    private Field fWcTransitionController;
    private Field fDcWmService;
    private Field fDcIsDefaultDisplay;
    private Field fTaskInfoDisplayId;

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

    // Cached reflection handles for universal InsetsPolicy / InsetsState / InsetsSource immersion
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
    private Method mSrcGetAttachedInsets;
    private Method mSrcSetFrame;
    private Method mSrcSetVisibleFrame;
    private Method mSrcSetAttachedInsets;
    private Method mSrcSetBoundingRects;
    private Method mSrcSetFlags;

    public MainHook() {
        super();
    }

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        info("module loaded: v1.2.0 process=" + param.getProcessName()
                + " systemServer=" + param.isSystemServer()
                + " api=" + getApiVersion()
                + " fw=" + getFrameworkName() + " " + getFrameworkVersion());
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        ClassLoader cl = param.getClassLoader();
        mSystemClassLoader = cl;
        info("onSystemServerStarting: installing hooks (v1.2.0)");
        installAllHooks(cl);
    }

    @Override
    public boolean onHotReloading(HotReloadingParam param) {
        param.setSavedInstanceState(mSystemClassLoader);
        info("onHotReloading: saving system ClassLoader");
        return true;
    }

    @Override
    public void onHotReloaded(HotReloadedParam param) {
        info("onHotReloaded: v1.2.0 process=" + param.getProcessName());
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
        mNavBarAlphaState = NAV_ALPHA_UNKNOWN;
        if (cl != null) {
            mSystemClassLoader = cl;
            installAllHooks(cl);
        } else {
            error("onHotReloaded: unable to recover system_server ClassLoader", null);
        }
    }

    private void installAllHooks(ClassLoader cl) {
        int ok = 0;
        if (initCoreReflection(cl)) {
            if (hookForceAttachNavBar(cl)) ok++;
            if (hookLaunchAttachNavBar(cl)) ok++;
            if (hookHomeHandleVisibility(cl)) ok++;
            if (hookRestoreNavBarWithoutFade(cl)) ok++;
            ok += hookUniversalImmersiveNavBarInsets(cl);
        }
        info("hook installation finished: " + ok + "/6 active");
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
            fDpNavBarOpacityMode = ReflectUtil.findField(clsDisplayPolicy, "mNavBarOpacityMode");
            fTransFlags = ReflectUtil.findField(clsTransition, "mFlags");
            fTransRecentsDisplayId = ReflectUtil.findField(clsTransition, "mRecentsDisplayId");
            fTransController = ReflectUtil.findField(clsTransition, "mController");
            fTransState = ReflectUtil.findField(clsTransition, "mState");
            fTransSyncId = ReflectUtil.findField(clsTransition, "mSyncId");
            fTransTargets = ReflectUtil.findField(clsTransition, "mTargets");
            fChangeInfoContainer = ReflectUtil.findField(clsChangeInfo, "mContainer");
            fTcNavBarAttached = ReflectUtil.findField(clsTransitionController, "mNavigationBarAttachedToApp");
            fTcAtm = ReflectUtil.findField(clsTransitionController, "mAtm");
            fAtmRootWindowContainer = ReflectUtil.findField(clsAtm, "mRootWindowContainer");
            fWsToken = ReflectUtil.findField(clsWindowState, "mToken");
            fWsAttrs = ReflectUtil.findField(clsWindowState, "mAttrs");
            fWsIsImWindow = ReflectUtil.findField(clsWindowState, "mIsImWindow");
            fWtWindowType = ReflectUtil.findField(clsWindowToken, "windowType");
            fWcDisplayContent = ReflectUtil.findField(clsWindowContainer, "mDisplayContent");
            fWcTransitionController = ReflectUtil.findField(clsWindowContainer, "mTransitionController");
            fDcWmService = ReflectUtil.findField(clsDisplayContent, "mWmService");
            fDcIsDefaultDisplay = ReflectUtil.findField(clsDisplayContent, "isDefaultDisplay");
            fTaskInfoDisplayId = ReflectUtil.findField(clsTaskInfo, "displayId");

            mDcGetDisplayPolicy = ReflectUtil.findMethod(clsDisplayContent, "getDisplayPolicy");
            mDcGetAsyncRotationController = ReflectUtil.findMethod(clsDisplayContent, "getAsyncRotationController");
            mDcGetImeContainer = ReflectUtil.findMethod(clsDisplayContent, "getImeContainer");
            mDcGetPendingTransaction = ReflectUtil.findMethod(clsDisplayContent, "getPendingTransaction");
            mDpShouldAttachNavBar = ReflectUtil.findMethod(clsDisplayPolicy, "shouldAttachNavBarToAppDuringTransition");
            mDpGetNavigationBar = ReflectUtil.findMethod(clsDisplayPolicy, "getNavigationBar");
            mDpHasSideGestures = ReflectUtil.findMethod(clsDisplayPolicy, "hasSideGestures");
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
    private boolean hookForceAttachNavBar(ClassLoader cl) {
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

    // Hook 2: Attach NavigationBar0 during Home->App launch AND restore alpha=1f on frame 0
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
        if ((flags & TRANSIT_FLAG_IS_RECENTS) == 0) return;

        int recentsDisplayId = ReflectUtil.getInt(fTransRecentsDisplayId, transition);
        if (recentsDisplayId < 0) return;

        Object controller = ReflectUtil.getObject(fTransController, transition);
        if (controller == null) return;

        Object dp = mDcGetDisplayPolicy.invoke(dc);
        if (dp == null) return;

        // If native code already matched a CLOSE/TO_BACK standard task, record ownership and ensure alpha=1f
        Object closingWC = findStandardTaskWC(info, recentsDisplayId, true);
        if (closingWC != null) {
            if (ReflectUtil.getBoolean(fTcNavBarAttached, controller)) {
                mAttachedOwner = new WeakReference<>(transition);
                ensureNavTokenAlphaOnPendingTx(dc, dp, 1.0f, false);
            }
            return;
        }

        // Otherwise check OPEN/TO_FRONT standard task (Home/Recents launching an App)
        if (!Boolean.TRUE.equals(mDpShouldAttachNavBar.invoke(dp))) return;
        if (mDcGetAsyncRotationController.invoke(dc) != null) return;

        Object openingWC = findStandardTaskWC(info, recentsDisplayId, false);
        if (openingWC == null) return;
        if (Boolean.TRUE.equals(mWcInMultiWindowMode.invoke(openingWC))) return;

        Object navWindow = mDpGetNavigationBar.invoke(dp);
        if (navWindow == null) return;
        Object navToken = ReflectUtil.getObject(fWsToken, navWindow);
        if (navToken == null) return;

        SurfaceControl navSc = (SurfaceControl) mWtGetSurfaceControl.invoke(navToken);
        SurfaceControl topSc = (SurfaceControl) mWcGetSurfaceControl.invoke(openingWC);
        if (navSc == null || !navSc.isValid() || topSc == null || !topSc.isValid()) return;

        ReflectUtil.setBoolean(fTcNavBarAttached, controller, true);
        mAttachedOwner = new WeakReference<>(transition);
        mWtCancelAnimation.invoke(navToken);

        Object tx = mWtGetPendingTransaction.invoke(navToken);
        if (tx == null) return;
        mScTxReparent.invoke(tx, navSc, topSc);
        mScTxSetAlpha.invoke(tx, navSc, 1.0f);
        mScTxShow.invoke(tx, navSc);
        mNavBarAlphaState = NAV_ALPHA_VISIBLE;

        Object imeContainer = mDcGetImeContainer.invoke(dc);
        boolean imeVisible = imeContainer != null && Boolean.TRUE.equals(mImeIsVisible.invoke(imeContainer));
        if (imeVisible) {
            SurfaceControl imeSc = (SurfaceControl) mImeGetSurfaceControl.invoke(imeContainer);
            if (imeSc != null && imeSc.isValid()) {
                mScTxSetRelativeLayer.invoke(tx, navSc, imeSc, 1);
            } else {
                mScTxSetLayer.invoke(tx, navSc, Integer.MAX_VALUE);
            }
        } else {
            mScTxSetLayer.invoke(tx, navSc, Integer.MAX_VALUE);
        }

        mTransSendLumaSampling.invoke(transition, dc, Boolean.FALSE);
        info("attached navBar on launch transition syncId=" + ReflectUtil.getInt(fTransSyncId, transition));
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

    // Hook 3A: Control Home pill visibility directly via WindowToken SurfaceControl alpha.
    // Never hides while mNavigationBarAttachedToApp==true (keeps pill on dragged app card),
    // and avoids SystemUI's 200ms Folme fade-in lag on app launch.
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

        boolean shouldHide;
        if (attached) {
            // Pill is attached to an animating/dragged app card: keep it visible!
            shouldHide = false;
        } else {
            shouldHide = Boolean.TRUE.equals(mWsIsActivityTypeHome.invoke(winCandidate));
        }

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

    // Hook 3B: Direct reparent restore without 266ms fade-in leash + atomic alpha=0f on Home return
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

        // Prevent a stale finishing transition from detaching a newer active transition's navbar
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
            return false;
        }

        Object dp = mDcGetDisplayPolicy.invoke(dc);
        Object navWindow = dp != null ? mDpGetNavigationBar.invoke(dp) : null;
        if (navWindow == null) {
            ReflectUtil.setBoolean(fTcNavBarAttached, controller, false);
            mAttachedOwner.clear();
            mTransSendLumaSampling.invoke(transition, dc, Boolean.TRUE);
            return true;
        }

        Object navToken = ReflectUtil.getObject(fWsToken, navWindow);
        if (navToken == null) {
            ReflectUtil.setBoolean(fTcNavBarAttached, controller, false);
            mAttachedOwner.clear();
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
            return false;
        }

        boolean returningToHome = isReturningToHomeOrRecents(transition, dp);

        ReflectUtil.setBoolean(fTcNavBarAttached, controller, false);
        mAttachedOwner.clear();
        mTransSendLumaSampling.invoke(transition, dc, Boolean.TRUE);
        mWsSetSurfaceTranslationY.invoke(navWindow, 0);
        mWtCancelAnimation.invoke(navToken);

        int lastLayer = (Integer) mWtGetLastLayer.invoke(navToken);
        mScTxSetAlpha.invoke(tx, navSc, returningToHome ? 0.0f : 1.0f);
        mScTxSetLayer.invoke(tx, navSc, lastLayer);
        mScTxReparent.invoke(tx, navSc, parentSc);
        mNavBarAlphaState = returningToHome ? NAV_ALPHA_HIDDEN : NAV_ALPHA_VISIBLE;

        Object wms = ReflectUtil.getObject(fDcWmService, dc);
        if (wms != null) {
            mWmsScheduleAnimationLocked.invoke(wms);
        }
        return true;
    }

    private boolean isReturningToHomeOrRecents(Object transition, Object dp) throws Throwable {
        List<?> targets = (List<?>) ReflectUtil.getObject(fTransTargets, transition);
        if (targets != null) {
            for (int i = 0; i < targets.size(); i++) {
                Object ci = targets.get(i);
                if (ci == null) continue;
                Object container = ReflectUtil.getObject(fChangeInfoContainer, ci);
                if (container == null) continue;
                Object task = mWcAsTask.invoke(container);
                if (task != null && Boolean.TRUE.equals(mWcIsActivityTypeHomeOrRecents.invoke(task))) {
                    // Exact match to AOSP Transition.legacyRestoreNavigationBarFromApp:
                    // true when returning to Home/Recents, false when launching/returning to an App.
                    return Boolean.TRUE.equals(mTaskIsVisibleRequested.invoke(task));
                }
            }
        }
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

    // Hooks 4A & 4B: App-agnostic universal immersive gesture bar at the InsetsPolicy layer.
    // Strips TYPE_NAVIGATION_BARS inset frame/attachedInsets for ALL application windows (1..1999,
    // excluding Home/Recents, IME, and SystemUI >=2000) when in gesture navigation mode.
    // No per-app detection, no whitelist, no targetSdk hacks: every app renders edge-to-edge behind
    // the gesture pill while IME, Launcher dock, SystemUI, and gesture zones stay untouched.
    private int hookUniversalImmersiveNavBarInsets(ClassLoader cl) {
        int installed = 0;
        try {
            Class<?> clsInsetsPolicy = ReflectUtil.loadClass(cl, "com.android.server.wm.InsetsPolicy");
            Class<?> clsWindowState = ReflectUtil.loadClass(cl, "com.android.server.wm.WindowState");
            Class<?> clsWindowToken = ReflectUtil.loadClass(cl, "com.android.server.wm.WindowToken");
            Class<?> clsInsetsState = ReflectUtil.loadClass(cl, "android.view.InsetsState");
            Class<?> clsInsetsSource = ReflectUtil.loadClass(cl, "android.view.InsetsSource");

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
            mSrcSetFrame = ReflectUtil.findMethod(clsInsetsSource, "setFrame",
                    int.class, int.class, int.class, int.class);
            mSrcSetVisibleFrame = ReflectUtil.findMethod(clsInsetsSource, "setVisibleFrame", Rect.class);

            // Android 17+ optional APIs on InsetsSource (gracefully resolved if present)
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
                    .setId("universal_immersive_insets_window")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        if (result == null) return null;
                        try {
                            Object policy = chain.getThisObject();
                            Object targetWin = chain.getArg(0);
                            if (shouldStripNavBarInsetsForWindow(policy, targetWin)) {
                                return stripNavBarInsets(result, true);
                            }
                        } catch (Throwable t) {
                            warn("universal_immersive_insets_window error: " + t.getMessage());
                        }
                        return result;
                    });
            info("hook installed: InsetsPolicy.adjustInsetsForWindow (universal immersive)");
            installed++;

            Method mGetForMetrics = ReflectUtil.findMethod(
                    clsInsetsPolicy, "getInsetsForWindowMetrics", clsWindowToken, clsInsetsState);
            hook(mGetForMetrics)
                    .setId("universal_immersive_insets_metrics")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        try {
                            Object policy = chain.getThisObject();
                            Object token = chain.getArg(0);
                            Object outState = chain.getArg(1);
                            if (outState != null && shouldStripNavBarInsetsForToken(policy, token)) {
                                stripNavBarInsets(outState, false);
                            }
                        } catch (Throwable t) {
                            warn("universal_immersive_insets_metrics error: " + t.getMessage());
                        }
                        return res;
                    });
            info("hook installed: InsetsPolicy.getInsetsForWindowMetrics (universal immersive)");
            installed++;
        } catch (Throwable t) {
            error("hookUniversalImmersiveNavBarInsets failed", t);
        }
        return installed;
    }

    private boolean isGestureNavOnDefaultDisplay(Object insetsPolicy) throws Throwable {
        if (insetsPolicy == null) return false;
        Object dc = ReflectUtil.getObject(fIpDisplayContent, insetsPolicy);
        if (dc == null || !ReflectUtil.getBoolean(fDcIsDefaultDisplay, dc)) return false;
        Object dp = ReflectUtil.getObject(fIpPolicy, insetsPolicy);
        if (dp == null) return false;
        if (ReflectUtil.getInt(fDpNavBarOpacityMode, dp) == NAV_BAR_OPACITY_FORCE_TRANSPARENT) {
            return true;
        }
        return Boolean.TRUE.equals(mDpHasSideGestures.invoke(dp));
    }

    private boolean shouldStripNavBarInsetsForWindow(Object insetsPolicy, Object targetWin) throws Throwable {
        if (targetWin == null || !isGestureNavOnDefaultDisplay(insetsPolicy)) return false;
        if (ReflectUtil.getBoolean(fWsIsImWindow, targetWin)) return false;
        WindowManager.LayoutParams attrs = (WindowManager.LayoutParams) ReflectUtil.getObject(fWsAttrs, targetWin);
        if (attrs == null) return false;
        int type = attrs.type;
        if (type < FIRST_APPLICATION_WINDOW || type > LAST_SUB_WINDOW) return false;
        return !Boolean.TRUE.equals(mWcIsActivityTypeHomeOrRecents.invoke(targetWin));
    }

    private boolean shouldStripNavBarInsetsForToken(Object insetsPolicy, Object token) throws Throwable {
        if (token == null || !isGestureNavOnDefaultDisplay(insetsPolicy)) return false;
        int windowType = ReflectUtil.getInt(fWtWindowType, token);
        if (windowType < FIRST_APPLICATION_WINDOW || windowType > LAST_SUB_WINDOW) return false;
        return !Boolean.TRUE.equals(mWcIsActivityTypeHomeOrRecents.invoke(token));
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
