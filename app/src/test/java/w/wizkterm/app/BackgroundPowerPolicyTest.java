// SPDX-License-Identifier: GPL-3.0-only
package w.wizkterm.app;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;

public class BackgroundPowerPolicyTest {
    private static final long MIN = 60_000;
    private static final Set<String> COMMAND = Collections.singleton("terminal:452");
    private final BackgroundPowerPolicy power = new BackgroundPowerPolicy();

    @Test public void idleShellAndVisibleTerminalUseNoAutomaticLock() {
        assertEquals(0, power.automaticUntil(0, Collections.emptySet(), false, 60));
        assertEquals(0, power.automaticUntil(0, COMMAND, true, 60));
        assertEquals(140 * MIN, power.automaticUntil(80 * MIN, COMMAND, false, 60));
        assertEquals(0, power.automaticUntil(81 * MIN, Collections.emptySet(), false, 60));
    }

    @Test public void foregroundAndScreenChangesCannotRenewAnOldCommand() {
        assertEquals(60 * MIN, power.automaticUntil(0, COMMAND, false, 60));
        assertEquals(0, power.automaticUntil(10 * MIN, COMMAND, true, 60));
        assertEquals(60 * MIN, power.automaticUntil(59 * MIN, COMMAND, false, 60));
        assertEquals(0, power.automaticUntil(60 * MIN, COMMAND, false, 60));
        assertEquals(0, power.automaticUntil(65 * MIN, COMMAND, false, 60));
        assertEquals(126 * MIN, power.automaticUntil(66 * MIN,
            Collections.singleton("terminal:453"), false, 60));
    }

    @Test public void overlappingTasksHaveIndependentBudgets() {
        power.automaticUntil(0, COMMAND, false, 60);
        Set<String> both = new HashSet<>(Arrays.asList("terminal:452", "task:9"));
        assertEquals(80 * MIN, power.automaticUntil(20 * MIN, both, false, 60));
        assertEquals(60 * MIN, power.automaticUntil(22 * MIN, COMMAND, false, 60));
    }

    @Test public void changingSettingsUsesOriginalStartAndCanDisableAutomaticLocks() {
        assertEquals(60 * MIN, power.automaticUntil(0, COMMAND, false, 60));
        assertEquals(0, power.automaticUntil(5 * MIN, COMMAND, false, 0));
        assertEquals(15 * MIN, power.automaticUntil(6 * MIN, COMMAND, false, 15));
        assertEquals(0, power.automaticUntil(15 * MIN, COMMAND, false, 15));
        assertEquals(1440 * MIN, power.automaticUntil(16 * MIN, COMMAND, false, Integer.MAX_VALUE));
    }

    @Test public void releaseAndTimeoutAffectOnlyTheManualLock() {
        power.setManual(0, true);
        assertEquals(Long.MAX_VALUE, power.manualUntil(MIN, 0));
        assertEquals(61 * MIN, power.automaticUntil(MIN, COMMAND, false, 60));
        power.setManual(4 * MIN, true);
        assertEquals(15 * MIN, power.manualUntil(5 * MIN, 15));
        assertEquals(0, power.manualUntil(15 * MIN, 15));
        assertEquals(0, power.manualUntil(16 * MIN, 60));
        power.setManual(17 * MIN, true);
        power.setManual(18 * MIN, false);
        assertEquals(0, power.manualUntil(18 * MIN, 0));
        assertEquals(61 * MIN, power.automaticUntil(18 * MIN, COMMAND, false, 60));
    }

    @Test public void badValuesFallBackToConfiguredDefaults() {
        assertEquals(60, BackgroundPowerPolicy.minutes("broken", 60));
        assertEquals(60, BackgroundPowerPolicy.minutes("-1", 60));
        assertEquals(60, BackgroundPowerPolicy.minutes("1441", 60));
        assertEquals(1440, BackgroundPowerPolicy.minutes("1440", 60));
        assertEquals(0, BackgroundPowerPolicy.minutes("0", 60));
    }
}
