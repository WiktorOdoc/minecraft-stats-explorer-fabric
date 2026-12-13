package com.wt.mse.mixin;

import com.wt.mse.StatsExplorer;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Every player joins through {@code placeNewPlayer}, real players and Carpet bots alike. */
@Mixin(PlayerList.class)
public abstract class PlayerListMixin
{
    @Inject(method = "placeNewPlayer", at = @At("TAIL"))
    private void mse$onPlayerJoined(Connection connection, ServerPlayer player, CommonListenerCookie cookie, CallbackInfo info)
    {
        StatsExplorer.onPlayerJoined(player);
    }
}
