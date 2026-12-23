package com.wt.mse.services;

import com.wt.mse.model.Player;

import java.util.Locale;

/**
 * Sorting now happens in the browser on the raw numbers, so the string comparators the Swing tables needed are gone.
 * The leading padding the Swing tables used for alignment is gone too.
 */
public class StatFormattingService
{
    public boolean isTimeStat(String category, String stat)
    {
        return "custom".equals(category) && (stat.contains("time_") || stat.contains("_time"))
                || Player.AVERAGES.equals(category) && stat.endsWith("_duration");
    }

    public boolean isDistanceStat(String category, String stat)
    {
        return "custom".equals(category) && stat.endsWith("_one_cm")
                || Player.TOTALS.equals(category) && stat.startsWith("minecraft:distance"); // distance, distance_on_foot
    }

    public boolean isRatioStat(String category, String stat)
    {
        return Player.AVERAGES.equals(category) && stat.endsWith("_ratio");
    }

    public String formatRatio(long hundredths)
    {
        return String.format(Locale.ROOT, "%.2f", hundredths / 100.0);
    }

    public String formatTime(long time) //format time in x hr, y min, z sec
    {
        long timeInSeconds = time / 20;          //total time in seconds, tick is 0.05s
        long seconds = timeInSeconds % 60;
        long minutes = (timeInSeconds / 60) % 60;
        long hours = timeInSeconds / 3600;
        return hours + " hr, " + minutes + " min, " + seconds + " sec";
    }

    public String formatDistance(long distance) //distance is in cm
    {
        long cm = distance % 100;
        long meters = (distance / 100) % 1000;
        long kilometers = (distance / 100000);
        return kilometers + " km, " + meters + " m, " + cm + " cm";
    }
}
