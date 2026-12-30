package com.kvn.promptstore.billing;

import com.kvn.promptstore.web.BadRequestException;

/** How often Pro is paid for. The name in lower case is Razorpay's word for it, and ours in the table and the API. */
public enum Period {
    MONTHLY, YEARLY;

    /** Monthly when nothing is said, as pages from before there was a choice do. */
    public static Period of(String word) {
        if (word == null || word.equals("monthly")) {
            return MONTHLY;
        }
        if (word.equals("yearly")) {
            return YEARLY;
        }
        throw new BadRequestException("Choose monthly or yearly.");
    }

    public String word() {
        return this == YEARLY ? "yearly" : "monthly";
    }
}
