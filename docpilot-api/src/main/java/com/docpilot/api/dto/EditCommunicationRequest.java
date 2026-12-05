package com.docpilot.api.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * The user's edit. {@code body} is required; {@code subject} is optional and only used for email (if omitted, a
 * leading {@code Subject:} line in the body is used, otherwise the current subject is kept).
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class EditCommunicationRequest {

    private String subject;

    @JsonAlias({"content", "editedContent", "edited_content", "text"})
    private String body;
}
