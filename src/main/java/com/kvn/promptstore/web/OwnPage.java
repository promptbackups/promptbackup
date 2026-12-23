package com.kvn.promptstore.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * Downloads that are for PromptBackup's own page only. A browser sends no {@code Origin} for a download, so
 * {@link LocalOriginFilter} can't tell a link on another site apart; {@code Sec-Fetch-Site} can.
 */
public final class OwnPage {

    private OwnPage() {
    }

    /**
     * A 403 saying {@code refusal} for a request from another site ({@code Sec-Fetch-Site: cross-site}); the page's own
     * links, an address typed in and tools that send no such header pass.
     */
    public static void only(String fetchSite, String refusal) {
        if ("cross-site".equalsIgnoreCase(fetchSite)) {
            ProblemDetail refused = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, refusal);
            refused.setTitle("Forbidden");
            throw new ErrorResponseException(HttpStatus.FORBIDDEN, refused, null);
        }
    }
}
