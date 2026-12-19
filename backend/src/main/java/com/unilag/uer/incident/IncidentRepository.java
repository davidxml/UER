package com.unilag.uer.incident;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Data access for {@link Incident}. All existing incidents are keyed by the
 * client-generated id string.
 */
public interface IncidentRepository extends JpaRepository<Incident, String> {

    /**
     * Returns incidents routed to a given department, matching the department
     * substring within the comma-joined {@code tagged} column.
     */
    List<Incident> findByTaggedContaining(String department);

    /** Incidents filed by one reporter. */
    List<Incident> findByReporterId(String reporterId);

    /**
     * Incidents visible to a responder unit: unit-tagged incidents plus
     * General Dispatch incidents (which are visible to all units).
     */
    @Query("SELECT i FROM Incident i WHERE i.tagged = :general OR i.tagged LIKE CONCAT('%', :unit, '%')")
    List<Incident> findVisibleToUnit(@Param("general") String general, @Param("unit") String unit);
}
