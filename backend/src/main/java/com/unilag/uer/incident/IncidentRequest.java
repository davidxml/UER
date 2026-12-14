package com.unilag.uer.incident;

import java.util.List;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Inbound POST body for a new incident. The server generates authoritative
 * values for {@code id}, {@code reportedAt}, {@code time} (display), and
 * {@code status}; any client-supplied values for those fields are ignored.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class IncidentRequest {

    /** Ignored on create (server generates). Kept for backward compatibility. */
    private String id;

    /** Client-derived report title, e.g. "Fire Incidence Report". */
    private String type;

    /** Legacy placeholder location field, stored as-sent. */
    private String location;

    /** Formatted address, e.g. "Senate Building, University of Lagos". */
    private String locationText;

    /** Ignored on create (server derives display time). Kept for backward compatibility. */
    private String time;

    /** Comma-joined department list, e.g. "Fire Station, Medical Center". */
    private String tagged;

    /** "high" | "medium" | "low". */
    private String severity;

    /** The reporter's original message. */
    private String text;

    /** Base64 photo data-URLs, up to 4. */
    private List<String> images;
}
