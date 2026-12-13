package com.selva.authportal.repository;

import com.selva.authportal.dto.CareerCompassClickDetailDTO;
import com.selva.authportal.dto.CareerCompassOverviewResponse;
import com.selva.authportal.model.CareerCompassClick;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for CSE Career Compass click tracking and analytics.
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

    @Query(value = """
            SELECT new com.selva.authportal.dto.CareerCompassClickDetailDTO(
                c.id, u.id, u.name, u.email, u.role, c.clickedAt
            )
            FROM CareerCompassClick c
            JOIN c.user u
            ORDER BY c.clickedAt DESC, c.id DESC
            """,
            countQuery = "SELECT COUNT(c) FROM CareerCompassClick c")
    Page<CareerCompassClickDetailDTO> findAllClickDetails(Pageable pageable);
}
