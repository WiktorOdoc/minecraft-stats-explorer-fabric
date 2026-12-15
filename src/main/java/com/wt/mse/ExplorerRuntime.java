package com.wt.mse;

import com.wt.mse.auth.AuthService;
import com.wt.mse.config.ModConfig;
import com.wt.mse.profile.ProfileService;
import com.wt.mse.profile.SkinService;
import com.wt.mse.stats.StatsRepository;
import com.wt.mse.web.WebServer;

/** Everything that exists while a server is running. Created when the server starts, discarded when it stops. */
public record ExplorerRuntime(ModConfig config, StatsRepository stats, ProfileService profiles, SkinService skins,
                              AuthService auth, WebServer webServer)
{
    /** True if admins should be warned that the password travels unencrypted (and they did not turn that off). */
    public boolean shouldWarnInsecure()
    {
        boolean secure = (webServer != null && webServer.isHttps()) || config.trustProxy(); // the proxy does HTTPS
        return config.httpWarnings() && !secure;
    }

    void stop()
    {
        if(webServer != null)
        {
            webServer.stop();
        }
        stats.close();
        profiles.stop();
        skins.stop();
    }
}
