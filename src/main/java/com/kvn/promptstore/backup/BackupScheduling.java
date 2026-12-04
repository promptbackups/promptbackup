package com.kvn.promptstore.backup;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Enables the nightly backup ({@link BackupFiles#nightly()}); {@code promptstore.backup.cron=-} turns it off. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class BackupScheduling {
}
