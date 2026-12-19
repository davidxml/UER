package com.unilag.uer.incident;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

/**
 * Business logic for UER incidents. Thin layer — validates inputs and
 * delegates persistence to {@link IncidentRepository}. No department routing
 * or inference; that is the client's responsibility.
 */
@Service
public class IncidentService {

    private static final Set<String> VALID_STATUSES = Set.of("Reported", "En Route", "Resolved");
    private static final Set<String> VALID_SEVERITIES = Set.of("high", "medium", "low");
    /** Specific responder departments. Tagging all of these normalizes to General Dispatch. */
    private static final Set<String> SPECIFIC_DEPARTMENTS = Set.of(
            "Alpha Base", "Medical Center", "Fire Station");
    private static final Set<String> ALLOWED_DEPARTMENTS = Set.of(
            "Alpha Base", "Medical Center", "Fire Station", "General Dispatch");
    private static final String GENERAL_TAG = "General Dispatch";
    private static final ZoneId DISPLAY_ZONE = ZoneId.of("Africa/Lagos");
    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter.ofPattern("hh:mm a");
    private static final DateTimeFormatter ID_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final char[] ID_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int MAX_IMAGES = 4;
    private static final int MAX_IMAGE_CHARS = 1_500_000; // ~1.1MB binary as base64 data URL
    private static final int MAX_TOTAL_IMAGE_CHARS = 5_000_000;
    private static final int MAX_IMAGE_BYTES = 1_000_000;
    private static final int MAX_TOTAL_IMAGE_BYTES = 4_000_000;
    private static final int MAX_TEXT_CHARS = 5_000;
    private static final int MAX_LOCATION_TEXT_CHARS = 500;
    private static final int MAX_SHORT_TEXT_CHARS = 200;
    private static final Set<String> ALLOWED_IMAGE_MIME_TYPES = Set.of(
            "image/jpeg", "image/jpg", "image/png", "image/webp");

    private final IncidentRepository repository;
    private final SimpMessagingTemplate messagingTemplate;

    public IncidentService(IncidentRepository repository, SimpMessagingTemplate messagingTemplate) {
        this.repository = repository;
        this.messagingTemplate = messagingTemplate;
    }

    /**
     * Persists a new incident on behalf of the authenticated reporter. The
     * reporter id is taken from the security context, never from the body.
     * Incident ID and report timestamp are server-generated.
     */
    public Incident createIncident(IncidentRequest request, String reporterId) {
        String locationText = requireTrimmed(request.getLocationText(), "locationText", MAX_LOCATION_TEXT_CHARS);
        String text = requireTrimmed(request.getText(), "text", MAX_TEXT_CHARS);
        String type = trimToNull(request.getType(), "type", MAX_SHORT_TEXT_CHARS);
        String location = trimToNull(request.getLocation(), "location", MAX_SHORT_TEXT_CHARS);
        String severity = normalizeSeverity(request.getSeverity());
        List<String> images = normalizeImages(request.getImages());

        // Idempotent replay: if a client resends an existing incident id for the same
        // reporter (e.g. offline retry), return the original record unchanged.
        String requestedId = request.getId();
        if (requestedId != null && !requestedId.isBlank()) {
            Optional<Incident> existing = repository.findById(requestedId.trim());
            if (existing.isPresent() && reporterId != null && reporterId.equals(existing.get().getReporterId())) {
                return existing.get();
            }
        }

        Instant reportedAt = Instant.now();
        Incident incident = Incident.builder()
                .id(generateIncidentId(reportedAt))
                .type(type)
                .location(location)
                .locationText(locationText)
                .time(formatDisplayTime(reportedAt))
                .reportedAt(reportedAt)
                .status("Reported")
                .tagged(normalizeTagged(request.getTagged()))
                .severity(severity)
                .text(text)
                .images(images)
                .reporterId(reporterId)
                .build();

        Incident saved = repository.save(incident);
        messagingTemplate.convertAndSend("/topic/incidents", saved);
        return saved;
    }

    private String generateIncidentId(Instant reportedAt) {
        String date = ID_DATE.format(reportedAt.atZone(DISPLAY_ZONE));
        for (int attempt = 0; attempt < 5; attempt++) {
            StringBuilder suffix = new StringBuilder(6);
            for (int i = 0; i < 6; i++) {
                suffix.append(ID_ALPHABET[RANDOM.nextInt(ID_ALPHABET.length)]);
            }
            String id = "INC-" + date + "-" + suffix;
            if (!repository.existsById(id)) {
                return id;
            }
        }
        // Extremely unlikely fallback: add more entropy.
        return "INC-" + date + "-" + java.util.UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private static String formatDisplayTime(Instant reportedAt) {
        return DISPLAY_TIME.format(reportedAt.atZone(DISPLAY_ZONE)).toUpperCase();
    }

    /**
     * Normalizes routing tags:
     * <ul>
     *   <li>Blank/null → {@code General Dispatch}</li>
     *   <li>Contains {@code General Dispatch} → {@code General Dispatch}</li>
     *   <li>Tags all specific departments (Alpha Base, Medical Center, Fire Station)
     *       → {@code General Dispatch} (visible to all departments)</li>
     *   <li>Unknown departments are rejected.</li>
     * </ul>
     */
    static String normalizeTagged(String tagged) {
        if (tagged == null || tagged.isBlank()) {
            return GENERAL_TAG;
        }
        List<String> parts = java.util.Arrays.stream(tagged.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(IncidentService::canonicalDepartment)
                .distinct()
                .toList();
        if (parts.isEmpty() || parts.contains(GENERAL_TAG)) {
            return GENERAL_TAG;
        }
        if (parts.containsAll(SPECIFIC_DEPARTMENTS)) {
            return GENERAL_TAG;
        }
        return String.join(", ", parts);
    }

    private static String canonicalDepartment(String value) {
        for (String allowed : ALLOWED_DEPARTMENTS) {
            if (allowed.equalsIgnoreCase(value)) {
                return allowed;
            }
        }
        throw new IllegalArgumentException("Unknown department tag: " + value);
    }

    private static String requireTrimmed(String value, String field, int maxChars) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxChars) {
            throw new IllegalArgumentException(field + " must be at most " + maxChars + " characters");
        }
        return trimmed;
    }

    private static String trimToNull(String value, String field, int maxChars) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.length() > maxChars) {
            throw new IllegalArgumentException(field + " must be at most " + maxChars + " characters");
        }
        return trimmed;
    }

    private static String normalizeSeverity(String severity) {
        if (severity == null || severity.isBlank()) {
            return "medium";
        }
        String normalized = severity.trim().toLowerCase();
        if (!VALID_SEVERITIES.contains(normalized)) {
            throw new IllegalArgumentException(
                    "Invalid severity: " + severity + ". Must be one of " + VALID_SEVERITIES);
        }
        return normalized;
    }

    private static List<String> normalizeImages(List<String> images) {
        if (images == null || images.isEmpty()) {
            return List.of();
        }
        if (images.size() > MAX_IMAGES) {
            throw new IllegalArgumentException("images must contain at most " + MAX_IMAGES + " items");
        }
        int totalChars = 0;
        int totalBytes = 0;
        for (String image : images) {
            if (image == null || image.isBlank()) {
                throw new IllegalArgumentException("images must not contain blank values");
            }
            int len = image.length();
            if (len > MAX_IMAGE_CHARS) {
                throw new IllegalArgumentException("each image must be at most " + MAX_IMAGE_CHARS + " characters");
            }
            totalChars += len;
            if (totalChars > MAX_TOTAL_IMAGE_CHARS) {
                throw new IllegalArgumentException("total image payload is too large");
            }
            totalBytes += validateImageDataUrl(image);
            if (totalBytes > MAX_TOTAL_IMAGE_BYTES) {
                throw new IllegalArgumentException("total image payload is too large");
            }
        }
        return List.copyOf(images);
    }

    private static int validateImageDataUrl(String image) {
        if (!image.startsWith("data:") || !image.contains(";base64,")) {
            throw new IllegalArgumentException("images must be base64 data image URLs");
        }
        int comma = image.indexOf(',');
        String metadata = image.substring(5, comma); // after "data:"
        String mimeType = metadata.substring(0, metadata.indexOf(';')).toLowerCase();
        if (!ALLOWED_IMAGE_MIME_TYPES.contains(mimeType)) {
            throw new IllegalArgumentException(
                    "Unsupported image type. Allowed: jpeg, png, webp");
        }

        String base64 = image.substring(comma + 1);
        final byte[] decoded;
        try {
            decoded = Base64.getMimeDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("image data is not valid base64");
        }
        if (decoded.length == 0 || decoded.length > MAX_IMAGE_BYTES) {
            throw new IllegalArgumentException("each image must be at most 1MB");
        }
        return decoded.length;
    }

    static boolean isVisibleToUnit(String tagged, String unit) {
        if (unit == null || unit.isBlank()) {
            return true;
        }
        // General Dispatch responders oversee all campus security incidents.
        if (GENERAL_TAG.equals(unit.trim())) {
            return true;
        }
        if (tagged == null || tagged.isBlank()) {
            return false;
        }
        if (GENERAL_TAG.equals(tagged.trim())) {
            return true; // General incidents are visible to all departments/units.
        }
        return java.util.Arrays.stream(tagged.split(","))
                .map(String::trim)
                .anyMatch(unit::equals);
    }

    /**
     * Returns every incident visible to the caller. When a department/unit is
     * supplied, the list includes incidents routed to that unit and
     * {@code General Dispatch} incidents (visible to all departments). Results
     * are sorted newest first.
     */
    public List<Incident> getIncidents(Optional<String> department) {
        String unit = department.filter(d -> !d.isBlank()).map(String::trim).orElse(null);
        List<Incident> incidents;
        if (unit == null || GENERAL_TAG.equals(unit)) {
            // Admin (null) and General Dispatch responders have campus-wide access.
            incidents = repository.findAll();
        } else {
            incidents = repository.findVisibleToUnit(GENERAL_TAG, unit);
        }

        return incidents.stream()
                .sorted(NEWEST_FIRST)
                .toList();
    }

    /** Incidents created by one reporter. */
    public List<Incident> getIncidentsForReporter(String reporterId) {
        return repository.findByReporterId(reporterId).stream()
                .sorted(NEWEST_FIRST)
                .toList();
    }

    private static final Comparator<Incident> NEWEST_FIRST =
            Comparator.comparing(Incident::getReportedAt, Comparator.nullsLast(Comparator.reverseOrder()))
                    .thenComparing(Incident::getTime, Comparator.nullsLast(Comparator.reverseOrder()))
                    .thenComparing(Incident::getId, Comparator.nullsLast(Comparator.reverseOrder()));

    /**
     * Returns a single incident. Responders may only read incidents routed to
     * their own unit; a null {@code unit} means unrestricted (admin).
     */
    public Incident getIncidentById(String id, String unit) {
        Incident incident = getIncidentById(id);
        requireUnitAccess(incident, unit);
        return incident;
    }

    private Incident getIncidentById(String id) {
        return repository.findById(id)
                .orElseThrow(() -> new java.util.NoSuchElementException(
                        "Incident not found: " + id));
    }

    /**
     * Advances an incident's lifecycle. Only the three defined values are
     * accepted. Responders may only change incidents tagged to their unit.
     */
    public Incident updateStatus(String id, String newStatus, String unit) {
        String status = newStatus == null ? "" : newStatus.trim();
        if (!VALID_STATUSES.contains(status)) {
            throw new IllegalArgumentException(
                    "Invalid status: " + newStatus + ". Must be one of " + VALID_STATUSES);
        }

        Incident incident = getIncidentById(id);
        requireUnitAccess(incident, unit);
        incident.setStatus(status);
        Incident updated = repository.save(incident);
        messagingTemplate.convertAndSend("/topic/incidents", updated);
        return updated;
    }

    /**
     * Reassigns an incident's severity. Only the three defined values are
     * accepted. Responders may only change incidents tagged to their unit.
     */
    public Incident updateSeverity(String id, String newSeverity, String unit) {
        String severity = newSeverity == null ? "" : newSeverity.trim().toLowerCase();
        if (!VALID_SEVERITIES.contains(severity)) {
            throw new IllegalArgumentException(
                    "Invalid severity: " + newSeverity + ". Must be one of " + VALID_SEVERITIES);
        }

        Incident incident = getIncidentById(id);
        requireUnitAccess(incident, unit);
        incident.setSeverity(severity);
        Incident updated = repository.save(incident);
        messagingTemplate.convertAndSend("/topic/incidents", updated);
        return updated;
    }

    private static void requireUnitAccess(Incident incident, String unit) {
        if (unit == null) {
            return;
        }
        if (!isVisibleToUnit(incident.getTagged(), unit)) {
            throw new AccessDeniedException("This incident is not assigned to your unit");
        }
    }
}
