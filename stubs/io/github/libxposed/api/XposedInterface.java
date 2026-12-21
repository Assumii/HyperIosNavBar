package io.github.libxposed.api;

import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.os.ParcelFileDescriptor;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.util.List;

public interface XposedInterface {
    int API_101 = 101;
    int API_102 = 102;
    int LIB_API = 102;
    int PRIORITY_DEFAULT = 50;
    int PRIORITY_HIGHEST = 10000;
    int PRIORITY_LOWEST = -10000;

    enum ExceptionMode {
        DEFAULT,
        PASSTHROUGH,
        PROTECTIVE
    }

    interface Chain {
        Object getArg(int index);
        List<Object> getArgs();
        Executable getExecutable();
        Object getThisObject();
        Object proceed() throws Throwable;
        Object proceed(Object[] args) throws Throwable;
        Object proceedWith(Object thisObject) throws Throwable;
        Object proceedWith(Object thisObject, Object[] args) throws Throwable;
    }

    interface Hooker {
        Object intercept(Chain chain) throws Throwable;
    }

    interface HookHandle {
        Executable getExecutable();
        String getId();
        HookHandle replaceHook(Hooker hooker);
        void unhook();
    }

    interface HookBuilder {
        HookHandle intercept(Hooker hooker);
        HookBuilder setExceptionMode(ExceptionMode mode);
        HookBuilder setId(String id);
        HookBuilder setPriority(int priority);
    }

    boolean deoptimize(Executable executable);
    int getApiVersion();
    String getFrameworkName();
    long getFrameworkProperties();
    String getFrameworkVersion();
    long getFrameworkVersionCode();
    ApplicationInfo getModuleApplicationInfo();
    SharedPreferences getRemotePreferences(String group);
    HookBuilder hook(Executable origin);
    HookBuilder hookClassInitializer(Class<?> origin);
    String[] listRemoteFiles();
    void log(int priority, String tag, String msg);
    void log(int priority, String tag, String msg, Throwable tr);
    ParcelFileDescriptor openRemoteFile(String name);
}
