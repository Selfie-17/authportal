package com.selva.authportal.service;

import com.selva.authportal.dto.CompilerRunRequest;
import com.selva.authportal.dto.CompilerRunRequest.SourceFile;
import com.selva.authportal.dto.CompilerRunResponse;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CompilerServiceTest {

    private final CompilerService service = new CompilerService(4);

    @Test
    void cHelloWorldAndScanfInput() {
        var req = new CompilerRunRequest(
                "c",
                "main.c",
                List.of(new SourceFile("main.c",
                        "#include <stdio.h>\nint main(){int x; scanf(\"%d\", &x); printf(\"VAL=%d\", x*2); return 0;}")),
                "21\n"
        );
        CompilerRunResponse res = service.run(req);
        assertEquals("SUCCESS", res.getStatus());
        assertEquals(0, res.getExitCode());
        assertEquals("VAL=42", res.getStdout());
    }

    @Test
    void cMultiFileWithHeader() {
        var req = new CompilerRunRequest(
                "c",
                "programs/main.c",
                List.of(
                        new SourceFile("programs/utils.h", "int add(int a, int b);"),
                        new SourceFile("programs/utils.c", "#include \"utils.h\"\nint add(int a, int b){return a+b;}"),
                        new SourceFile("programs/main.c",
                                "#include <stdio.h>\n#include \"utils.h\"\nint main(){printf(\"%d\", add(3,4)); return 0;}")
                ),
                ""
        );
        CompilerRunResponse res = service.run(req);
        assertEquals("SUCCESS", res.getStatus());
        assertEquals("7", res.getStdout());
    }

    @Test
    void cSyntaxErrorPopulatesProblems() {
        var req = new CompilerRunRequest(
                "c",
                "main.c",
                List.of(new SourceFile("main.c", "int main() { return 0 }")),
                ""
        );
        CompilerRunResponse res = service.run(req);
        assertEquals("COMPILATION_ERROR", res.getStatus());
        assertFalse(res.getProblems().isEmpty());
    }

    @Test
    void cInfiniteLoopTimesOut() {
        var req = new CompilerRunRequest(
                "c",
                "main.c",
                List.of(new SourceFile("main.c", "int main(){ while(1){} return 0; }")),
                ""
        );
        CompilerRunResponse res = service.run(req);
        assertEquals("TIME_LIMIT_EXCEEDED", res.getStatus());
        assertTrue(res.isTimedOut());
    }

    @Test
    void cExcessiveOutputIsTruncated() {
        var req = new CompilerRunRequest(
                "c",
                "main.c",
                List.of(new SourceFile("main.c",
                        "#include <stdio.h>\nint main(){ for(int i=0;i<20000;i++) printf(\"AAAAAAAAAA\\n\"); return 0; }")),
                ""
        );
        CompilerRunResponse res = service.run(req);
        assertEquals("OUTPUT_LIMIT_EXCEEDED", res.getStatus());
        assertTrue(res.isOutputTruncated());
        assertTrue(res.getStdout().contains("Output truncated"));
    }

    @Test
    void javaScannerAndMultiFile() {
        var req = new CompilerRunRequest(
                "java",
                "java/Main.java",
                List.of(
                        new SourceFile("java/Helper.java", "public class Helper { public static int sq(int x){ return x*x; } }"),
                        new SourceFile("java/Main.java",
                                "import java.util.Scanner;\npublic class Main { public static void main(String[] a){ Scanner s=new Scanner(System.in); int n=s.nextInt(); System.out.print(Helper.sq(n)); } }")
                ),
                "9\n"
        );
        CompilerRunResponse res = service.run(req);
        assertEquals("SUCCESS", res.getStatus());
        assertEquals("81", res.getStdout());
    }

    @Test
    void javaStackOverflowErrorHandledCleanly() {
        var req = new CompilerRunRequest(
                "java",
                "Main.java",
                List.of(new SourceFile("Main.java",
                        "public class Main { static int f(int x){ return f(x+1)+1; } public static void main(String[] a){ System.out.println(f(1)); } }")),
                ""
        );
        CompilerRunResponse res = service.run(req);
        assertEquals("RUNTIME_ERROR", res.getStatus());
        assertEquals("STACK_OVERFLOW", res.getErrorCategory());
    }

    @Test
    void javaInvalidClassFileNameProducesCompilationError() {
        var req = new CompilerRunRequest(
                "java",
                "Main.java",
                List.of(new SourceFile("Main.java", "public class WrongName { public static void main(String[] a){} }")),
                ""
        );
        CompilerRunResponse res = service.run(req);
        assertEquals("COMPILATION_ERROR", res.getStatus());
        assertFalse(res.getProblems().isEmpty());
    }

    @Test
    void rejectsPathTraversal() {
        var req = new CompilerRunRequest(
                "c",
                "../evil.c",
                List.of(new SourceFile("../evil.c", "int main(){return 0;}")),
                ""
        );
        CompilerRunResponse res = service.run(req);
        assertEquals("VALIDATION_ERROR", res.getStatus());
    }

    @Test
    void pythonHelloAndStdin() {
        var req = new CompilerRunRequest(
                "python",
                "main.py",
                List.of(new SourceFile("main.py", "n = int(input())\nprint(n * 2)")),
                "21\n"
        );
        CompilerRunResponse res = service.run(req);
        assertEquals("SUCCESS", res.getStatus());
        assertTrue(res.getStdout().contains("42"));
    }

    @Test
    void pythonSyntaxErrorProducesCompilationError() {
        var req = new CompilerRunRequest(
                "python",
                "main.py",
                List.of(new SourceFile("main.py", "def broken(:\n    pass")),
                ""
        );
        CompilerRunResponse res = service.run(req);
        assertEquals("COMPILATION_ERROR", res.getStatus());
        assertFalse(res.getProblems().isEmpty());
    }

    @Test
    void anotherProgramInTheWorkspaceDoesNotBreakTheChosenOne() {
        var res = service.run(new CompilerRunRequest("c", "a.c", List.of(
                new SourceFile("a.c", "#include <stdio.h>\nint main(){printf(\"A\");return 0;}"),
                new SourceFile("b.c", "#include <stdio.h>\nint main(){printf(\"B\");return 0;}")), ""));
        assertEquals("SUCCESS", res.getStatus(), res.getCompilerOutput());
        assertEquals("A", res.getStdout());
    }

    @Test
    void cHelperInAnotherFolderIsStillFound() {
        var res = service.run(new CompilerRunRequest("c", "src/main.c", List.of(
                new SourceFile("src/main.c", "#include <stdio.h>\nint two(void);\nint main(){printf(\"%d\", two());return 0;}"),
                new SourceFile("lib/two.c", "int two(void){return 2;}")), ""));
        assertEquals("SUCCESS", res.getStatus(), res.getCompilerOutput());
        assertEquals("2", res.getStdout());
    }

    @Test
    void sourceSetsIgnoreMainInsideCommentsAndStrings() {
        var files = new java.util.LinkedHashMap<String, String>();
        files.put("main.c", "int main(){return 0;}");
        files.put("helper.c", "/* called by main() */ char q='\"'; const char *s = \"main(\"; // main()\nint h(void){return 1;}");
        files.put("other.c", "int main (void){return 1;}");
        assertEquals(List.of("main.c", "helper.c"), CompilerService.cSourceSets(files, "main.c").getFirst());
    }

    @Test
    void brokenUnrelatedJavaFileDoesNotBlockTheEntryFile() {
        var res = service.run(new CompilerRunRequest("java", "app/Main.java", List.of(
                new SourceFile("app/Main.java", "package app; public class Main { public static void main(String[] a){ System.out.print(app.util.U.v()); } }"),
                new SourceFile("app/util/U.java", "package app.util; public class U { public static int v(){ return 5; } }"),
                new SourceFile("Broken.java", "public class Broken {")), ""));
        assertEquals("SUCCESS", res.getStatus(), res.getCompilerOutput());
        assertEquals("5", res.getStdout());
    }

    @Test
    void javaHelperInADifferentlyNamedFileIsFound() {
        var res = service.run(new CompilerRunRequest("java", "Main.java", List.of(
                new SourceFile("Main.java", "public class Main { public static void main(String[] a){ System.out.print(H.v()); } }"),
                new SourceFile("Helpers.java", "class H { static int v(){ return 6; } }")), ""));
        assertEquals("SUCCESS", res.getStatus(), res.getCompilerOutput());
        assertEquals("6", res.getStdout());
    }

    @Test
    void programsAreRefusedWhenSwitchedOff() {
        var off = new CompilerService(1, new CompilerSandbox("off"));
        var res = off.run(new CompilerRunRequest("c", "main.c",
                List.of(new SourceFile("main.c", "int main(){return 0;}")), ""));
        assertEquals("VALIDATION_ERROR", res.getStatus());
        assertTrue(res.getStderr().contains("switched off"));
    }

    @Test
    void sandboxHidesTheNetworkEnvironmentAndServerFolders() {
        var command = CompilerSandbox.sandboxed(List.of("./main"), java.nio.file.Path.of("work"));
        assertTrue(command.containsAll(List.of("--unshare-all", "--clearenv", "--die-with-parent")));
        assertFalse(command.contains("--share-net"));
        for (String hidden : List.of("/", "/etc", "/home", "/opt", "/var", "/root", "/srv")) {
            assertFalse(command.contains(hidden), hidden);
        }
        assertEquals("./main", command.getLast());
    }
}
