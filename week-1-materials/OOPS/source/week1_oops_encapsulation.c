#include <stdio.h>
#include <string.h>

typedef struct {
    char student_id[16];
    char name[64];
    double marks;
} StudentRecord;

void student_init(StudentRecord *s, const char *id, const char *name, double marks) {
    snprintf(s->student_id, sizeof(s->student_id), "%s", id);
    snprintf(s->name, sizeof(s->name), "%s", name);
    s->marks = (marks >= 0.0 && marks <= 100.0) ? marks : 0.0;
}

int student_set_marks(StudentRecord *s, double new_marks) {
    if (new_marks < 0.0 || new_marks > 100.0) {
        return 0;
    }
    s->marks = new_marks;
    return 1;
}

char student_grade(const StudentRecord *s) {
    if (s->marks >= 90.0) return 'A';
    if (s->marks >= 80.0) return 'B';
    if (s->marks >= 70.0) return 'C';
    if (s->marks >= 60.0) return 'D';
    return 'F';
}

void student_print(const StudentRecord *s) {
    printf("Student[ID=%s, Name=%s, Marks=%.2f, Grade=%c]\n",
           s->student_id, s->name, s->marks, student_grade(s));
}

int main(void) {
    StudentRecord s1, s2;
    student_init(&s1, "N240001", "Ananya", 86.5);
    student_init(&s2, "N240002", "Karthik", 72.0);

    student_print(&s1);
    student_print(&s2);

    if (student_set_marks(&s2, 91.5)) {
        printf("Updated %s marks successfully:\n", s2.student_id);
        student_print(&s2);
    }

    if (!student_set_marks(&s1, 145.0)) {
        printf("Encapsulation guard passed: invalid marks 145.00 rejected.\n");
    }
    return 0;
}
