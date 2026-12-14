package com.selva.authportal.controller;

import com.selva.authportal.service.StudentRosterService;
import com.selva.authportal.service.StudentRosterService.RosterPage;
import com.selva.authportal.service.StudentRosterService.Student;
import com.selva.authportal.service.StudentRosterService.StudentDetails;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/students")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class StudentRosterController {
    private final StudentRosterService roster;

    public record CreateStudent(@NotBlank @Size(max = 32) String studentId,
                                @NotNull @Valid StudentDetails details) {}

    @GetMapping
    public RosterPage list(@RequestParam(defaultValue = "") String query,
                           @RequestParam(defaultValue = "") String branch,
                           @RequestParam(defaultValue = "") String academicYear,
                           @RequestParam(defaultValue = "") String section,
                           @RequestParam(defaultValue = "") String status,
                           @RequestParam(defaultValue = "0") int page,
                           @RequestParam(defaultValue = "12") int size) {
        return roster.list(query, branch, academicYear, section, status, page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Student add(@Valid @RequestBody CreateStudent request) {
        return roster.add(request.studentId(), request.details());
    }

    @PutMapping("/{studentId}")
    public Student update(@PathVariable String studentId, @RequestParam int version,
                          @Valid @RequestBody StudentDetails details) {
        return roster.update(studentId, details, version);
    }
}
