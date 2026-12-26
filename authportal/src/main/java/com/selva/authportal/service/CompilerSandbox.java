package com.selva.authportal.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Isolates student programs with bubblewrap: no network, no view of server processes, files or
 * environment, and a writable area limited to the run's own folder.
 *
 * <p>{@code app.compiler.sandbox}:
 * <ul>
 *   <li>{@code auto} uses bubblewrap when it works, otherwise runs programs without isolation and warns.</li>
 *   <li>{@code required} refuses to run programs unless bubblewrap works. Recommended for production.</li>
 *   <li>{@code off} refuses to run programs.</li>
 * </ul>
 */
@Slf4j
@Component
public class CompilerSandbox {

    enum Mode { AUTO, REQUIRED, OFF }

    private static final String BWRAP = "/usr/bin/bwrap";
    /** Read-only system folders holding the compilers. /etc, /home, /opt, /var and /root stay hidden. */
    private static final List<String> SYSTEM_FOLDERS = List.of("/usr", "/bin", "/lib", "/lib64");
    /** Java and the dynamic loader need these; neither holds secrets. */
    private static final List<String> SYSTEM_CONFIG = List.of(
            "/etc/alternatives", "/etc/ld.so.cache", "/etc/java-21-openjdk", "/etc/java-17-openjdk");

    private final Mode mode;
    private final boolean isolated;

    public CompilerSandbox(@Value("${app.compiler.sandbox:auto}") String mode) {
        this.mode = Mode.valueOf(mode.trim().toUpperCase(Locale.ROOT));
        this.isolated = this.mode != Mode.OFF && bubblewrapWorks();
        if (this.mode == Mode.OFF) {
            log.info("Compiler execution is switched off");
        } else if (isolated) {
            log.info("Compiler programs run inside a bubblewrap sandbox");
        } else if (this.mode == Mode.REQUIRED) {
            log.error("Compiler execution is refused: app.compiler.sandbox=required but bubblewrap does not work here");
        } else {
            log.warn("SECURITY: compiler programs run WITHOUT isolation because bubblewrap is unavailable. "
                    + "Install it and set app.compiler.sandbox=required");
        }
    }

    boolean executionAllowed() {
        return isolated || mode == Mode.AUTO;
    }

    List<String> wrap(List<String> command, Path workDir) {
        return isolated ? sandboxed(command, workDir) : command;
    }

    static List<String> sandboxed(List<String> command, Path workDir) {
        String work = workDir.toAbsolutePath().toString();
        List<String> args = new ArrayList<>(List.of(BWRAP,
                "--unshare-all", "--die-with-parent", "--new-session", "--cap-drop", "ALL", "--clearenv",
                "--setenv", "PATH", "/usr/bin:/bin", "--setenv", "LANG", "C.UTF-8", "--setenv", "HOME", "/work"));
        for (String folder : SYSTEM_FOLDERS) args.addAll(List.of("--ro-bind-try", folder, folder));
        for (String path : SYSTEM_CONFIG) args.addAll(List.of("--ro-bind-try", path, path));
        args.addAll(List.of("--proc", "/proc", "--dev", "/dev", "--size", "33554432", "--tmpfs", "/tmp",
                "--bind", work, "/work", "--chdir", "/work",
                // Bounds fork bombs and CPU use even if the timeout is delayed.
                "/usr/bin/bash", "-c", "ulimit -u 128 -t 10 -n 256 -c 0 && exec \"$@\"", "sandbox"));
        args.addAll(command);
        return args;
    }

    private static boolean bubblewrapWorks() {
        if (!Files.isExecutable(Path.of(BWRAP))) return false;
        Path probe = null;
        try {
            probe = Files.createTempDirectory("authportal-sandbox-probe-");
            Process process = new ProcessBuilder(sandboxed(List.of("/usr/bin/true"), probe))
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return false;
            }
            return process.exitValue() == 0;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.io.IOException ex) {
            log.warn("Bubblewrap check failed", ex);
            return false;
        } finally {
            if (probe != null) probe.toFile().delete();
        }
    }
}
