// SPDX-License-Identifier: GPL-3.0-only
package w.wizkterm.app;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Monotonic deadlines, adapted from AntiGem's WorkPowerPolicy for terminal process groups. */
final class BackgroundPowerPolicy {
    static final int DEFAULT_MINUTES = 60;
    static final int MAX_MINUTES = 24 * 60;

    private final Map<String, Long> firstBackground = new HashMap<>();
    private long manualStart = -1;

    static int minutes(String value, int fallback) {
        try {
            int parsed = Integer.parseInt(value);
            if (parsed >= 0 && parsed <= MAX_MINUTES) return parsed;
        } catch (NumberFormatException ignored) {
            // Fall back if a preference came from an incompatible version.
        }
        return fallback;
    }

    long automaticUntil(long now, Set<String> work, boolean visible, int minutes) {
        firstBackground.keySet().retainAll(work);
        if (visible || minutes <= 0) return 0;
        long until = 0;
        for (String id : work) {
            Long start = firstBackground.get(id);
            if (start == null) {
                start = now;
                firstBackground.put(id, start);
            }
            // Retain expired entries until that command exits, even across screen toggles.
            until = Math.max(until, start + Math.min(minutes, MAX_MINUTES) * 60_000L);
        }
        return until > now ? until : 0;
    }

    void setManual(long now, boolean enabled) {
        if (!enabled) manualStart = -1;
        else if (manualStart < 0) manualStart = now;
    }

    long manualUntil(long now, int minutes) {
        if (manualStart < 0) return 0;
        if (minutes == 0) return Long.MAX_VALUE;
        long end = manualStart + Math.min(minutes, MAX_MINUTES) * 60_000L;
        if (end > now) return end;
        manualStart = -1;
        return 0;
    }
}
