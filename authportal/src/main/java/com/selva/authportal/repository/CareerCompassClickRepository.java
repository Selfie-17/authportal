package com.selva.authportal.repository;

import com.selva.authportal.dto.CareerCompassClickDetailDTO;
import com.selva.authportal.dto.CareerCompassOverviewResponse;
import com.selva.authportal.dto.CareerCompassUniqueUserDTO;
import com.selva.authportal.model.CareerCompassClick;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Spring Data JPA repository for CSE Career Compass click tracking and analytics.
 * Uses scalar DTO constructor projections to prevent N+1 lazy user loading.
 */
@Repository
public interface CareerCompassClickRepository extends JpaRepository<CareerCompassClick, Long> {

    @Query("""
            SELECT new com.selva.authportal.dto.CareerCompassOverviewResponse(
                COUNT(DISTINCT c.user.id),
                COUNT(c),
                MAX(c.clickedAt)
            )
            FROM CareerCompassClick c
            """)
    CareerCompassOverviewResponse fetchOverviewSummary();

    @Query("""
            SELECT new com.selva.authportal.dto.CareerCompassClickDetailDTO(
                c.id, u.id, u.name, u.email, u.role, c.clickedAt
            )
            FROM CareerCompassClick c
            JOIN c.user u
            ORDER BY c.clickedAt DESC, c.id DESC
            """)
    List<CareerCompassClickDetailDTO> findAllClickDetails(Pageable pageable);

    @Query("""
            SELECT new com.selva.authportal.dto.CareerCompassUniqueUserDTO(
                u.id, u.name, u.email, u.role, COUNT(c), MIN(c.clickedAt), MAX(c.clickedAt)
            )
            FROM CareerCompassClick c
            JOIN c.user u
            GROUP BY u.id, u.name, u.email, u.role
            ORDER BY MAX(c.clickedAt) DESC, u.id DESC
            """)
    List<CareerCompassUniqueUserDTO> findUniqueUserClickStats(Pageable pageable);
}
