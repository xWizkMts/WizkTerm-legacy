// SPDX-License-Identifier: GPL-3.0-only
package w.wizkterm.app;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class AptEnvironmentTest {
    private static final String TOOL = "libexec/wizkterm/relocate-debs";
    private static final String AM = "libexec/termux-am/am.apk";
    private static final String DPKG = "bin/dpkg";
    private static final String DB = "var/lib/dpkg/";
    private static final String REAL = DPKG + ".distrib";
    private static final String ELF = "\177ELF package binary";

    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private Path prefix;
    private AptEnvironment environment;
    private String diversions;

    private static final AptEnvironment.Permissions POSIX = new AptEnvironment.Permissions() {
        @Override
        public int mode(File file, boolean directory) throws IOException {
            Path path = file.toPath();
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return -1;
            if (Files.isSymbolicLink(path) || (directory ? !file.isDirectory() : !file.isFile()))
                throw new IOException(path.toString());
            return (int) Files.getAttribute(path, "unix:mode") & 07777;
        }

        @Override
        public void chmod(File file, int mode) throws IOException {
            Files.setAttribute(file.toPath(), "unix:mode", mode);
        }
    };

    private void write(String path, String data, int mode) throws IOException {
        Path dest = prefix.resolve(path);
        Files.createDirectories(dest.getParent());
        Files.write(dest, data.getBytes(UTF_8));
        POSIX.chmod(dest.toFile(), mode);
    }

    private String read(String path) throws IOException {
        return new String(Files.readAllBytes(prefix.resolve(path)), UTF_8);
    }

    private ByteArrayInputStream asset(String... entries) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            for (String name : entries) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(("fresh " + name).getBytes(UTF_8));
            }
        }
        return new ByteArrayInputStream(buffer.toByteArray());
    }

    @Before
    public void install() throws IOException {
        prefix = temp.newFolder("usr").toPath();
        diversions = "/unrelated\n/unrelated.orig\nother-package\n";
        for (String name : Arrays.asList(DPKG, AM)) {
            diversions += prefix.resolve(name) + "\n" + prefix.resolve(name) + ".distrib\n:\n";
        }
        write(DB + "diversions", diversions, 0600);
        write(DB + "status", "Package: dpkg\n", 0600);
        write(REAL, ELF, 0700);
        write(AM + ".distrib", "original am", 0400);
        write("bin/apt", ELF, 0700);
        write("bin/bash", ELF, 0700);
        write("etc/apt/sources.list", "custom repository", 0600);
        for (String name : Arrays.asList(TOOL, AM, DPKG)) {
            write(name, "fresh " + name, name.equals(AM) ? 0400 : 0700);
        }
        environment = new AptEnvironment(prefix.toFile(), POSIX, asset(TOOL, AM, DPKG, REAL));
    }

    @Test
    public void healthyCheckWritesNothing() throws IOException {
        assertTrue(environment.inspect().isEmpty());
        assertFalse(Files.exists(prefix.resolve(DB + "lock-frontend")));
        assertFalse(Files.exists(prefix.resolve(DB + "lock")));
    }

    @Test
    public void repairMissingHelperWrongModeAndSameLengthEdit() throws IOException {
        Files.delete(prefix.resolve(TOOL));
        Files.delete(prefix.resolve(TOOL).getParent());
        POSIX.chmod(prefix.resolve(AM).toFile(), 0600);
        write(DPKG, "stale " + DPKG, 0700);
        List<String> plan = environment.inspect();
        assertEquals(Arrays.asList(TOOL, AM, DPKG), plan);
        assertEquals("stale " + DPKG, read(DPKG));
        environment.repair(plan);
        assertTrue(environment.inspect().isEmpty());
        assertEquals("fresh " + TOOL, read(TOOL));
        assertEquals(0400, POSIX.mode(prefix.resolve(AM).toFile(), false));
        assertEquals("fresh " + DPKG, read(DPKG));
        assertEquals(ELF, read(REAL));
        assertEquals("original am", read(AM + ".distrib"));
        assertEquals("custom repository", read("etc/apt/sources.list"));
        assertEquals(diversions, read(DB + "diversions"));
        assertEquals("Package: dpkg\n", read(DB + "status"));
    }

    @Test
    public void refusesBusyFrontendOrDpkg() throws IOException {
        Files.delete(prefix.resolve(DPKG));
        List<String> plan = environment.inspect();
        for (String lock : Arrays.asList("lock-frontend", "lock")) {
            try (RandomAccessFile file = new RandomAccessFile(prefix.resolve(DB + lock).toFile(), "rw");
                 FileLock held = file.getChannel().lock()) {
                assertThrows(AptEnvironment.Busy.class, () -> environment.repair(plan));
                assertFalse(Files.exists(prefix.resolve(DPKG)));
            }
        }
        environment.repair(plan);
        assertTrue(environment.inspect().isEmpty());
    }

    @Test
    public void refusesMissingOrWrappedRealDpkg() throws IOException {
        write(REAL, "#!bin/bash\n", 0700);
        assertThrows(IOException.class, environment::inspect);
        Files.delete(prefix.resolve(REAL));
        assertThrows(IOException.class, environment::inspect);
        assertFalse(Files.exists(prefix.resolve(REAL)));
    }

    @Test
    public void rejectsChangedDiversionsAndNewDamageAfterConfirmation() throws IOException {
        Files.delete(prefix.resolve(TOOL));
        List<String> plan = environment.inspect();
        assertEquals(Collections.singletonList(TOOL), plan);
        write(DB + "diversions", diversions.replace("dpkg.distrib", "dpkg.other"), 0600);
        assertThrows(IOException.class, () -> environment.repair(plan));
        write(DB + "diversions", diversions, 0600);
        write(DPKG, "custom", 0700);
        assertThrows(IOException.class, () -> environment.repair(plan));
        assertFalse(Files.exists(prefix.resolve(TOOL)));
        assertEquals("custom", read(DPKG));
    }

    @Test
    public void refusesLinkedHelpersAndDirectories() throws IOException {
        Path tool = prefix.resolve(TOOL);
        Files.delete(tool);
        List<String> plan = environment.inspect();
        Files.createSymbolicLink(tool, prefix.resolve(REAL));
        assertThrows(IOException.class, () -> environment.repair(plan));
        Files.delete(tool);
        Files.delete(tool.getParent());
        Path other = temp.newFolder("other").toPath();
        Files.createSymbolicLink(tool.getParent(), other);
        assertThrows(IOException.class, () -> environment.repair(plan));
        assertFalse(Files.exists(other.resolve(tool.getFileName())));
        assertEquals(ELF, read(REAL));
    }

    @Test
    public void rejectsPartialOrUnexpectedAsset() {
        assertThrows(IOException.class, () -> new AptEnvironment(prefix.toFile(), POSIX, asset(TOOL, AM)));
        assertThrows(IOException.class, () -> new AptEnvironment(prefix.toFile(), POSIX, asset(TOOL, AM, REAL)));
    }
}
