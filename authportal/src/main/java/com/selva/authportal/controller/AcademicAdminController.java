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

    record Assignment(Long facultyId, List<Long> facultyIds, List<Long> expectedFacultyIds) {}
    record Course(String name) {}

    @GetMapping("/faculty")
    public List<Map<String, Object>> faculty() { return academics.faculty(); }

    @GetMapping("/branches")
    public List<Map<String, Object>> activeBranches() { return academics.activeBranches(); }

    @GetMapping("/{session}/{semester}/{branch}")
    public Map<String, Object> overview(@PathVariable int session, @PathVariable int semester, @PathVariable String branch,
                                        @RequestParam(defaultValue = "true") boolean includeWeeks) {
        return academics.overview(new AcademicScope(session, semester, branch), includeWeeks);
    }

    @GetMapping("/{session}/{semester}/{branch}/students")
    public List<Map<String, Object>> students(@PathVariable int session, @PathVariable int semester, @PathVariable String branch,
                                              @RequestParam(required = false) Long sectionId) {
        return academics.students(new AcademicScope(session, semester, branch), sectionId);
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
            @RequestParam(defaultValue = "false") boolean useWorkbookBranch,
            @RequestParam(required = false) String fingerprint) {
        return runImport(new AcademicAdminService.ImportTarget(session, semester, branch, !useWorkbookBranch),
                workbook, year, section, fingerprint);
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
        var faculty = assignment.facultyIds() == null && assignment.facultyId() != null
                ? List.of(assignment.facultyId()) : assignment.facultyIds();
        academics.assign(id, faculty, assignment.expectedFacultyIds());
    }

    @PostMapping("/{session}/{semester}/{branch}/lab-courses")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void createCourse(@PathVariable int session, @PathVariable int semester, @PathVariable String branch,
                             @RequestBody Course course) {
        academics.createCourse(new AcademicScope(session, semester, branch), course.name());
    }

    @PostMapping("/{session}/{semester}/{branch}/lab-assignments")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void assignCourse(@PathVariable int session, @PathVariable int semester, @PathVariable String branch,
                             @RequestBody AcademicAdminService.LabAssignment assignment) {
        academics.assignCourse(new AcademicScope(session, semester, branch), assignment);
    }
}
