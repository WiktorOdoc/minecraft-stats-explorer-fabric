package com.wt.mse.profile;

public enum PlayerKind
{
    /** Joined as a real player at least once, or nothing is known about it. */
    PLAYER,
    /** Only ever joined as a bot (e.g. a Carpet fake player), marked as one, or an offline-mode UUID on an online-mode server. */
    BOT
}
