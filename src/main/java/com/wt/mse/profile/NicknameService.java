package com.wt.mse.profile;

import java.util.UUID;

/** Looks up a player's current name from an online source (the Mojang API). Blocking. */
public interface NicknameService
{
    sealed interface Result permits Found, NotFound, Failed {}

    record Found(String name) implements Result {}

    /** The account does not exist (deleted, or never was a premium account). */
    record NotFound() implements Result {}

    /** Temporary problem: no response, server error, or the API's rate limit was hit. Worth retrying later. */
    record Failed(boolean rateLimited) implements Result {}

    Result lookup(UUID uuid);
}
