package io.github.libxposed.api;

import android.app.AppComponentFactory;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;
import java.util.List;

public interface XposedModuleInterface {
    interface ModuleLoadedParam {
        String getProcessName();
        boolean isSystemServer();
    }

    interface SystemServerStartingParam {
        ClassLoader getClassLoader();
    }

    interface PackageLoadedParam {
        ApplicationInfo getApplicationInfo();
        ClassLoader getDefaultClassLoader();
        String getPackageName();
        boolean isFirstPackage();
    }

    interface PackageReadyParam extends PackageLoadedParam {
        AppComponentFactory getAppComponentFactory();
        ClassLoader getClassLoader();
    }

    interface HotReloadingParam {
        Bundle getExtras();
        void setSavedInstanceState(Object state);
    }

    interface HotReloadedParam extends ModuleLoadedParam {
        Bundle getExtras();
        List<XposedInterface.HookHandle> getOldHookHandles();
        Object getSavedInstanceState();
    }

    default void onModuleLoaded(ModuleLoadedParam param) {}
    default void onSystemServerStarting(SystemServerStartingParam param) {}
    default void onPackageLoaded(PackageLoadedParam param) {}
    default void onPackageReady(PackageReadyParam param) {}
    default boolean onHotReloading(HotReloadingParam param) { return true; }
    default void onHotReloaded(HotReloadedParam param) {}
}
