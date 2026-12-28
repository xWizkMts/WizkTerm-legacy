// SPDX-License-Identifier: GPL-3.0-only
package w.wizkterm.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.text.TextUtils;
import android.widget.Toast;

import com.wizkterm.shared.logger.Logger;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import w.wizkterm.R;

import static com.wizkterm.shared.termux.TermuxConstants.TERMUX_PREFIX_DIR;

/** Run independently of bootstrap installation. A failed check must never reset the prefix. */
public final class AptHealthCheck {
    private static final Executor WORKER = Executors.newSingleThreadExecutor();

    private static final AptEnvironment.Permissions PERMISSIONS = new AptEnvironment.Permissions() {
        @Override
        public int mode(File file, boolean directory) throws IOException {
            try {
                int mode = Os.lstat(file.getPath()).st_mode;
                if (directory ? !OsConstants.S_ISDIR(mode) : !OsConstants.S_ISREG(mode))
                    throw new IOException(file.getPath());
                return mode & 07777;
            } catch (ErrnoException e) {
                if (e.errno == OsConstants.ENOENT) return -1;
                throw new IOException(e);
            }
        }

        @Override
        public void chmod(File file, int mode) throws IOException {
            try {
                Os.chmod(file.getPath(), mode);
            } catch (ErrnoException e) {
                throw new IOException(e);
            }
        }
    };

    private AptHealthCheck() {}

    public static void check(Activity activity, boolean manual) {
        run(activity, manual, null);
    }

    private static void run(Activity activity, boolean manual, List<String> approved) {
        WORKER.execute(() -> {
            try {
                AptEnvironment environment = new AptEnvironment(TERMUX_PREFIX_DIR, PERMISSIONS,
                    activity.getAssets().open("bootstrap-aarch64.zip"));
                if (approved != null) {
                    environment.repair(approved);
                    notify(activity, R.string.apt_repaired);
                    return;
                }

                List<String> changes = environment.inspect();
                if (changes.isEmpty()) {
                    if (manual) notify(activity, R.string.apt_healthy);
                    return;
                }
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    new AlertDialog.Builder(activity)
                        .setTitle(R.string.apt_check_title)
                        .setMessage(activity.getString(R.string.apt_check_changes, TextUtils.join("\n", changes)))
                        .setPositiveButton(R.string.apt_repair, (dialog, which) -> run(activity, true, changes))
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
                });
            } catch (AptEnvironment.Busy busy) {
                notify(activity, R.string.apt_busy);
            } catch (IOException | RuntimeException e) {
                Logger.logError("AptHealthCheck", e.toString());
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    new AlertDialog.Builder(activity)
                        .setTitle(R.string.apt_check_title)
                        .setMessage(activity.getString(approved == null ? R.string.apt_check_failed :
                            R.string.apt_repair_failed, e.getMessage()))
                        .setPositiveButton(R.string.bootstrap_error_try_again, (dialog, which) -> check(activity, true))
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
                });
            }
        });
    }

    private static void notify(Activity activity, int message) {
        activity.runOnUiThread(() -> {
            if (!activity.isFinishing() && !activity.isDestroyed())
                Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
        });
    }
}
