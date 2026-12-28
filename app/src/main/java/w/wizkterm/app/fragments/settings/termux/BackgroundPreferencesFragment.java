// SPDX-License-Identifier: GPL-3.0-only
package w.wizkterm.app.fragments.settings.termux;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

import androidx.annotation.Keep;
import androidx.core.app.NotificationManagerCompat;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;

import com.wizkterm.shared.android.PermissionUtils;
import com.wizkterm.shared.termux.TermuxConstants;

import w.wizkterm.R;

@Keep
public final class BackgroundPreferencesFragment extends PreferenceFragmentCompat {
    private Preference battery;
    private Preference notifications;

    @Override
    public void onCreatePreferences(Bundle state, String rootKey) {
        getPreferenceManager().setSharedPreferencesName("background_power");
        setPreferencesFromResource(R.xml.background_preferences, rootKey);
        confirmLongDuration(findPreference("auto_minutes"), false);
        confirmLongDuration(findPreference("manual_minutes"), true);
        battery = findPreference("battery_access");
        notifications = findPreference("service_notifications");
        battery.setVisible(Build.VERSION.SDK_INT >= Build.VERSION_CODES.M);
        battery.setOnPreferenceClickListener(preference -> {
            openBatterySettings();
            return true;
        });
        notifications.setOnPreferenceClickListener(preference -> {
            openNotificationSettings();
            return true;
        });
    }

    private void confirmLongDuration(ListPreference preference, boolean manual) {
        preference.setOnPreferenceChangeListener((row, value) -> {
            String choice = (String) value;
            int minutes = Integer.parseInt(choice);
            if ((minutes <= 120 && !(manual && minutes == 0)) || choice.equals(preference.getValue()))
                return true;
            new AlertDialog.Builder(requireContext())
                .setTitle(row.getTitle())
                .setMessage(R.string.background_long_warning)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> preference.setValue(choice))
                .show();
            return false;
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        battery.setSummary(PermissionUtils.checkIfBatteryOptimizationsDisabled(requireContext())
            ? R.string.background_battery_allowed : R.string.background_battery_limited);
        boolean enabled = notificationsAllowed() && !channelBlocked();
        notifications.setSummary(enabled ? R.string.background_notifications_on :
            R.string.background_notifications_off);
    }

    private boolean notificationsAllowed() {
        return NotificationManagerCompat.from(requireContext()).areNotificationsEnabled();
    }

    private boolean channelBlocked() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false;
        NotificationManager manager = (NotificationManager)
            requireContext().getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationChannel channel = manager.getNotificationChannel(TermuxConstants.TERMUX_APP_NOTIFICATION_CHANNEL_ID);
        return channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE;
    }

    // Only ask Android for an exemption in response to an explicit tap.
    @SuppressLint("BatteryLife")
    private void openBatterySettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        if (!PermissionUtils.checkIfBatteryOptimizationsDisabled(requireContext()) &&
            open(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, appUri()))) return;
        if (!open(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) appDetails();
    }

    private void openNotificationSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            String pkg = requireContext().getPackageName();
            if (notificationsAllowed() && channelBlocked() &&
                open(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, TermuxConstants.TERMUX_APP_NOTIFICATION_CHANNEL_ID))) return;
            if (open(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, pkg))) return;
        }
        appDetails();
    }

    private Uri appUri() {
        return Uri.fromParts("package", requireContext().getPackageName(), null);
    }

    private void appDetails() {
        if (!open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, appUri())))
            Toast.makeText(requireContext(), R.string.background_open_failed, Toast.LENGTH_LONG).show();
    }

    private boolean open(Intent intent) {
        try {
            startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException ignored) {
            return false;
        }
    }
}
