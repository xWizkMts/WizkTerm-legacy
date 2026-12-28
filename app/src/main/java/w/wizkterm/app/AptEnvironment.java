// SPDX-License-Identifier: GPL-3.0-only
package w.wizkterm.app;

import com.google.common.io.ByteSource;
import com.google.common.io.ByteStreams;
import com.google.common.io.Files;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Only these app-owned helpers may be restored. Never bootstrap over an existing prefix. */
final class AptEnvironment {
    private static final String RELOCATOR = "libexec/wizkterm/relocate-debs";
    private static final String AM = "libexec/termux-am/am.apk";
    private static final String DPKG = "bin/dpkg";
    private static final String DB = "var/lib/dpkg/";
    private static final String DIVERSIONS = DB + "diversions";

    interface Permissions {
        // Return -1 for ENOENT. Reject symlinks and unexpected file types.
        int mode(File file, boolean directory) throws IOException;
        void chmod(File file, int mode) throws IOException;
    }

    static final class Busy extends IOException {}

    private final File prefix;
    private final Permissions permissions;
    private final Map<String, byte[]> helpers = new LinkedHashMap<>();

    AptEnvironment(File prefix, Permissions permissions, InputStream bootstrap) throws IOException {
        this.prefix = prefix;
        this.permissions = permissions;
        // The build tool emits these entries first. Never use ZIP paths as output paths.
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(bootstrap))) {
            for (String name : new String[]{RELOCATOR, AM, DPKG}) {
                ZipEntry entry = zip.getNextEntry();
                if (entry == null || !name.equals(entry.getName())) throw new IOException(name);
                byte[] bytes = ByteStreams.toByteArray(zip);
                if (bytes.length == 0) throw new IOException(name);
                helpers.put(name, bytes);
            }
        }
    }

    private File file(String name) {
        return new File(prefix, name);
    }

    private int expectedMode(String name) {
        return name.equals(AM) ? 0400 : 0700;
    }

    private void requireDirectory(File dir) throws IOException {
        if (permissions.mode(dir, true) < 0) throw new IOException(dir.getPath());
    }

    private void checkDatabase() throws IOException {
        requireDirectory(prefix);
        for (String dir : new String[]{"var", "var/lib", "var/lib/dpkg", "bin", "libexec"}) {
            requireDirectory(file(dir));
        }
        // An erased helper directory can be recreated, a link to another location cannot.
        permissions.mode(file("libexec/wizkterm"), true);
        permissions.mode(file("libexec/termux-am"), true);
        for (String path : new String[]{DB + "status", DIVERSIONS, DPKG + ".distrib"}) {
            File target = file(path);
            if (permissions.mode(target, false) < 0 || target.length() == 0) throw new IOException(path);
        }
        for (String path : new String[]{"bin/bash", "bin/apt", DPKG + ".distrib"}) {
            if (!file(path).isFile() || !file(path).canExecute()) throw new IOException(path);
        }
        // Never replace the wrapper when its supposed target is itself a script.
        try (InputStream in = new FileInputStream(file(DPKG + ".distrib"))) {
            if (in.read() != 0x7f || in.read() != 'E' || in.read() != 'L' || in.read() != 'F')
                throw new IOException(DPKG + ".distrib");
        }
        boolean dpkg = false, am = false;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
            new FileInputStream(file(DIVERSIONS)), StandardCharsets.UTF_8))) {
            String from;
            while ((from = reader.readLine()) != null) {
                String to = reader.readLine();
                String owner = reader.readLine();
                if (to == null || owner == null) throw new IOException(DIVERSIONS);
                boolean isDpkg = from.equals(file(DPKG).getPath());
                boolean isAm = from.equals(file(AM).getPath());
                if (!isDpkg && !isAm) continue;
                if (!to.equals(from + ".distrib") || !owner.equals(":") ||
                    (isDpkg && dpkg) || (isAm && am)) throw new IOException(DIVERSIONS);
                dpkg |= isDpkg;
                am |= isAm;
            }
        }
        if (!dpkg || !am) throw new IOException(DIVERSIONS);
    }

    /** A normal launch only reads files and never acquires or creates locks. */
    List<String> inspect() throws IOException {
        checkDatabase();
        List<String> differences = new ArrayList<>();
        for (Map.Entry<String, byte[]> entry : helpers.entrySet()) {
            String name = entry.getKey();
            File target = file(name);
            if (permissions.mode(target, false) != expectedMode(name) ||
                target.length() != entry.getValue().length ||
                !Files.asByteSource(target).contentEquals(ByteSource.wrap(entry.getValue()))) {
                differences.add(name);
            }
        }
        return differences;
    }

    private RandomAccessFile lockFile(String path) throws IOException {
        File target = file(DB + path);
        permissions.mode(target, false);
        return new RandomAccessFile(target, "rw");
    }

    private static FileLock tryLock(RandomAccessFile file) throws IOException {
        try {
            FileLock lock = file.getChannel().tryLock();
            if (lock != null) return lock;
        } catch (OverlappingFileLockException ignored) {
            // A second check in this process already owns the lock.
        }
        throw new Busy();
    }

    void repair(List<String> approved) throws IOException {
        checkDatabase();
        // Use dpkg's order. Never wait for another package operation or remove its locks.
        try (RandomAccessFile frontend = lockFile("lock-frontend");
             FileLock frontendLock = tryLock(frontend);
             RandomAccessFile database = lockFile("lock");
             FileLock databaseLock = tryLock(database)) {
            List<String> changes = inspect();
            if (changes.isEmpty()) return;
            if (!approved.containsAll(changes)) throw new IOException(changes.toString());
            Map<File, File> pending = new LinkedHashMap<>();
            try {
                // Finish every write before publishing any helper. Publish the wrapper last.
                for (String name : changes) {
                    File target = file(name);
                    File dir = target.getParentFile();
                    if (permissions.mode(dir, true) < 0 && !dir.mkdir())
                        throw new IOException(dir.getPath());
                    requireDirectory(dir);
                    File staged = File.createTempFile(".wizkterm-", ".tmp", dir);
                    pending.put(target, staged);
                    try (FileOutputStream out = new FileOutputStream(staged)) {
                        out.write(helpers.get(name));
                        out.getFD().sync();
                    }
                    permissions.chmod(staged, expectedMode(name));
                }
                for (Map.Entry<File, File> change : pending.entrySet()) {
                    File target = change.getKey();
                    requireDirectory(target.getParentFile());
                    permissions.mode(target, false);
                    if (!change.getValue().renameTo(target)) throw new IOException(target.getPath());
                }
            } finally {
                for (File staged : pending.values()) staged.delete();
            }
            List<String> remaining = inspect();
            if (!remaining.isEmpty()) throw new IOException(remaining.toString());
        }
    }
}
