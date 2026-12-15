package com.wt.mse.profile;

/**
 * What the server knows about someone who is online right now, copied on the server thread.
 *
 * @param name     their current name
 * @param textures the raw {@code textures} property of their game profile (see {@link SkinTextures}), or null if they
 *                 have none: offline-mode players and bots that are not real Mojang accounts
 * @param nameConfirmed false if the name may be outdated: a bot whose Mojang profile could not be fetched has the
 *                      name that was typed in the command
 */
public record OnlineProfile(String name, String textures, boolean nameConfirmed)
{
    public OnlineProfile(String name, String textures)
    {
        this(name, textures, true);
    }
}
