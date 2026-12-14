package com.selva.authportal.controller;

import com.selva.authportal.service.AcademicAdminService;
import com.selva.authportal.service.AcademicScope;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin/academics")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AcademicAdminController {
    private final AcademicAdminService academics;

    record Assignment(long facultyId) {}

    @GetMapping("/faculty")
    public List<Map<String, Object>> faculty() { return academics.faculty(); }

    @GetMapping("/{session}/{semester}/{branch}")
    public Map<String, Object> overview(@PathVariable int session, @PathVariable int semester, @PathVariable String branch) {
        return academics.overview(new AcademicScope(session, semester, branch));
    }

    @GetMapping("/{session}/{semester}/{branch}/students")
    public List<Map<String, Object>> students(@PathVariable int session, @PathVariable int semester, @PathVariable String branch) {
        return academics.students(new AcademicScope(session, semester, branch));
    }

    @PostMapping("/{session}/{semester}/{branch}/students")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void enroll(@PathVariable int session, @PathVariable int semester, @PathVariable String branch,
                       @RequestBody AcademicAdminService.EnrollmentInput input) {
        academics.enrollExisting(new AcademicScope(session, semester, branch), input);
    }

    @PostMapping("/{session}/{semester}/{branch}/import")
    public AcademicAdminService.Preview importStudents(@PathVariable int session, @PathVariable int semester,
            @PathVariable String branch, @RequestParam MultipartFile workbook,
            @RequestParam(defaultValue = "") String year, @RequestParam(defaultValue = "") String section,
            @RequestParam(required = false) String fingerprint) {
        return runImport(new AcademicAdminService.ImportTarget(session, semester, branch), workbook, year, section, fingerprint);
    }

    @PostMapping("/student-import/{session}/{semester}")
    public AcademicAdminService.Preview importStudentRoster(@PathVariable int session, @PathVariable int semester,
            @RequestParam MultipartFile workbook, @RequestParam(defaultValue = "") String year,
            @RequestParam(defaultValue = "") String section, @RequestParam(required = false) String fingerprint) {
        return runImport(new AcademicAdminService.ImportTarget(session, semester, ""), workbook, year, section, fingerprint);
    }

    private AcademicAdminService.Preview runImport(AcademicAdminService.ImportTarget target, MultipartFile workbook,
                                                  String year, String section, String fingerprint) {
        return fingerprint == null ? academics.preview(target, workbook, year, section)
                : academics.apply(target, workbook, year, section, fingerprint);
    }

    @PostMapping("/{session}/{semester}/{branch}/labs")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void createLab(@PathVariable int session, @PathVariable int semester, @PathVariable String branch,
                          @RequestBody AcademicAdminService.LabInput input) {
        academics.createLab(new AcademicScope(session, semester, branch), input);
    }

    @PutMapping("/labs/{id}/faculty")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void assign(@PathVariable long id, @RequestBody Assignment assignment) {
        academics.assign(id, assignment.facultyId());
    }
}
