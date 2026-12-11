package de.robv.android.xposed;
public abstract class XC_MethodHook {
    public void beforeHookedMethod(MethodHookParam param) throws Throwable {}
    public void afterHookedMethod(MethodHookParam param) throws Throwable {}
    public static class MethodHookParam {
        public Object[] args;
        public Object thisObject;
        public java.lang.reflect.Member method;
        public Object result;
        public boolean returnEarly;
        public Throwable throwable;
    }
    public class Unhook {}
}
