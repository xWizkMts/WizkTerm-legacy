// SPDX-License-Identifier: GPL-3.0-only
package w.wizkterm.app;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import androidx.core.content.ContextCompat;

import com.wizkterm.shared.shell.command.runner.app.AppShell;
import com.wizkterm.shared.termux.shell.TermuxShellManager;
import com.wizkterm.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.wizkterm.terminal.TerminalSession;

import java.util.HashSet;
import java.util.Set;

/** Owned by TermuxService. All changes and PTY queries run on its main thread. */
final class BackgroundPower implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static final String TAG = "WizkTermPower";
    private final Context context;
    private final PowerManager power;
    private final SharedPreferences prefs;
    private final TermuxShellManager shells;
    private final Runnable notifyChange;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final BackgroundPowerPolicy policy = new BackgroundPowerPolicy();
    private final CpuLock automatic = new CpuLock("w.wizkterm:command");
    private final CpuLock manual = new CpuLock("w.wizkterm:manual");
    private WifiManager.WifiLock wifi;
    private boolean visible;
    private boolean closed;

    private final Runnable timer = () -> refresh(true);
    private final Runnable settled = () -> refresh(true);
    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            visibilityChanged();
        }
    };

    BackgroundPower(Context context, TermuxShellManager shells, Runnable notifyChange) {
        this.context = context.getApplicationContext();
        this.shells = shells;
        this.notifyChange = notifyChange;
        power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        prefs = context.getSharedPreferences("background_power", Context.MODE_PRIVATE);
        prefs.registerOnSharedPreferenceChangeListener(this);
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        ContextCompat.registerReceiver(this.context, screen, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        refresh(true);
    }

    void setVisible(boolean visible) {
        this.visible = visible;
        visibilityChanged();
    }

    private void visibilityChanged() {
        if (closed) return;
        handler.removeCallbacks(settled);
        refresh(true);
        // A user may press Home immediately after Enter, before the shell hands off its PTY.
        if ((!visible || !power.isInteractive()) && !shells.mTermuxSessions.isEmpty())
            handler.postDelayed(settled, 1000);
    }

    boolean manualHeld() { return manual.held(); }
    boolean automaticHeld() { return automatic.held(); }

    void setManual(boolean enabled) {
        if (enabled && !manual.held()) policy.setManual(0, false);
        policy.setManual(SystemClock.elapsedRealtime(), enabled);
    }

    private Set<String> activeJobs() {
        Set<String> jobs = new HashSet<>();
        for (AppShell task : shells.mTermuxTasks) {
            jobs.add("task:" + task.getExecutionCommand().id);
        }
        for (TermuxSession session : shells.mTermuxSessions) {
            TerminalSession terminal = session.getTerminalSession();
            if (terminal == null || !terminal.isRunning()) continue;
            if (session.getExecutionCommand().isPluginExecutionCommand) {
                jobs.add("plugin:" + terminal.mHandle);
            } else {
                int group = terminal.getForegroundJobGroup();
                if (group > 0) jobs.add(terminal.mHandle + ":" + group);
            }
        }
        return jobs;
    }

    void onJobsChanged() {
        refresh(false); // The caller also updates the counts in the notification.
    }

    private void refresh(boolean notify) {
        if (closed) return;
        handler.removeCallbacks(timer);
        long now = SystemClock.elapsedRealtime();
        int autoMinutes = BackgroundPowerPolicy.minutes(prefs.getString("auto_minutes", "60"),
            BackgroundPowerPolicy.DEFAULT_MINUTES);
        int manualMinutes = BackgroundPowerPolicy.minutes(prefs.getString("manual_minutes", "0"), 0);
        long autoUntil = policy.automaticUntil(now, activeJobs(), visible && power.isInteractive(), autoMinutes);
        long manualUntil = policy.manualUntil(now, manualMinutes);
        boolean autoChanged = automatic.apply(autoUntil);
        boolean manualChanged = manual.apply(manualUntil);
        if (!manual.held()) policy.setManual(now, false);
        // Keep the existing manual Wi-Fi behavior. Modern low-latency mode is foreground-only.
        setWifi(prefs.getBoolean("wifi_lock", true) &&
            (manual.held() || (automatic.held() && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)));

        // Only sample the PTY while a background job owns a timed lock. Idle shells never poll.
        long next = manual.held() ? manualUntil : Long.MAX_VALUE;
        if (automatic.held()) next = Math.min(next, Math.min(autoUntil, now + 4000));
        if (next != Long.MAX_VALUE)
            handler.postDelayed(timer, Math.max(1, next - SystemClock.elapsedRealtime()));
        if (notify && (autoChanged || manualChanged)) notifyChange.run();
    }

    @SuppressWarnings("deprecation")
    private void setWifi(boolean enabled) {
        try {
            if (enabled && (wifi == null || !wifi.isHeld())) {
                WifiManager wm = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
                if (wm == null) return;
                wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "w.wizkterm:wifi");
                wifi.setReferenceCounted(false);
                wifi.acquire();
            } else if (!enabled && wifi != null) {
                if (wifi.isHeld()) wifi.release();
                wifi = null;
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "Wi-Fi lock unavailable", error);
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        handler.removeCallbacksAndMessages(null);
        prefs.unregisterOnSharedPreferenceChangeListener(this);
        automatic.apply(0);
        manual.apply(0);
        setWifi(false);
        context.unregisterReceiver(screen);
    }

    private final class CpuLock {
        final String tag;
        PowerManager.WakeLock lock;
        long deadline;

        CpuLock(String tag) { this.tag = tag; }

        boolean held() { return lock != null && lock.isHeld(); }

        @SuppressLint("WakelockTimeout")
        boolean apply(long until) {
            boolean wasActive = deadline != 0;
            if (deadline == until && wasActive == held()) return false;
            try {
                if (held()) lock.release();
                deadline = 0;
                long remaining = until - SystemClock.elapsedRealtime();
                if (remaining > 0) {
                    lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag);
                    lock.setReferenceCounted(false);
                    if (until == Long.MAX_VALUE) lock.acquire(); // Explicit manual mode only.
                    else lock.acquire(remaining);
                    deadline = until;
                }
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not change CPU lock", error);
            }
            return wasActive != held();
        }
    }
}
