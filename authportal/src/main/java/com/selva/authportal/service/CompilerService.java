package com.selva.authportal.service;

import com.selva.authportal.dto.CompilerRunRequest;
import com.selva.authportal.dto.CompilerRunResponse;
import com.selva.authportal.dto.CompilerRunResponse.DiagnosticProblem;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * C (GCC), Java (OpenJDK) and Python compilation and execution service.
 * Runs each request in its own temporary workspace with size, concurrency, memory, stack,
 * output and wall-clock limits. Real isolation from the server's files, processes and network
 * comes from {@link CompilerSandbox}.
 */
@Slf4j
@Service
public class CompilerService {

    private static final int MAX_TOTAL_SOURCE_BYTES = 256 * 1024; // 256 KB
    private static final int MAX_STDIN_BYTES = 64 * 1024;         // 64 KB
    private static final int MAX_OUTPUT_BYTES = 64 * 1024;        // 64 KB
    /** Developer machines only; production runs on Linux. */
    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    /** The first gcc start on a Windows machine can take several seconds. */
    private static final long C_COMPILE_TIMEOUT_MS = WINDOWS ? 15000L : 3000L;
    private static final long C_RUN_TIMEOUT_MS = 3000L;
    private static final long JAVA_COMPILE_TIMEOUT_MS = 5000L;
    private static final long JAVA_RUN_TIMEOUT_MS = 5000L;
    private static final long PYTHON_RUN_TIMEOUT_MS = 4000L;

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(".c", ".h", ".java", ".py", ".txt", ".md");
    private static final Pattern SAFE_PATH_PATTERN = Pattern.compile("^[A-Za-z0-9._/-]+$");
    private static final Pattern GCC_DIAG_PATTERN = Pattern.compile(
            "^(?:\\./)?([^:\\n]+):(\\d+):(\\d+):\\s*(fatal error|error|warning|note):\\s*(.+)$"
    );
    private static final Pattern JAVAC_DIAG_PATTERN = Pattern.compile(
            "^(?:\\./)?([^:\\n]+\\.java):(\\d+):\\s*(error|warning):\\s*(.+)$"
    );
    private static final Pattern JAVA_PACKAGE_PATTERN = Pattern.compile(
            "(?m)^\\s*package\\s+([A-Za-z_][A-Za-z0-9_.]*)\\s*;"
    );
    private static final Pattern MEM_MARKER_PATTERN = Pattern.compile("__AP_MEM_KB__:(\\d+)");

    private static final Pattern C_NOISE_PATTERN = Pattern.compile(
            "/\\*.*?\\*/|//[^\\n]*|'(?:\\\\.|[^'\\\\\\n])*'|\"(?:\\\\.|[^\"\\\\\\n])*\"", Pattern.DOTALL);
    private static final Pattern C_MAIN_PATTERN = Pattern.compile("\\bmain\\s*\\(");

    private static final String PYTHON = WINDOWS ? "python" : "python3";

    private final Semaphore executionSlots;
    private final CompilerSandbox sandbox;
    private final boolean hasUsrBinTime;

    @Autowired
    public CompilerService(@Value("${app.compiler.max-concurrent:4}") int maxConcurrent, CompilerSandbox sandbox) {
        this.executionSlots = new Semaphore(Math.max(1, maxConcurrent), true);
        this.sandbox = sandbox;
        this.hasUsrBinTime = !WINDOWS && Files.isExecutable(Path.of("/usr/bin/time"));
    }

    CompilerService(int maxConcurrent) {
        this(maxConcurrent, new CompilerSandbox("auto"));
    }

    public CompilerRunResponse run(CompilerRunRequest request) {
        String executionId = UUID.randomUUID().toString();
        if (!sandbox.executionAllowed()) {
            return validationFailure(executionId,
                    "Running programs is currently switched off by the administrator. Your code can still be edited and saved.");
        }
        String lang = request.getLanguage() == null ? "" : request.getLanguage().trim().toLowerCase(Locale.ROOT);
        if (lang.equals("py") || lang.equals("python3")) {
            lang = "python";
        }
        if (!lang.equals("c") && !lang.equals("java") && !lang.equals("python")) {
            return validationFailure(executionId, "Unsupported language. Only 'c', 'java', and 'python' are supported.");
        }

        String entryFile;
        Map<String, String> normalizedFiles;
        try {
            entryFile = normalizePath(request.getEntryFile());
            normalizedFiles = validateAndNormalizeFiles(request.getFiles());
        } catch (IllegalArgumentException ex) {
            return validationFailure(executionId, ex.getMessage());
        }

        if (!normalizedFiles.containsKey(entryFile)) {
            return validationFailure(executionId, "Entry file '" + entryFile + "' was not found in workspace files.");
        }
        if (lang.equals("c") && !entryFile.endsWith(".c")) {
            return validationFailure(executionId, "C entry file must have a .c extension.");
        }
        if (lang.equals("java") && !entryFile.endsWith(".java")) {
            return validationFailure(executionId, "Java entry file must have a .java extension.");
        }
        if (lang.equals("python") && !entryFile.endsWith(".py")) {
            return validationFailure(executionId, "Python entry file must have a .py extension.");
        }

        String stdin = request.getStdin() == null ? "" : request.getStdin();
        if (stdin.getBytes(StandardCharsets.UTF_8).length > MAX_STDIN_BYTES) {
            return validationFailure(executionId, "Standard input exceeds the 64 KB limit.");
        }

        boolean acquired = false;
        Path sandboxDir = null;
        try {
            acquired = executionSlots.tryAcquire(2, TimeUnit.SECONDS);
            if (!acquired) {
                return CompilerRunResponse.builder()
                        .executionId(executionId)
                        .status("SERVER_BUSY")
                        .errorCategory("CONCURRENCY_LIMIT")
                        .compilerOutput("")
                        .stdout("")
                        .stderr("Compiler sandbox is busy. Please retry in a few seconds.")
                        .exitCode(-1)
                        .timedOut(false)
                        .outputTruncated(false)
                        .problems(List.of())
                        .build();
            }

            sandboxDir = Files.createTempDirectory("authportal-sandbox-");
            writeWorkspaceFiles(sandboxDir, normalizedFiles);

            if (lang.equals("c")) {
                return runC(executionId, sandboxDir, normalizedFiles, entryFile, stdin);
            } else if (lang.equals("java")) {
                return runJava(executionId, sandboxDir, normalizedFiles, entryFile, stdin);
            } else {
                return runPython(executionId, sandboxDir, entryFile, stdin);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return validationFailure(executionId, "Execution interrupted.");
        } catch (IOException ex) {
            log.error("Compiler sandbox IO error for executionId={}", executionId, ex);
            return CompilerRunResponse.builder()
                    .executionId(executionId)
                    .status("RUNTIME_ERROR")
                    .errorCategory("SANDBOX_ERROR")
                    .compilerOutput("")
                    .stdout("")
                    .stderr("Internal sandbox setup error.")
                    .exitCode(-1)
                    .timedOut(false)
                    .outputTruncated(false)
                    .problems(List.of())
                    .build();
        } finally {
            if (acquired) {
                executionSlots.release();
            }
            cleanupDirectory(sandboxDir);
        }
    }

    private CompilerRunResponse runC(String executionId, Path sandboxDir, Map<String, String> files,
                                     String entryFile, String stdin)
            throws IOException, InterruptedException {
        List<List<String>> attempts = new ArrayList<>();
        for (List<String> sources : cSourceSets(files, entryFile)) {
            List<String> compileCmd = new ArrayList<>(List.of("gcc", "-std=c11", "-Wall", "-Wextra"));
            compileCmd.addAll(sources);
            compileCmd.addAll(List.of("-o", "main", "-lm"));
            attempts.add(compileCmd);
        }
        ProcessOutcome compile = compileFirstMatch(attempts, sandboxDir, C_COMPILE_TIMEOUT_MS);
        String compileLog = combineOutput(compile.stdout, compile.stderr);
        List<DiagnosticProblem> problems = parseGccDiagnostics(compileLog);

        if (compile.timedOut) {
            return CompilerRunResponse.builder()
                    .executionId(executionId)
                    .status("COMPILATION_ERROR")
                    .errorCategory("COMPILE_TIMEOUT")
                    .compilerOutput("Compilation timed out after " + (C_COMPILE_TIMEOUT_MS / 1000) + "s.\n" + compileLog)
                    .stdout("")
                    .stderr("")
                    .exitCode(compile.exitCode)
                    .executionTimeMs(compile.elapsedMs)
                    .timedOut(true)
                    .outputTruncated(compile.truncated)
                    .problems(problems)
                    .build();
        }
        if (compile.exitCode != 0) {
            return CompilerRunResponse.builder()
                    .executionId(executionId)
                    .status("COMPILATION_ERROR")
                    .errorCategory("COMPILATION_ERROR")
                    .compilerOutput(compileLog)
                    .stdout("")
                    .stderr("")
                    .exitCode(compile.exitCode)
                    .executionTimeMs(compile.elapsedMs)
                    .timedOut(false)
                    .outputTruncated(compile.truncated)
                    .problems(problems)
                    .build();
        }

        List<String> runCmd = WINDOWS
                ? List.of(sandboxDir.resolve("main.exe").toString())
                // Stack 8 MB, virtual memory 256 MB, file writes 1 MB
                : limited("ulimit -s 8192 -v 262144 -f 1024", List.of("./main"));
        ProcessOutcome run = executeProcess(runCmd, sandboxDir, stdin, C_RUN_TIMEOUT_MS);

        return buildRuntimeResponse(executionId, compileLog, problems, run, C_RUN_TIMEOUT_MS);
    }

    private CompilerRunResponse runJava(String executionId, Path sandboxDir, Map<String, String> files,
                                        String entryFile, String stdin)
            throws IOException, InterruptedException {
        Path outDir = sandboxDir.resolve("out");
        Files.createDirectories(outDir);

        String sourceRoot = javaSourceRoot(entryFile, files.get(entryFile));
        List<String> base = List.of("javac", "-d", "out", "-sourcepath", sourceRoot.isEmpty() ? "." : sourceRoot);
        // javac pulls in only the classes the entry file needs, so an unrelated broken file cannot block it.
        List<String> entryOnly = new ArrayList<>(base);
        entryOnly.add(entryFile);
        // Needed when a helper class lives in a file with a different name.
        List<String> wholeProject = new ArrayList<>(base);
        files.keySet().stream()
                .filter(p -> p.endsWith(".java") && (sourceRoot.isEmpty() || p.startsWith(sourceRoot + "/")))
                .sorted()
                .forEach(wholeProject::add);

        ProcessOutcome compile = compileFirstMatch(List.of(entryOnly, wholeProject), sandboxDir, JAVA_COMPILE_TIMEOUT_MS);
        String compileLog = combineOutput(compile.stdout, compile.stderr);
        List<DiagnosticProblem> problems = parseJavacDiagnostics(compileLog);

        if (compile.timedOut) {
            return CompilerRunResponse.builder()
                    .executionId(executionId)
                    .status("COMPILATION_ERROR")
                    .errorCategory("COMPILE_TIMEOUT")
                    .compilerOutput("Java compilation timed out after " + (JAVA_COMPILE_TIMEOUT_MS / 1000) + "s.\n" + compileLog)
                    .stdout("")
                    .stderr("")
                    .exitCode(compile.exitCode)
                    .executionTimeMs(compile.elapsedMs)
                    .timedOut(true)
                    .outputTruncated(compile.truncated)
                    .problems(problems)
                    .build();
        }
        if (compile.exitCode != 0) {
            return CompilerRunResponse.builder()
                    .executionId(executionId)
                    .status("COMPILATION_ERROR")
                    .errorCategory("COMPILATION_ERROR")
                    .compilerOutput(compileLog)
                    .stdout("")
                    .stderr("")
                    .exitCode(compile.exitCode)
                    .executionTimeMs(compile.elapsedMs)
                    .timedOut(false)
                    .outputTruncated(compile.truncated)
                    .problems(problems)
                    .build();
        }

        String mainClass = resolveJavaMainClass(entryFile, files.get(entryFile));
        List<String> javaCmd = List.of("java", "-Xmx128m", "-Xss512k", "-cp", "out", mainClass);
        // The JVM reserves far more address space than it uses, so -Xmx limits memory instead of ulimit -v.
        List<String> runCmd = WINDOWS ? javaCmd : limited("ulimit -f 1024", javaCmd);

        ProcessOutcome run = executeProcess(runCmd, sandboxDir, stdin, JAVA_RUN_TIMEOUT_MS);
        return buildRuntimeResponse(executionId, compileLog, problems, run, JAVA_RUN_TIMEOUT_MS);
    }

    private CompilerRunResponse runPython(String executionId, Path sandboxDir, String entryFile, String stdin)
            throws IOException, InterruptedException {
        ProcessOutcome syntaxCheck = executeProcess(
                List.of(PYTHON, "-I", "-B", "-m", "py_compile", entryFile),
                sandboxDir,
                "",
                PYTHON_RUN_TIMEOUT_MS
        );
        String compileLog = combineOutput(syntaxCheck.stdout, syntaxCheck.stderr);
        if (syntaxCheck.exitCode != 0) {
            return CompilerRunResponse.builder()
                    .executionId(executionId)
                    .status("COMPILATION_ERROR")
                    .errorCategory("SYNTAX_ERROR")
                    .compilerOutput(compileLog)
                    .stdout("")
                    .stderr("")
                    .exitCode(syntaxCheck.exitCode)
                    .executionTimeMs(syntaxCheck.elapsedMs)
                    .timedOut(syntaxCheck.timedOut)
                    .outputTruncated(syntaxCheck.truncated)
                    .problems(parsePythonDiagnostics(compileLog, entryFile))
                    .build();
        }

        List<String> pythonCmd = List.of(PYTHON, "-I", "-B", entryFile);
        List<String> runCmd = WINDOWS ? pythonCmd : limited("ulimit -s 8192 -v 524288 -f 1024", pythonCmd);

        ProcessOutcome run = executeProcess(runCmd, sandboxDir, stdin, PYTHON_RUN_TIMEOUT_MS);
        return buildRuntimeResponse(executionId, "", List.of(), run, PYTHON_RUN_TIMEOUT_MS);
    }

    /** Runs a command under shell resource limits. The command comes only from constants and validated paths. */
    private List<String> limited(String limits, List<String> command) {
        List<String> result = new ArrayList<>(List.of("/usr/bin/bash", "-c", limits + " && exec \"$@\"", "run"));
        if (hasUsrBinTime) {
            result.addAll(List.of("/usr/bin/time", "-f", "__AP_MEM_KB__:%M"));
        }
        result.addAll(command);
        return result;
    }

    /** Tries each command in turn. When none compiles, the first result is reported because it is the narrowest. */
    private ProcessOutcome compileFirstMatch(List<List<String>> commands, Path workDir, long timeoutMs)
            throws IOException, InterruptedException {
        ProcessOutcome first = null;
        for (List<String> command : commands.stream().distinct().toList()) {
            ProcessOutcome outcome = executeProcess(command, workDir, "", timeoutMs);
            if (outcome.exitCode == 0 || outcome.timedOut) return outcome;
            if (first == null) first = outcome;
        }
        return first;
    }

    /**
     * Source sets to try for a C entry file: its own folder first, then the whole workspace.
     * Other programs, meaning files with their own main(), are never linked in.
     */
    static List<List<String>> cSourceSets(Map<String, String> files, String entryFile) {
        String folder = parentOf(entryFile);
        List<String> project = new ArrayList<>(List.of(entryFile));
        List<String> workspace = new ArrayList<>(List.of(entryFile));
        files.entrySet().stream()
                .filter(e -> e.getKey().endsWith(".c") && !e.getKey().equals(entryFile) && !definesMain(e.getValue()))
                .map(Map.Entry::getKey)
                .sorted()
                .forEach(path -> {
                    workspace.add(path);
                    if (parentOf(path).equals(folder)) project.add(path);
                });
        return List.of(project, workspace);
    }

    private static boolean definesMain(String source) {
        return C_MAIN_PATTERN.matcher(C_NOISE_PATTERN.matcher(source).replaceAll(" ")).find();
    }

    private static String parentOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    /** The folder that holds the entry file's top-level package. */
    static String javaSourceRoot(String entryFile, String content) {
        String folder = parentOf(entryFile);
        Matcher m = JAVA_PACKAGE_PATTERN.matcher(content == null ? "" : content);
        if (!m.find()) return folder;
        String packagePath = m.group(1).replace('.', '/');
        if (folder.equals(packagePath)) return "";
        return folder.endsWith("/" + packagePath)
                ? folder.substring(0, folder.length() - packagePath.length() - 1)
                : folder;
    }

    private List<DiagnosticProblem> parsePythonDiagnostics(String output, String entryFile) {
        List<DiagnosticProblem> problems = new ArrayList<>();
        if (output == null || output.isBlank()) return problems;
        Matcher m = Pattern.compile("File \"([^\"]+)\", line (\\d+)(?:[\\s\\S]*?\\n([A-Za-z]+Error: .+))?")
                .matcher(output);
        if (m.find()) {
            int line = 1;
            try { line = Integer.parseInt(m.group(2)); } catch (NumberFormatException ignored) {}
            String msg = m.group(3) != null ? m.group(3).trim() : "Python syntax error";
            problems.add(DiagnosticProblem.builder()
                    .file(entryFile)
                    .line(line)
                    .column(1)
                    .severity("error")
                    .message(msg)
                    .build());
        }
        return problems;
    }

    private CompilerRunResponse buildRuntimeResponse(String executionId, String compileLog,
                                                     List<DiagnosticProblem> problems,
                                                     ProcessOutcome run, long timeoutMs) {
        Long memoryKb = null;
        String stderr = run.stderr;
        Matcher memMatcher = MEM_MARKER_PATTERN.matcher(stderr);
        if (memMatcher.find()) {
            try {
                memoryKb = Long.parseLong(memMatcher.group(1));
            } catch (NumberFormatException ignored) {
                memoryKb = null;
            }
            stderr = memMatcher.replaceAll("").trim();
        }

        // Remove /usr/bin/time non-zero exit status noise if present
        stderr = stderr.replaceAll("(?m)^Command (?:exited with non-zero status|terminated by signal) \\d+\\s*$", "").trim();

        String status;
        String errorCategory = null;
        if (run.timedOut) {
            status = "TIME_LIMIT_EXCEEDED";
            errorCategory = "TIMEOUT";
            String msg = "Time Limit Exceeded (" + (timeoutMs / 1000) + "s). Possible infinite loop or blocking input.";
            stderr = stderr.isEmpty() ? msg : stderr + "\n" + msg;
        } else if (run.exitCode == 0) {
            status = run.truncated ? "OUTPUT_LIMIT_EXCEEDED" : "SUCCESS";
            if (run.truncated) {
                errorCategory = "OUTPUT_LIMIT";
            }
        } else {
            status = "RUNTIME_ERROR";
            errorCategory = classifyRuntimeError(run.exitCode, stderr);
            if (stderr.isEmpty()) {
                stderr = defaultMessageForSignal(run.exitCode);
            }
        }

        return CompilerRunResponse.builder()
                .executionId(executionId)
                .status(status)
                .errorCategory(errorCategory)
                .compilerOutput(compileLog)
                .stdout(run.stdout)
                .stderr(stderr)
                .exitCode(run.exitCode)
                .executionTimeMs(run.elapsedMs)
                .memoryKb(memoryKb)
                .timedOut(run.timedOut)
                .outputTruncated(run.truncated)
                .problems(problems)
                .build();
    }

    private String classifyRuntimeError(int exitCode, String stderr) {
        if (stderr.contains("java.lang.StackOverflowError")) {
            return "STACK_OVERFLOW";
        }
        if (stderr.contains("java.lang.OutOfMemoryError")) {
            return "MEMORY_LIMIT";
        }
        if (stderr.contains("java.lang.ArithmeticException")) {
            return "ARITHMETIC_ERROR";
        }
        return switch (exitCode) {
            case 139 -> "SEGMENTATION_FAULT";
            case 136 -> "ARITHMETIC_ERROR";
            case 134 -> "ABORTED";
            case 137 -> "KILLED";
            default -> "RUNTIME_ERROR";
        };
    }

    private String defaultMessageForSignal(int exitCode) {
        return switch (exitCode) {
            case 139 -> "Process terminated with SIGSEGV (exit code 139: segmentation fault).";
            case 136 -> "Process terminated with SIGFPE (exit code 136: arithmetic exception).";
            case 134 -> "Process terminated with SIGABRT (exit code 134: aborted).";
            case 137 -> "Process terminated with SIGKILL (exit code 137).";
            default -> "Process exited with code " + exitCode + ".";
        };
    }

    private String resolveJavaMainClass(String entryFile, String content) {
        String fileName = Path.of(entryFile).getFileName().toString();
        String simpleName = fileName.substring(0, fileName.length() - ".java".length());
        if (content != null) {
            Matcher m = JAVA_PACKAGE_PATTERN.matcher(content);
            if (m.find()) {
                return m.group(1) + "." + simpleName;
            }
        }
        return simpleName;
    }

    private ProcessOutcome executeProcess(List<String> command, Path workDir, String stdin, long timeoutMs)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(sandbox.wrap(command, workDir));
        pb.directory(workDir.toFile());
        Map<String, String> env = pb.environment();
        if (WINDOWS) {
            // Windows tools need these to start; nothing else is passed on.
            env.keySet().removeIf(key -> !Set.of("PATH", "SYSTEMROOT", "PATHEXT").contains(key.toUpperCase(Locale.ROOT)));
            env.put("TEMP", workDir.toString());
            env.put("TMP", workDir.toString());
        } else {
            env.clear();
            env.put("PATH", "/usr/bin:/bin");
            env.put("LANG", "C.UTF-8");
        }

        long startNs = System.nanoTime();
        Process process = pb.start();

        // Feed stdin on a separate thread or directly and close immediately
        Thread stdinWriter = new Thread(() -> {
            try (OutputStream os = process.getOutputStream()) {
                if (!stdin.isEmpty()) {
                    os.write(stdin.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
            } catch (IOException ignored) {
            }
        });
        stdinWriter.start();

        StreamCollector stdoutCollector = new StreamCollector(process.getInputStream(), MAX_OUTPUT_BYTES);
        StreamCollector stderrCollector = new StreamCollector(process.getErrorStream(), MAX_OUTPUT_BYTES);
        Thread outThread = new Thread(stdoutCollector);
        Thread errThread = new Thread(stderrCollector);
        outThread.start();
        errThread.start();

        boolean finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
        boolean timedOut = false;
        if (!finished) {
            timedOut = true;
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            process.waitFor(1, TimeUnit.SECONDS);
        } else {
            // A finished program must not leave background processes running.
            process.descendants().forEach(ProcessHandle::destroyForcibly);
        }

        stdinWriter.join(500);
        outThread.join(500);
        errThread.join(500);

        long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
        int exitCode = timedOut ? 124 : process.exitValue();
        boolean truncated = stdoutCollector.truncated || stderrCollector.truncated;

        return new ProcessOutcome(
                stdoutCollector.text(),
                stderrCollector.text(),
                exitCode,
                elapsedMs,
                timedOut,
                truncated
        );
    }

    private Map<String, String> validateAndNormalizeFiles(List<CompilerRunRequest.SourceFile> files) {
        Map<String, String> result = new LinkedHashMap<>();
        int totalBytes = 0;
        for (CompilerRunRequest.SourceFile f : files) {
            String path = normalizePath(f.getPath());
            String lower = path.toLowerCase(Locale.ROOT);
            boolean allowedExt = ALLOWED_EXTENSIONS.stream().anyMatch(lower::endsWith);
            if (!allowedExt) {
                throw new IllegalArgumentException("Unsupported file extension in '" + path + "'.");
            }
            String content = f.getContent() == null ? "" : f.getContent();
            totalBytes += content.getBytes(StandardCharsets.UTF_8).length;
            if (totalBytes > MAX_TOTAL_SOURCE_BYTES) {
                throw new IllegalArgumentException("Total workspace source size exceeds 256 KB limit.");
            }
            result.put(path, content);
        }
        return result;
    }

    private String normalizePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new IllegalArgumentException("File path must not be blank.");
        }
        String p = rawPath.trim().replace('\\', '/');
        while (p.startsWith("./")) {
            p = p.substring(2);
        }
        if (p.startsWith("/") || p.contains("..") || p.contains("\0") || !SAFE_PATH_PATTERN.matcher(p).matches()) {
            throw new IllegalArgumentException("Invalid file path: " + rawPath);
        }
        return p;
    }

    private void writeWorkspaceFiles(Path sandboxDir, Map<String, String> files) throws IOException {
        Path root = sandboxDir.toAbsolutePath().normalize();
        for (Map.Entry<String, String> entry : files.entrySet()) {
            Path target = root.resolve(entry.getKey()).normalize();
            if (!target.startsWith(root)) {
                throw new IllegalArgumentException("Path escapes sandbox: " + entry.getKey());
            }
            Files.createDirectories(target.getParent());
            Files.writeString(target, entry.getValue(), StandardCharsets.UTF_8);
        }
    }

    private void cleanupDirectory(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    List<DiagnosticProblem> parseGccDiagnostics(String output) {
        List<DiagnosticProblem> problems = new ArrayList<>();
        if (output == null || output.isEmpty()) {
            return problems;
        }
        for (String line : output.split("\\R")) {
            Matcher m = GCC_DIAG_PATTERN.matcher(line);
            if (m.matches()) {
                String sev = m.group(4).contains("warning") ? "warning" : (m.group(4).equals("note") ? "info" : "error");
                problems.add(DiagnosticProblem.builder()
                        .file(m.group(1))
                        .line(Integer.parseInt(m.group(2)))
                        .column(Integer.parseInt(m.group(3)))
                        .severity(sev)
                        .message(m.group(5).trim())
                        .build());
            }
        }
        return problems;
    }

    List<DiagnosticProblem> parseJavacDiagnostics(String output) {
        List<DiagnosticProblem> problems = new ArrayList<>();
        if (output == null || output.isEmpty()) {
            return problems;
        }
        for (String line : output.split("\\R")) {
            Matcher m = JAVAC_DIAG_PATTERN.matcher(line);
            if (m.matches()) {
                problems.add(DiagnosticProblem.builder()
                        .file(m.group(1))
                        .line(Integer.parseInt(m.group(2)))
                        .column(1)
                        .severity(m.group(3))
                        .message(m.group(4).trim())
                        .build());
            }
        }
        return problems;
    }

    private CompilerRunResponse validationFailure(String executionId, String message) {
        return CompilerRunResponse.builder()
                .executionId(executionId)
                .status("VALIDATION_ERROR")
                .errorCategory("VALIDATION_ERROR")
                .compilerOutput("")
                .stdout("")
                .stderr(message)
                .exitCode(-1)
                .executionTimeMs(0L)
                .timedOut(false)
                .outputTruncated(false)
                .problems(List.of())
                .build();
    }

    private String combineOutput(String out, String err) {
        if (out.isEmpty()) return err;
        if (err.isEmpty()) return out;
        return out + "\n" + err;
    }

    private record ProcessOutcome(String stdout, String stderr, int exitCode, long elapsedMs,
                                  boolean timedOut, boolean truncated) {}

    private static final class StreamCollector implements Runnable {
        private final InputStream in;
        private final int maxBytes;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private volatile boolean truncated = false;

        StreamCollector(InputStream in, int maxBytes) {
            this.in = in;
            this.maxBytes = maxBytes;
        }

        @Override
        public void run() {
            byte[] chunk = new byte[4096];
            int total = 0;
            try {
                int n;
                while ((n = in.read(chunk)) != -1) {
                    if (total < maxBytes) {
                        int writable = Math.min(n, maxBytes - total);
                        buffer.write(chunk, 0, writable);
                        total += writable;
                        if (writable < n) {
                            truncated = true;
                        }
                    } else {
                        truncated = true;
                    }
                }
            } catch (IOException ignored) {
            }
        }

        String text() {
            String s = buffer.toString(StandardCharsets.UTF_8);
            if (truncated) {
                return s + "\n...[Output truncated at 64 KB limit]";
            }
            return s;
        }
    }
}
