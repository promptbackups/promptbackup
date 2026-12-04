package com.kvn.promptstore.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ErrorText;
import java.net.ConnectException;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.CannotCreateTransactionException;

class ToolErrorsTest {

    @Test
    void messagesWrittenForPeoplePassThrough() {
        assertThatThrownBy(() -> ToolErrors.plain("t", () -> {
            throw new BadRequestException("The prompt text is empty");
        })).isInstanceOf(BadRequestException.class).hasMessage("The prompt text is empty");
        assertThat(ToolErrors.plain("t", () -> "Backed up as #1")).isEqualTo("Backed up as #1");
    }

    @Test
    void aDatabaseOutageIsSaidPlainly() {
        assertThatThrownBy(() -> ToolErrors.plain("t", () -> {
            throw new CannotCreateTransactionException("Could not open JDBC Connection for transaction",
                    new ConnectException("Connection refused: getsockopt"));
        })).hasMessage(ErrorText.DATABASE_DOWN);
    }

    @Test
    void aBugIsSaidPlainlyWithoutInternals() {
        assertThatThrownBy(() -> ToolErrors.plain("t", () -> {
            throw new NullPointerException("Cannot invoke \"String.length()\" because \"s\" is null");
        })).hasMessage(ErrorText.UNEXPECTED);
    }
}
