package com.wt.mse;

import com.wt.mse.auth.AuthService;
import com.wt.mse.config.ModConfig;
import com.wt.mse.profile.ProfileService;
import com.wt.mse.stats.StatsRepository;
import com.wt.mse.web.WebServer;

/** Everything that exists while a server is running. Created when the server starts, discarded when it stops. */
public record ExplorerRuntime(ModConfig config, StatsRepository stats, ProfileService profiles, AuthService auth,
                              WebServer webServer)
{
    /** True if the page is served over HTTPS, or the admin said a reverse proxy handles it. */
    public boolean webServerIsSecure()
    {
        return (webServer != null && webServer.isHttps()) || config.trustProxy();
    }

    void stop()
    {
        if(webServer != null)
        {
            webServer.stop();
        }
        stats.close();
        profiles.stop();
    }
}
