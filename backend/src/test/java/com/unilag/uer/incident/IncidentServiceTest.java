package com.unilag.uer.incident;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.access.AccessDeniedException;

class IncidentServiceTest {

    private IncidentRepository repository;
    private SimpMessagingTemplate messagingTemplate;
    private IncidentService service;

    @BeforeEach
    void setUp() {
        repository = mock(IncidentRepository.class);
        messagingTemplate = mock(SimpMessagingTemplate.class);
        service = new IncidentService(repository, messagingTemplate);
        when(repository.existsById(anyString())).thenReturn(false);
        when(repository.save(any(Incident.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void createIncident_generatesServerIdAndTimestamp_ignoresClientValues() {
        IncidentRequest request = IncidentRequest.builder()
                .id("client-supplied")
                .time("99:99")
                .type("Fire Incidence Report")
                .locationText("Senate Building")
                .tagged("Fire Station")
                .severity("high")
                .text("Smoke seen")
                .images(List.of())
                .build();

        Incident saved = service.createIncident(request, "reporter-1");

        assertNotNull(saved.getId());
        assertTrue(saved.getId().matches("INC-\\d{8}-[A-Z0-9]{6}"));
        assertNotNull(saved.getReportedAt());
        assertNotNull(saved.getTime());
        assertEquals("high", saved.getSeverity());
        assertEquals("Fire Station", saved.getTagged());
        assertEquals("reporter-1", saved.getReporterId());
        verify(messagingTemplate).convertAndSend("/topic/incidents", saved);
    }

    @Test
    void createIncident_defaultsSeverityToMediumWhenMissing() {
        Incident saved = service.createIncident(validRequest().severity(null).build(), "reporter-1");
        assertEquals("medium", saved.getSeverity());
    }

    @Test
    void createIncident_rejectsInvalidSeverity() {
        IncidentRequest request = validRequest().severity("critical").build();
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.createIncident(request, "reporter-1"));
        assertTrue(ex.getMessage().contains("Invalid severity"));
    }

    @Test
    void createIncident_normalizesKnownDepartments_caseAndSpacing() {
        Incident saved = service.createIncident(validRequest().tagged("  fire station , medical center ").build(), "reporter-1");
        assertEquals("Fire Station, Medical Center", saved.getTagged());
    }

    @Test
    void createIncident_normalizesAllSpecificDepartmentsToGeneral() {
        Incident saved = service.createIncident(
                validRequest().tagged("Alpha Base, Medical Center, Fire Station").build(), "reporter-1");
        assertEquals("General Dispatch", saved.getTagged());
    }

    @Test
    void createIncident_rejectsUnknownDepartmentTag() {
        IncidentRequest request = validRequest().tagged("Security Office").build();
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.createIncident(request, "reporter-1"));
        assertTrue(ex.getMessage().contains("Unknown department tag"));
    }

    @Test
    void createIncident_rejectsTooManyImages() {
        IncidentRequest request = validRequest()
                .images(List.of("data:image/png;base64,AAAA", "data:image/png;base64,AAAA",
                        "data:image/png;base64,AAAA", "data:image/png;base64,AAAA", "data:image/png;base64,AAAA"))
                .build();
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.createIncident(request, "reporter-1"));
        assertTrue(ex.getMessage().contains("at most 4"));
    }

    @Test
    void createIncident_rejectsInvalidImagePayload() {
        IncidentRequest request = validRequest().images(List.of("https://example.com/img.png")).build();
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.createIncident(request, "reporter-1"));
        assertTrue(ex.getMessage().contains("data image URLs"));
    }

    @Test
    void createIncident_idempotentReplayReturnsExistingForSameReporter() {
        Incident existing = Incident.builder()
                .id("INC-20261214-ABC123")
                .reporterId("reporter-1")
                .tagged("Alpha Base")
                .status("Reported")
                .build();
        when(repository.findById("INC-20261214-ABC123")).thenReturn(Optional.of(existing));

        Incident result = service.createIncident(
                validRequest().id("INC-20261214-ABC123").build(), "reporter-1");

        assertEquals(existing, result);
        verify(repository, never()).save(any(Incident.class));
        verify(messagingTemplate, never()).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    void getIncidents_scopesResponderToOwnUnitAndGeneral() {
        when(repository.findVisibleToUnit("General Dispatch", "Alpha Base")).thenReturn(List.of(
                incident("1", "Alpha Base", Instant.parse("2026-12-14T10:00:00Z")),
                incident("2", "General Dispatch", Instant.parse("2026-12-14T11:00:00Z")),
                incident("4", "Alpha Base, Fire Station", Instant.parse("2026-12-14T09:00:00Z"))));

        List<Incident> result = service.getIncidents(Optional.of("Alpha Base"));

        assertEquals(List.of("2", "1", "4"), result.stream().map(Incident::getId).toList());
        verify(repository, never()).findAll();
    }

    @Test
    void getIncidents_generalDispatchUnitHasAllAccess() {
        when(repository.findAll()).thenReturn(List.of(
                incident("1", "Alpha Base", Instant.parse("2026-12-14T10:00:00Z")),
                incident("2", "General Dispatch", Instant.parse("2026-12-14T11:00:00Z")),
                incident("3", "Medical Center", Instant.parse("2026-12-14T12:00:00Z"))));

        List<Incident> result = service.getIncidents(Optional.of("General Dispatch"));

        assertEquals(List.of("3", "2", "1"), result.stream().map(Incident::getId).toList());
    }

    @Test
    void requireUnitAccess_deniesResponderOutsideUnit() {
        Incident incident = incident("1", "Medical Center", Instant.parse("2026-12-14T10:00:00Z"));
        when(repository.findById("1")).thenReturn(Optional.of(incident));

        assertThrows(AccessDeniedException.class,
                () -> service.updateStatus("1", "En Route", "Alpha Base"));
    }

    private static IncidentRequest.IncidentRequestBuilder validRequest() {
        return IncidentRequest.builder()
                .type("Fire Incidence Report")
                .locationText("Senate Building")
                .tagged("Fire Station")
                .severity("medium")
                .text("Smoke seen")
                .images(List.of());
    }

    private static Incident incident(String id, String tagged, Instant reportedAt) {
        return Incident.builder()
                .id(id)
                .tagged(tagged)
                .reportedAt(reportedAt)
                .time("10:00 AM")
                .status("Reported")
                .build();
    }
}
