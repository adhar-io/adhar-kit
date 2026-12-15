package com.adhar.kit.test.temporal.sample;

import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * The smallest worker: the Temporal starter, adhar-kit-temporal, one workflow and one activity. This
 * module's test classpath carries JDBC for the batch tests; a worker has no database.
 */
@SpringBootApplication(excludeName = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration")
public class ReminderApplication {
}
