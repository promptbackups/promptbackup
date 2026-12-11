package com.kvn.promptstore.mcp;

import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import java.util.List;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.stereotype.Component;

/**
 * Gives the /mcp server its tools with {@link ToolErrors#once} around each one, so a failed call says its sentence
 * once (PBACKUP-6). Spring AI builds that tool list from the {@code @McpTool} methods itself, so it is changed here,
 * before the server takes it; {@link SseMcpServerConfig} builds the /sse list and does the same there.
 */
@Component
class OneErrorSentence implements BeanPostProcessor {

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof List<?> list && !list.isEmpty()
                && list.stream().allMatch(McpStatelessServerFeatures.SyncToolSpecification.class::isInstance)) {
            return list.stream()
                    .map(tool -> ToolErrors.once((McpStatelessServerFeatures.SyncToolSpecification) tool))
                    .toList();
        }
        return bean;
    }
}
