package com.wt.mse;

import com.wt.mse.auth.AuthService;
import com.wt.mse.config.ModConfig;
import com.wt.mse.profile.ProfileService;
import com.wt.mse.profile.SkinService;
import com.wt.mse.stats.StatAdjustments;
import com.wt.mse.stats.StatsRepository;
import com.wt.mse.web.WebServer;

import java.util.concurrent.CompletableFuture;

/**
 * Everything that exists while a server is running. Created when the server starts, discarded when it stops.
 *
 * @param webServer completes once the web server has started in the background, with null if it did not start
 */
public record ExplorerRuntime(ModConfig config, StatsRepository stats, StatAdjustments adjustments, ProfileService profiles,
                              SkinService skins, AuthService auth, CompletableFuture<WebServer> webServer)
{
    /** True if admins should be warned that the password travels unencrypted (and they did not turn that off). */
    public boolean shouldWarnInsecure()
    {
        // With HTTPS enabled but broken the page does not start at all, so the setting alone decides.
        boolean secure = config.httpsEnabled() || config.trustProxy(); // with trust-proxy, the proxy does HTTPS
        return config.httpWarnings() && !secure;
    }

    void stop()
    {
        // If the web server is still starting, it is stopped as soon as it has started.
        webServer.thenAccept(web -> { if(web != null) web.stop(); });
        stats.close();
        profiles.stop();
        skins.stop();
    }
}
