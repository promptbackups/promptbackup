package com.kvn.promptstore.cloud;

/** A cloud account; {@code subject} is the sign-in provider's id for the person. */
public record Account(long id, String subject, String email) {
}
