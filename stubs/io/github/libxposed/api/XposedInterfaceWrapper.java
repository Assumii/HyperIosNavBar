package io.github.libxposed.api;

import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.os.ParcelFileDescriptor;
import java.lang.reflect.Executable;

public class XposedInterfaceWrapper implements XposedInterface {
    public XposedInterfaceWrapper() {}

    @Override public final boolean deoptimize(Executable executable) { return false; }
    @Override public final int getApiVersion() { return LIB_API; }
    @Override public final String getFrameworkName() { return null; }
    @Override public final long getFrameworkProperties() { return 0L; }
    @Override public final String getFrameworkVersion() { return null; }
    @Override public final long getFrameworkVersionCode() { return 0L; }
    @Override public final ApplicationInfo getModuleApplicationInfo() { return null; }
    @Override public final SharedPreferences getRemotePreferences(String group) { return null; }
    @Override public final HookBuilder hook(Executable origin) { return null; }
    @Override public final HookBuilder hookClassInitializer(Class<?> origin) { return null; }
    @Override public final String[] listRemoteFiles() { return new String[0]; }
    @Override public final void log(int priority, String tag, String msg) {}
    @Override public final void log(int priority, String tag, String msg, Throwable tr) {}
    @Override public final ParcelFileDescriptor openRemoteFile(String name) { return null; }
}
