package com.wt.mse.profile;

/**
 * What the server knows about someone who is online right now, copied on the server thread.
 *
 * @param name     their current name
 * @param textures the raw {@code textures} property of their game profile (see {@link SkinTextures}), or null if they
 *                 have none: offline-mode players and bots that are not real Mojang accounts
 */
public record OnlineProfile(String name, String textures)
{
}
