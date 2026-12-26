package com.selva.authportal.repository;

import org.springframework.data.jpa.repository.Modifying;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Spring Data JPA repository for the User entity.
 */
@Repository
public interface UserRepository extends JpaRepository<User, Long>, JpaSpecificationExecutor<User> {

    Optional<User> findByEmail(String email);

    Optional<User> findByGoogleId(String googleId);

    boolean existsByEmail(String email);

    boolean existsByGoogleId(String googleId);

    long countByRole(Role role);

    /** Locks the enabled administrators so two requests cannot remove the last two at the same time. */
    @Query(value = "SELECT id FROM users WHERE role = 'ADMIN' AND enabled = TRUE ORDER BY id FOR UPDATE", nativeQuery = true)
    List<Long> lockEnabledAdminIds();

    /** Reads the stored value even when an older copy of the user is loaded. */
    @Query("SELECT u.tokenVersion FROM User u WHERE u.id = :id")
    int tokenVersion(@Param("id") Long id);

    /** Ends every session of this user. */
    @Modifying
    @Query("UPDATE User u SET u.tokenVersion = u.tokenVersion + 1 WHERE u.id = :id")
    int endSessions(@Param("id") Long id);

    @Query("SELECT u FROM User u WHERE u.role = 'STUDENT' AND LOWER(u.email) LIKE LOWER(CONCAT(:studentId, '@%')) ORDER BY u.id")
    List<User> findStudentAccounts(@Param("studentId") String studentId);

    default Optional<User> findStudentByStudentId(String studentId) {
        return findStudentAccounts(studentId).stream().findFirst();
    }

    interface AdminCounts {
        long getTotalUsers();
        long getStudentCount();
        long getTeacherCount();
        long getAdminCount();
        long getTotalSubmissions();
        long getTotalFeedbacks();
    }

    @Query(value = """
            SELECT COUNT(*) AS totalUsers,
                   COUNT(CASE WHEN role = 'STUDENT' THEN 1 END) AS studentCount,
                   COUNT(CASE WHEN role = 'TEACHER' THEN 1 END) AS teacherCount,
                   COUNT(CASE WHEN role = 'ADMIN' THEN 1 END) AS adminCount,
                   (SELECT COUNT(*) FROM submissions) AS totalSubmissions,
                   (SELECT COUNT(*) FROM teacher_feedbacks) AS totalFeedbacks
            FROM users
            """, nativeQuery = true)
    AdminCounts countAdminStats();

    List<User> findAllByOrderByCreatedAtDesc();

    /**
     * Lightweight projection for teacher evaluation grid student matching.
     * Avoids transferring full User entity state (passwords, timestamps, roles) across remote database connections.
     */
    interface StudentDirectoryProjection {
        String getEmail();
        String getName();
        String getProfilePicture();
        String getBranch();
        String getAcademicYear();
        String getSection();
    }

    @Query("SELECT u.email as email, u.name as name, u.profilePicture as profilePicture, u.branch as branch, u.academicYear as academicYear, u.section as section FROM User u WHERE u.role = 'STUDENT'")
    List<StudentDirectoryProjection> findAllStudentDirectory();

    @Query("""
            SELECT u.email as email, u.name as name FROM User u
            WHERE LOCATE('@', u.email) > 1
              AND UPPER(TRIM(SUBSTRING(u.email, 1, LOCATE('@', u.email) - 1))) IN :studentIds
            ORDER BY u.id
            """)
    List<StudentDirectoryProjection> findHistoryStudentNames(@Param("studentIds") Collection<String> studentIds);
}

