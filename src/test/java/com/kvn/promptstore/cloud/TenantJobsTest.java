package com.kvn.promptstore.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TenantJobsTest {

    @Test
    void eachAccountRunsBoundToItsOwnSchemaAndOneFailureStopsNobody() {
        List<String> seen = new ArrayList<>();

        List<Long> prepared = new ArrayList<>();

        TenantJobs.forEach(List.of(1L, 2L, 3L), prepared::add, () -> {
            String schema = Tenant.current().orElseThrow();
            if (schema.equals("acct_2")) {
                throw new IllegalStateException("broken account");
            }
            seen.add(schema);
        });

        assertThat(seen).containsExactly("acct_1", "acct_3");
        assertThat(prepared).as("each account's schema is brought up to date first").containsExactly(1L, 2L, 3L);
        assertThat(Tenant.current()).isEmpty();
    }
}
