package com.bSHongbao;

import bukkit.com.rylinaux.plugman.api.PlugManAPI;
import bukkit.com.rylinaux.plugman.api.GentleUnload;
import org.bukkit.plugin.Plugin;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Optional 3.2.1 API. Never bundles or modifies PlugMan classes. */
final class PlugManBridge implements AutoCloseable {
    private final Plugin plugin;
    private final GentleUnload hook;
    private Map<Plugin,GentleUnload> registrations;
    PlugManBridge(Plugin plugin,BooleanSupplier allow){this.plugin=plugin;hook=allow::getAsBoolean;}
    @SuppressWarnings("unchecked") void install(){
        // 3.2.1 exposes add + a COPY getter, but no removal API. Resolve cleanup before registering.
        try{
            var field=PlugManAPI.class.getDeclaredField("gentleUnloads");field.setAccessible(true);
            registrations=(Map<Plugin,GentleUnload>)field.get(null);
        }catch(ReflectiveOperationException|RuntimeException error){throw new IllegalStateException("无法核对PlugManX3.2.1的卸载钩子清理",error);}
        if(!PlugManAPI.pleaseAddMeToGentleUnload(plugin,hook))throw new IllegalStateException("已有同实例卸载钩子");
    }
    @Override public void close(){if(registrations!=null){registrations.remove(plugin,hook);registrations=null;}}
}
