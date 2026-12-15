package com.adhar.kit.batch.scheduler.quartz;

import com.adhar.kit.batch.config.BatchProperties;
import com.adhar.kit.batch.config.BatchProperties.Quartz.Misfire;
import com.adhar.kit.batch.config.BatchProperties.Quartz.TriggerSettings;
import com.adhar.kit.batch.event.BatchRunEventPublisher;
import com.adhar.kit.batch.listener.BatchRunObserver;
import com.adhar.kit.batch.operator.BatchOperator;
import com.adhar.kit.batch.params.JobParameterSpec;
import com.adhar.kit.batch.params.JobParameterSpecRegistry;
import com.adhar.kit.batch.params.JobParametersResolver;
import com.adhar.kit.batch.params.ParameterValidationException;
import com.adhar.kit.batch.runtime.ExecutionLease;
import com.adhar.kit.batch.runtime.Json;
import com.adhar.kit.batch.scheduler.ScheduleReportWriter;
import com.adhar.kit.batch.scheduler.SchedulerEngine;
import com.adhar.kit.batch.scheduler.SchedulerMetrics;
import com.adhar.kit.batch.scheduler.SlotIdentity;
import com.adhar.kit.batch.scheduler.SlotOutcome;
import lombok.extern.slf4j.Slf4j;
import org.quartz.CronExpression;
import org.quartz.CronScheduleBuilder;
import org.quartz.DailyTimeIntervalScheduleBuilder;
import org.quartz.JobBuilder;
import org.quartz.JobDataMap;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.ScheduleBuilder;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.TimeOfDay;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.quartz.impl.matchers.GroupMatcher;
import org.springframework.batch.core.converter.DefaultJobParametersConverter;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParameter;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.launch.JobExecutionNotRunningException;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;

import java.math.BigDecimal;
import java.text.ParseException;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.zone.ZoneOffsetTransition;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * The engine {@code quartz} of {@link com.adhar.kit.batch.scheduler.BatchScheduler} (design 0025
 * §5.20, D24): a clustered Quartz JDBC job store in the batch schema, shared by every replica of
 * the service, so a slot runs exactly once across them, a replica dying mid-run is re-fired on
 * another one, and each trigger has a misfire policy.
 *
 * <ul>
 *   <li><b>One durable JobDetail per Spring Batch job</b>: key {@code <scheduleName>} in group
 *       {@value #JOB_GROUP}, class {@link BatchLaunchJob} ({@code @DisallowConcurrentExecution},
 *       cluster-wide in a JDBC store), {@code requestsRecovery}, data {@code {job: <bean name>}}.</li>
 *   <li><b>Two trigger groups.</b> {@value #CONFIG_GROUP} holds the configured triggers, named
 *       {@code <scheduleName>.<name>} and reconciled at every start ({@link #afterSingletonsInstantiated}):
 *       added, replaced when their definition changed, removed when no longer configured, and left
 *       alone otherwise, so a misfire waiting in the store survives the restart that handles it.
 *       {@value #RUNTIME_GROUP} holds triggers created while the service runs (runtime calls, and the
 *       resume triggers of {@link #stop()}); they persist and the reconcile never touches them.</li>
 *   <li><b>Shutdown</b>: standby, so this replica acquires nothing new; stop this replica's runs at
 *       their next chunk boundary and wait up to {@code adhar.batch.shutdown.timeout}; each run that
 *       recorded STOPPED stores a one-shot resume trigger carrying its identity verbatim, so another
 *       replica resumes it within one acquisition cycle. A run that did not stop in time is left to
 *       Quartz's recovery on another replica, as if this one had died.</li>
 * </ul>
 *
 * <ul>
 *   <li><b>One service per scheduler name</b> (FQ4): every JobDetail carries the application's
 *       name. A start that finds, under its scheduler name, a JobDetail of another application, or
 *       one naming a job this application does not define and no application at all, fails: two
 *       services on one {@code scheduler-name} and database would each fire the other's triggers.
 *       A JobDetail of this application whose job it no longer defines was retired by a newer
 *       version and is removed, triggers and all (FQ5: the newest start wins).</li>
 *   <li><b>Calendars</b> ({@link CalendarRegistry}) are registered before the triggers that use
 *       them, re-read every {@code calendars.refresh-interval}, and must share their triggers' zone.</li>
 * </ul>
 *
 * <p>The launch itself is {@link BatchLaunchJob}; which slot a fire stands for is
 * {@link SlotResolver}; runtime triggers are {@link BatchTriggers}. The engine records every fire
 * in {@link SchedulerMetrics} and asks the {@link ScheduleReportWriter} for a report after fires and
 * trigger changes.</p>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
@Slf4j
public class QuartzSchedulerEngine implements SchedulerEngine, SmartInitializingSingleton, DisposableBean {

    /** The engine's name, as {@code adhar.batch.scheduler.engine} spells it. */
    public static final String NAME = "quartz";

    /** The JobDetails' group (reserved). */
    public static final String JOB_GROUP = "adhar-batch";

    /** The configured triggers' group (reserved). */
    public static final String CONFIG_GROUP = "adhar-batch-config";

    /** The runtime and resume triggers' group (reserved). */
    public static final String RUNTIME_GROUP = "adhar-batch-runtime";

    /** JobDetail data: the Spring Batch job's bean name. */
    public static final String JOB = "job";

    /** JobDetail data: the application that defines the job (FQ4). */
    public static final String APPLICATION = "adhar.app";

    /** Trigger data: {@value #KIND_CONFIG}, {@value #KIND_NOW}, {@value #KIND_AT} or {@value #KIND_RESUME}. */
    public static final String KIND = "adhar.kind";

    /** {@value #KIND} of a configured trigger. */
    public static final String KIND_CONFIG = "config";

    /** {@value #KIND} of a runtime trigger without a nominal time. */
    public static final String KIND_NOW = "now";

    /** {@value #KIND} of a runtime trigger for a requested instant. */
    public static final String KIND_AT = "at";

    /** {@value #KIND} of a shutdown's resume trigger. */
    public static final String KIND_RESUME = "resume";

    /** Trigger data: JSON object of INPUT parameter values. */
    public static final String PARAMS = "adhar.params";

    /** Trigger data of a {@value #KIND_AT} trigger: the requested instant, ISO-8601. */
    public static final String NOMINAL = "adhar.nominal";

    /** Trigger data of a {@value #KIND_RESUME} trigger: the identifying parameters, verbatim. */
    public static final String IDENTITY = "adhar.identity";

    /** Trigger data of a {@value #KIND_RESUME} trigger: the run's name. */
    public static final String RUN = "adhar.run";

    /** Trigger data of an interval trigger: the grid's anchor, ISO-8601. */
    public static final String GRID_START = "adhar.grid.start";

    /** Trigger data of an interval trigger: the grid's period, ISO-8601. */
    public static final String GRID_EVERY = "adhar.grid.every";

    /** Trigger data: the trigger's time zone. */
    public static final String ZONE = "adhar.zone";

    /** Trigger data of a configured trigger: its misfire policy. */
    public static final String MISFIRE = "adhar.misfire";

    /** Trigger data of a configured trigger: its definition, compared by the reconcile. */
    static final String DEFINITION = "adhar.definition";

    /** Provenance parameter: the application's version, when known. */
    public static final String APP_VERSION_PARAMETER = "adhar.app.version";

    /** Provenance parameter: the Quartz instance that ran it. */
    public static final String INSTANCE_PARAMETER = "adhar.scheduler.instance";

    /** The name of the trigger an {@code adhar.batch.scheduler.jobs} entry becomes. */
    public static final String SCHEDULE_TRIGGER = "schedule";

    /** Quartz's tolerance before a replica that missed its check-in is called dead. */
    static final Duration CHECKIN_TOLERANCE = Duration.ofMillis(7500);
    /** How long after a fire records itself its execution is over, and its triggers no longer BLOCKED. */
    static final Duration FIRE_SETTLE = Duration.ofSeconds(2);

    private static final DefaultJobParametersConverter PARAMETER_CONVERTER = new DefaultJobParametersConverter();

    private final Scheduler scheduler;
    private final BatchOperator operator;
    private final JobRepository repository;
    private final Map<String, Job> jobs;
    private final JobParameterSpecRegistry specs;
    private final JobParametersResolver resolver;
    private final Ownership ownership;
    private final JdbcOperations jdbc;
    private final String tablePrefix;
    private final BatchProperties properties;
    private final String application;
    private final String appVersion;
    private final CalendarRegistry calendars;
    private final Clock clock;
    private volatile SchedulerMetrics metrics = SchedulerMetrics.none();
    private volatile ScheduleReportWriter report;
    private volatile BatchRunEventPublisher events;
    private volatile ScheduledExecutorService refresher;

    private final Map<String, String> scheduleNames = new HashMap<>();
    private final Map<String, String> pendingSchedules = new LinkedHashMap<>();
    private final Map<LocalRun, Boolean> running = new ConcurrentHashMap<>();
    /** The (job, trigger) next-fire gauges last set, so a trigger that is gone clears its own. */
    private final Set<List<String>> nextFireGauges = ConcurrentHashMap.newKeySet();
    private final AtomicLong beyondCatchUp = new AtomicLong();
    private final Object lifecycleMonitor = new Object();
    private volatile boolean reconciled;
    private volatile boolean started;
    private volatile boolean stopping;

    /**
     * @param scheduler   the Quartz scheduler of Spring Boot's {@code SchedulerFactoryBean}
     * @param operator    starts, stops and recovers runs
     * @param repository  reads executions
     * @param jobs        the application's jobs by bean name
     * @param specs       their declared parameters
     * @param resolver    resolves a fire's parameters, as the Kubernetes runner does
     * @param ownership   writes the execution lease of this replica's runs
     * @param jdbc        the job store's database
     * @param tablePrefix Quartz's table prefix, {@code <schema>.QRTZ_}
     * @param properties  {@code adhar.batch.*}
     * @param application the application's name, stamped on its JobDetails (FQ4)
     * @param appVersion  the application's version for the provenance, {@code null} when unknown
     * @param calendars   the business calendars
     * @param clock       the time source of the kit's own decisions
     */
    public QuartzSchedulerEngine(Scheduler scheduler, BatchOperator operator, JobRepository repository,
                                 Map<String, Job> jobs, JobParameterSpecRegistry specs, JobParametersResolver resolver,
                                 Ownership ownership, JdbcOperations jdbc, String tablePrefix,
                                 BatchProperties properties, String application, String appVersion,
                                 CalendarRegistry calendars, Clock clock) {
        this.scheduler = scheduler;
        this.operator = operator;
        this.repository = repository;
        this.jobs = Map.copyOf(jobs);
        this.specs = specs;
        this.resolver = resolver;
        this.ownership = ownership;
        this.jdbc = jdbc;
        this.tablePrefix = tablePrefix;
        this.properties = properties;
        this.application = application;
        this.appVersion = appVersion;
        this.calendars = calendars;
        this.clock = clock;
        this.jobs.keySet().forEach(bean -> scheduleNames.put(bean, SlotIdentity.scheduleName(bean, properties.getQuartz())));
        Map<String, String> owners = new HashMap<>();
        scheduleNames.forEach((bean, name) -> {
            String other = owners.putIfAbsent(name, bean);
            if (other != null) {
                throw new IllegalStateException("Jobs [" + other + "] and [" + bean + "] have the same schedule name '"
                        + name + "': set adhar.batch.quartz.jobs.<job>.name on one of them");
            }
        });
    }

    @Override
    public String name() {
        return NAME;
    }

    /**
     * Attaches what observes the engine: called once, before it starts.
     *
     * @param metrics the scheduler's meters
     * @param report  the schedule report, {@code null} for none
     * @param events  publishes {@code Skipped} and {@code Recovered} run events, {@code null} for none
     */
    public void observe(SchedulerMetrics metrics, ScheduleReportWriter report, BatchRunEventPublisher events) {
        this.metrics = metrics != null ? metrics : SchedulerMetrics.none();
        this.report = report;
        this.events = events;
    }

    // ------------------------------------------------------------------
    // The reconcile, before the Quartz scheduler starts
    // ------------------------------------------------------------------

    /**
     * Stores a JobDetail per job and reconciles the configured triggers into {@value #CONFIG_GROUP}.
     * Runs once every singleton exists, before Spring Boot's {@code SchedulerFactoryBean} starts the
     * scheduler: a trigger's definition is current before anything fires it.
     *
     * @throws IllegalStateException naming the job or trigger that cannot be scheduled
     */
    @Override
    public void afterSingletonsInstantiated() {
        synchronized (lifecycleMonitor) {
            try {
                reconcile();
            } catch (SchedulerException ex) {
                throw new IllegalStateException("Could not reconcile the in-service schedules into the Quartz job "
                        + "store: " + ex.getMessage(), ex);
            }
            reconciled = true;
        }
    }

    private void reconcile() throws SchedulerException {
        refuseForeignJobs();
        calendars.register(scheduler);
        for (Map.Entry<String, Job> entry : new TreeMap<>(jobs).entrySet()) {
            if (entry.getValue().getJobParametersIncrementer() == null) {
                scheduler.addJob(jobDetail(entry.getKey()), true);
            }
        }
        Map<TriggerKey, Trigger> desired = new LinkedHashMap<>();
        Instant now = clock.instant();
        properties.getQuartz().getTriggers().forEach((bean, settings) -> {
            Set<String> names = new LinkedHashSet<>();
            for (TriggerSettings trigger : settings) {
                if (trigger.getName() == null || trigger.getName().isBlank()) {
                    throw new IllegalStateException("adhar.batch.quartz.triggers." + bean + ": every trigger needs a name");
                }
                if (!names.add(trigger.getName())) {
                    throw new IllegalStateException("adhar.batch.quartz.triggers." + bean + " names trigger '"
                            + trigger.getName() + "' twice");
                }
                Trigger built = configTrigger(bean, trigger, now);
                desired.put(built.getKey(), built);
            }
        });
        Map<String, String> crons = new LinkedHashMap<>(properties.getScheduler().getJobs());
        crons.putAll(pendingSchedules);
        crons.forEach((bean, cron) -> {
            Trigger built = configTrigger(bean, springCronTrigger(bean, cron), now);
            desired.put(built.getKey(), built);
        });
        int kept = 0;
        for (TriggerKey key : scheduler.getTriggerKeys(GroupMatcher.triggerGroupEquals(CONFIG_GROUP))) {
            Trigger wanted = desired.remove(key);
            Trigger stored = scheduler.getTrigger(key);
            if (wanted == null) {
                scheduler.unscheduleJob(key);
                log.info("Removed trigger {}: it is no longer configured", key);
            } else if (stored != null && definition(stored).equals(definition(wanted))
                    && stored.getJobKey().equals(wanted.getJobKey())) {
                kept++;
            } else {
                scheduler.rescheduleJob(key, wanted);
                log.info("Updated trigger {}: its definition changed", key);
            }
        }
        for (Trigger trigger : desired.values()) {
            scheduler.scheduleJob(trigger);
            log.info("Added trigger {}", trigger.getKey());
        }
        log.info("In-service schedules reconciled on Quartz scheduler '{}': {} job(s), {} trigger(s) added, {} kept",
                scheduler.getSchedulerName(), jobs.size(), desired.size(), kept);
    }

    JobDetail jobDetail(String bean) {
        return JobBuilder.newJob(BatchLaunchJob.class)
                .withIdentity(scheduleNames.get(bean), JOB_GROUP)
                .storeDurably()
                .requestRecovery()
                .usingJobData(JOB, bean)
                .usingJobData(APPLICATION, application)
                .withDescription("Spring Batch job " + bean + " of " + application)
                .build();
    }

    /**
     * FQ4 and FQ5: the scheduler name is one service's. A JobDetail in {@value #JOB_GROUP} that
     * another application stored, or that names a job this application does not define and no
     * application at all, means two services share this {@code scheduler-name} on this database and
     * would each fire the other's triggers: the start fails. One this application stored for a job
     * it no longer defines was retired by a newer version and is removed with its triggers.
     */
    private void refuseForeignJobs() throws SchedulerException {
        Set<String> defined = new TreeSet<>(scheduleNames.values());
        for (JobKey key : new TreeSet<>(scheduler.getJobKeys(GroupMatcher.jobGroupEquals(JOB_GROUP)))) {
            if (defined.contains(key.getName())) {
                JobDetail detail = scheduler.getJobDetail(key);
                String owner = detail != null ? detail.getJobDataMap().getString(APPLICATION) : null;
                if (owner != null && !owner.equals(application)) {
                    throw foreign(key, owner);
                }
                continue;
            }
            JobDetail detail = scheduler.getJobDetail(key);
            String owner = detail != null ? detail.getJobDataMap().getString(APPLICATION) : null;
            if (owner == null || !owner.equals(application)) {
                throw foreign(key, owner);
            }
            scheduler.deleteJob(key);
            log.info("Removed Quartz job {} and its triggers: application {} no longer defines its Spring Batch job",
                    key, application);
        }
    }

    private IllegalStateException foreign(JobKey key, String owner) throws SchedulerException {
        return new IllegalStateException("The Quartz scheduler '" + scheduler.getSchedulerName() + "' already holds job "
                + key + (owner != null ? " of application '" + owner + "'" : ", which this application does not define")
                + ", but this is application '" + application + "' (jobs " + new TreeSet<>(scheduleNames.values())
                + "). Two services on one adhar.batch.quartz.scheduler-name and database would each fire the other's "
                + "triggers (design 0025 FQ4): give each service its own scheduler-name.");
    }

    /**
     * Builds a configured trigger of a job, validating its definition and the identity its fires
     * will resolve to.
     */
    Trigger configTrigger(String bean, TriggerSettings settings, Instant now) {
        Job job = schedulable(bean);
        String scheduleName = scheduleNames.get(bean);
        String where = "adhar.batch.quartz.triggers." + bean + "[" + settings.getName() + "]";
        ZoneId zone = settings.getTimeZone() != null ? settings.getTimeZone() : properties.getScheduler().getTimeZone();
        Misfire misfire = settings.getMisfire() != null ? settings.getMisfire() : properties.getQuartz().getMisfire();
        Map<String, String> data = new LinkedHashMap<>();
        data.put(KIND, KIND_CONFIG);
        data.put(ZONE, zone.getId());
        data.put(MISFIRE, misfire.name().toLowerCase(Locale.ROOT));
        data.put(PARAMS, toJson(settings.getParameters()));
        ScheduleBuilder<? extends Trigger> schedule;
        Instant startAt = null;
        StringJoiner definition = new StringJoiner(";");
        definition.add("kind=" + settings.getKind()).add("zone=" + zone.getId()).add("misfire=" + misfire)
                .add("priority=" + settings.getPriority()).add("calendar=" + settings.getCalendar())
                .add("params=" + data.get(PARAMS));
        switch (settings.getKind()) {
            case CRON -> {
                if (settings.getExpression() == null || !CronExpression.isValidExpression(settings.getExpression())) {
                    throw new IllegalStateException(where + ".expression is not a valid Quartz cron expression (seconds "
                            + "first, '?' in one of the day fields): '" + settings.getExpression() + "'");
                }
                CronScheduleBuilder cron = CronScheduleBuilder.cronSchedule(settings.getExpression())
                        .inTimeZone(TimeZone.getTimeZone(zone));
                schedule = switch (misfire) {
                    case SKIP -> cron.withMisfireHandlingInstructionDoNothing();
                    case LATEST -> cron.withMisfireHandlingInstructionFireAndProceed();
                    case ALL -> cron.withMisfireHandlingInstructionIgnoreMisfires();
                };
                definition.add("expression=" + settings.getExpression());
            }
            case INTERVAL -> {
                Duration every = requireEvery(where, settings.getEvery());
                Instant start = settings.getStart() != null ? settings.getStart() : Instant.EPOCH;
                startAt = SlotResolver.firstSlotAfter(start, every, now);
                data.put(GRID_START, start.toString());
                data.put(GRID_EVERY, every.toString());
                SimpleScheduleBuilder simple = SimpleScheduleBuilder.simpleSchedule()
                        .withIntervalInMilliseconds(every.toMillis()).repeatForever();
                schedule = switch (misfire) {
                    case SKIP -> simple.withMisfireHandlingInstructionNextWithRemainingCount();
                    case LATEST -> simple.withMisfireHandlingInstructionNowWithExistingCount();
                    case ALL -> simple.withMisfireHandlingInstructionIgnoreMisfires();
                };
                definition.add("every=" + every).add("start=" + start);
            }
            case DAILY -> {
                Duration every = requireEvery(where, settings.getEvery());
                if (settings.getFrom() == null || settings.getTo() == null || !settings.getFrom().isBefore(settings.getTo())) {
                    throw new IllegalStateException(where + " needs from and to, from before to");
                }
                // DailyTimeIntervalTrigger computes its window in the JVM's default zone and has no
                // zone of its own: a trigger in another zone would fire at the wrong times of day.
                if (!zone.normalized().equals(ZoneId.systemDefault().normalized())) {
                    throw new IllegalStateException(where + ".time-zone is " + zone + ", but a daily trigger runs in "
                            + "the JVM's default zone (" + ZoneId.systemDefault() + "): set the JVM's zone (TZ) to it, "
                            + "or use a cron trigger");
                }
                Set<Integer> days = new TreeSet<>();
                (settings.getDays().isEmpty() ? List.of(DayOfWeek.values()) : settings.getDays())
                        .forEach(day -> days.add(day.getValue() % 7 + 1));
                DailyTimeIntervalScheduleBuilder daily = DailyTimeIntervalScheduleBuilder.dailyTimeIntervalSchedule()
                        .startingDailyAt(new TimeOfDay(settings.getFrom().getHour(), settings.getFrom().getMinute(),
                                settings.getFrom().getSecond()))
                        .endingDailyAt(new TimeOfDay(settings.getTo().getHour(), settings.getTo().getMinute(),
                                settings.getTo().getSecond()))
                        .withIntervalInSeconds(Math.toIntExact(every.toSeconds()))
                        .onDaysOfTheWeek(days);
                schedule = switch (misfire) {
                    case SKIP -> daily.withMisfireHandlingInstructionDoNothing();
                    case LATEST -> daily.withMisfireHandlingInstructionFireAndProceed();
                    case ALL -> daily.withMisfireHandlingInstructionIgnoreMisfires();
                };
                definition.add("every=" + every).add("from=" + settings.getFrom()).add("to=" + settings.getTo())
                        .add("days=" + days);
            }
            default -> throw new IllegalStateException(where + ".kind " + settings.getKind() + " is unknown");
        }
        if (settings.getCalendar() != null) {
            requireCalendar(where, settings.getCalendar(), zone);
        }
        data.put(DEFINITION, definition.toString());
        validateIdentity(where, job, settings.getParameters(), now, zone);
        TriggerBuilder<? extends Trigger> builder = TriggerBuilder.newTrigger()
                .withIdentity(scheduleName + "." + settings.getName(), CONFIG_GROUP)
                .forJob(scheduleName, JOB_GROUP)
                .withPriority(settings.getPriority())
                .usingJobData(new JobDataMap(data))
                .withSchedule(schedule);
        // A cron or daily trigger starts now, by the kit's clock like every other decision of the
        // reconcile (TriggerBuilder alone would read the system's): its grid has no slot before that.
        builder.startAt(Date.from(startAt != null ? startAt : now));
        if (settings.getCalendar() != null) {
            builder.modifiedByCalendar(settings.getCalendar());
        }
        return builder.build();
    }

    private void validateIdentity(String where, Job job, Map<String, String> input, Instant now, ZoneId zone) {
        try {
            SlotIdentity.resolve(resolver, spec(job), input, now, zone);
        } catch (ParameterValidationException ex) {
            throw new IllegalStateException(where + ": the job's parameters do not resolve for a slot: "
                    + ex.getMessage(), ex);
        }
    }

    /**
     * A trigger's calendar must be configured, and share the trigger's zone: a business day is a
     * date, and a date depends on the zone (design 0025 §5.20.6).
     */
    private void requireCalendar(String where, String calendar, ZoneId zone) {
        if (!calendars.contains(calendar)) {
            throw new IllegalStateException(where + ".calendar names '" + calendar + "', which is not configured "
                    + "(adhar.batch.quartz.calendars.<name>; configured: " + calendars.names() + ")");
        }
        ZoneId calendarZone = calendars.zone(calendar);
        if (!calendarZone.normalized().equals(zone.normalized())) {
            throw new IllegalStateException(where + " runs in " + zone + ", but its calendar '" + calendar + "' takes "
                    + "its dates in " + calendarZone + ": a trigger and its calendar must share one time zone");
        }
    }

    private static Duration requireEvery(String where, Duration every) {
        if (every == null || every.compareTo(Duration.ofSeconds(1)) < 0 || every.toMillis() % 1000 != 0) {
            throw new IllegalStateException(where + ".every must be whole seconds, at least 1s, was " + every);
        }
        return every;
    }

    private static String definition(Trigger trigger) {
        String definition = trigger.getJobDataMap().getString(DEFINITION);
        return definition != null ? definition : "";
    }

    /**
     * @param bean a job's bean name
     * @return the job, when it can be scheduled
     * @throws IllegalArgumentException when it does not exist or has an incrementer
     */
    Job schedulableJob(String bean) {
        try {
            return schedulable(bean);
        } catch (IllegalStateException ex) {
            throw new IllegalArgumentException(ex.getMessage(), ex);
        }
    }

    private Job schedulable(String bean) {
        Job job = jobs.get(bean);
        if (job == null) {
            throw new IllegalStateException("Job [" + bean + "] cannot be scheduled: there is no Job bean of that "
                    + "name (the jobs are " + new TreeSet<>(jobs.keySet()) + ")");
        }
        if (job.getJobParametersIncrementer() != null) {
            throw new IllegalStateException("Job [" + bean + "] has a JobParametersIncrementer, so it cannot be "
                    + "scheduled: Spring Batch would ignore each slot's identity and start a new JobInstance on "
                    + "every fire. Remove the incrementer from the job.");
        }
        return job;
    }

    // ------------------------------------------------------------------
    // The public API of BatchScheduler
    // ------------------------------------------------------------------

    @Override
    public void scheduleJob(String jobName, String cronExpression) {
        String bean = beanNameOf(jobName);
        TriggerSettings settings = springCronTrigger(bean, cronExpression);
        synchronized (lifecycleMonitor) {
            Trigger trigger;
            try {
                trigger = configTrigger(bean, settings, clock.instant());
            } catch (IllegalStateException ex) {
                throw new IllegalArgumentException(ex.getMessage(), ex);
            }
            if (!reconciled) {
                pendingSchedules.put(bean, cronExpression);
            } else {
                try {
                    if (scheduler.checkExists(trigger.getKey())) {
                        scheduler.rescheduleJob(trigger.getKey(), trigger);
                    } else {
                        scheduler.scheduleJob(trigger);
                    }
                } catch (SchedulerException ex) {
                    throw new IllegalStateException("Could not schedule job [" + jobName + "]: " + ex.getMessage(), ex);
                }
            }
        }
        triggersChanged();
        log.info("Scheduled job [{}] with cron '{}' in {} (Quartz {})", jobName, cronExpression,
                properties.getScheduler().getTimeZone(), settings.getExpression());
    }

    @Override
    public boolean cancelScheduledJob(String jobName) {
        String bean = beanNameOrNull(jobName);
        if (bean == null) {
            return false;
        }
        synchronized (lifecycleMonitor) {
            boolean pending = pendingSchedules.remove(bean) != null;
            if (!reconciled) {
                return pending;
            }
            boolean removed = false;
            try {
                for (Trigger trigger : scheduler.getTriggersOfJob(jobKey(bean))) {
                    if (CONFIG_GROUP.equals(trigger.getKey().getGroup())) {
                        removed |= scheduler.unscheduleJob(trigger.getKey());
                    }
                }
            } catch (SchedulerException ex) {
                throw new IllegalStateException("Could not cancel the schedule of job [" + jobName + "]: "
                        + ex.getMessage(), ex);
            }
            if (removed) {
                log.info("Cancelled the schedule of job [{}]", jobName);
                triggersChanged();
            }
            return removed;
        }
    }

    @Override
    public Set<String> listScheduledJobs() {
        Set<String> scheduled = new TreeSet<>(pendingSchedules.keySet());
        if (!reconciled) {
            return Collections.unmodifiableSet(scheduled);
        }
        try {
            for (TriggerKey key : scheduler.getTriggerKeys(GroupMatcher.triggerGroupEquals(CONFIG_GROUP))) {
                Trigger trigger = scheduler.getTrigger(key);
                if (trigger != null) {
                    JobDetail detail = scheduler.getJobDetail(trigger.getJobKey());
                    if (detail != null && detail.getJobDataMap().getString(JOB) != null) {
                        scheduled.add(detail.getJobDataMap().getString(JOB));
                    }
                }
            }
        } catch (SchedulerException ex) {
            throw new IllegalStateException("Could not list the schedules: " + ex.getMessage(), ex);
        }
        return Collections.unmodifiableSet(scheduled);
    }

    @Override
    public Optional<Instant> nextFireTime(String jobName) {
        String bean = beanNameOrNull(jobName);
        if (bean == null || !started) {
            return Optional.empty();
        }
        try {
            return scheduler.getTriggersOfJob(jobKey(bean)).stream()
                    .map(Trigger::getNextFireTime)
                    .filter(java.util.Objects::nonNull)
                    .map(Date::toInstant)
                    .min(Instant::compareTo);
        } catch (SchedulerException ex) {
            throw new IllegalStateException("Could not read the triggers of job [" + jobName + "]: " + ex.getMessage(),
                    ex);
        }
    }

    @Override
    public Set<String> runningJobs() {
        Set<String> names = new TreeSet<>();
        running.keySet().forEach(run -> names.add(run.bean));
        return Collections.unmodifiableSet(names);
    }

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    @Override
    public void start() {
        synchronized (lifecycleMonitor) {
            if (started) {
                return;
            }
            stopping = false;
            started = true;
            Duration every = properties.getQuartz().getCalendars().getRefreshInterval();
            if (!calendars.names().isEmpty() && every != null && !every.isZero() && !every.isNegative()) {
                ScheduledExecutorService pool = Executors.newSingleThreadScheduledExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "adhar-batch-calendar-refresh");
                    thread.setDaemon(true);
                    return thread;
                });
                pool.scheduleWithFixedDelay(this::refreshCalendars, every.toMillis(), every.toMillis(),
                        TimeUnit.MILLISECONDS);
                refresher = pool;
            }
        }
        log.info("Embedded batch scheduler started on Quartz: scheduler '{}', instance {}, {} job(s)",
                schedulerName(), instanceId(), jobs.size());
        triggersChanged();
    }

    /**
     * Re-reads the file-backed calendars (FQ7): a changed one is re-registered and the report
     * rewritten; one that cannot be read keeps its previous version, and the failure is counted.
     */
    void refreshCalendars() {
        try {
            CalendarRegistry.Refresh refresh = calendars.refresh(scheduler);
            refresh.failed().forEach(metrics::calendarFailed);
            if (!refresh.changed().isEmpty()) {
                triggersChanged();
            }
        } catch (RuntimeException ex) {
            log.warn("Could not refresh the business calendars: {}", ex.getMessage());
        }
    }

    @Override
    public void stop() {
        synchronized (lifecycleMonitor) {
            if (!started) {
                return;
            }
            started = false;
            stopping = true;
            if (refresher != null) {
                refresher.shutdownNow();
                refresher = null;
            }
        }
        try {
            scheduler.standby();
        } catch (SchedulerException ex) {
            log.warn("Could not put the Quartz scheduler in standby: {}", ex.getMessage());
        }
        running.keySet().forEach(run -> requestStop(run, "the application is shutting down"));
        Duration timeout = properties.getShutdown().getTimeout();
        Instant deadline = clock.instant().plus(timeout);
        while (!running.isEmpty() && clock.instant().isBefore(deadline)) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (!running.isEmpty()) {
            log.warn("{} scheduled run(s) did not stop within adhar.batch.shutdown.timeout ({}); another replica "
                    + "recovers them once this one stops checking in: {}", running.size(), timeout, runningJobs());
        }
        log.info("Embedded batch scheduler on Quartz stopped");
    }

    @Override
    public boolean isRunning() {
        return started;
    }

    /**
     * Stops the schedule report's writer.
     */
    @Override
    public void destroy() {
        ScheduleReportWriter writer = report;
        if (writer != null) {
            writer.close();
        }
    }

    private void requestStop(LocalRun run, String reason) {
        Long executionId = run.executionId;
        if (executionId == null) {
            return;
        }
        try {
            JobExecution execution = repository.getJobExecution(executionId);
            if (execution != null && execution.isRunning()) {
                log.info("Stopping execution {} of job [{}] ({}): {}", executionId, run.bean, run.runName, reason);
                operator.stop(execution);
            }
        } catch (JobExecutionNotRunningException ex) {
            log.debug("Execution {} had already ended", executionId);
        } catch (RuntimeException ex) {
            log.warn("Could not stop execution {} of job [{}]: {}", executionId, run.bean, ex.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // Collaborators of BatchLaunchJob
    // ------------------------------------------------------------------

    /**
     * Stores the one-shot resume trigger of a run this replica stopped while shutting down
     * (design 0025 §5.20.5 identity rule 8): its identifying parameters verbatim, keyed by its run
     * name, so it and a runtime trigger for the same identity collapse to one.
     *
     * @param run       the run
     * @param execution its STOPPED execution
     */
    void requeue(LocalRun run, JobExecution execution) {
        TriggerKey key = new TriggerKey(run.runName, RUNTIME_GROUP);
        try {
            if (scheduler.checkExists(key)) {
                log.info("Run {} already has a trigger in {}; not storing a resume trigger", run.runName, RUNTIME_GROUP);
                return;
            }
            Map<String, String> data = new LinkedHashMap<>();
            data.put(KIND, KIND_RESUME);
            data.put(IDENTITY, encodeIdentity(execution.getJobParameters()));
            data.put(RUN, run.runName);
            data.put(ZONE, run.zone.getId());
            scheduler.scheduleJob(oneShot(key, jobKey(run.bean), data, clock.instant()));
            log.info("Stored resume trigger {} for execution {} of job [{}]: another replica restarts it", key,
                    execution.getId(), run.bean);
        } catch (SchedulerException ex) {
            log.warn("Could not store the resume trigger of run {} ({}); its next fire restarts it", run.runName,
                    ex.getMessage());
        }
    }

    /**
     * @param key  the trigger's key, in {@value #RUNTIME_GROUP}
     * @param job  the JobDetail
     * @param data the trigger's data (strings only)
     * @param at   when it fires
     * @return a one-shot trigger that, misfired, still fires: it stands for an event
     */
    public static Trigger oneShot(TriggerKey key, JobKey job, Map<String, String> data, Instant at) {
        return TriggerBuilder.newTrigger()
                .withIdentity(key)
                .forJob(job)
                .usingJobData(new JobDataMap(data))
                .startAt(Date.from(at))
                .withSchedule(SimpleScheduleBuilder.simpleSchedule().withMisfireHandlingInstructionFireNow())
                .build();
    }

    /**
     * @param parameters an execution's parameters
     * @return its identifying parameters, typed, as the text a resume trigger stores
     */
    static String encodeIdentity(JobParameters parameters) {
        Map<String, JobParameter<?>> identifying = new TreeMap<>();
        parameters.getIdentifyingParameters().forEach(parameter -> identifying.put(parameter.name(), parameter));
        Properties encoded = PARAMETER_CONVERTER.getProperties(new JobParameters(new LinkedHashSet<>(identifying.values())));
        Map<String, String> sorted = new TreeMap<>();
        encoded.stringPropertyNames().forEach(name -> sorted.put(name, encoded.getProperty(name)));
        return toJson(sorted);
    }

    /**
     * @param text the text {@link #encodeIdentity} stored
     * @return the identifying parameters, as they were
     */
    static JobParameters decodeIdentity(String text) {
        Properties properties = new Properties();
        fromJson(text).forEach(properties::setProperty);
        return PARAMETER_CONVERTER.getJobParameters(properties);
    }

    /**
     * @param values string values
     * @return them as a JSON object, keys sorted
     */
    static String toJson(Map<String, String> values) {
        StringJoiner object = new StringJoiner(",", "{", "}");
        new TreeMap<>(values).forEach((name, value) -> object.add(Json.quote(name) + ":" + Json.quote(value)));
        return object.toString();
    }

    /**
     * @param text a JSON object of single values, {@code null} or blank for none
     * @return its values as strings
     */
    static Map<String, String> fromJson(String text) {
        Map<String, String> values = new LinkedHashMap<>();
        if (text == null || text.isBlank()) {
            return values;
        }
        Object parsed = Json.parse(text);
        if (!(parsed instanceof Map<?, ?> object)) {
            throw new IllegalArgumentException("not a JSON object: " + text);
        }
        object.forEach((name, value) -> {
            if (value != null) {
                values.put((String) name, value instanceof BigDecimal number ? number.toPlainString()
                        : String.valueOf(value));
            }
        });
        return values;
    }

    JobParameterSpec spec(Job job) {
        return specs != null ? specs.spec(job.getName()) : JobParameterSpec.none(job.getName());
    }

    Job job(String bean) {
        return jobs.get(bean);
    }

    String scheduleNameOf(String bean) {
        return scheduleNames.get(bean);
    }

    JobKey jobKey(String bean) {
        return new JobKey(scheduleNames.get(bean), JOB_GROUP);
    }

    Scheduler scheduler() {
        return scheduler;
    }

    BatchOperator operator() {
        return operator;
    }

    JobRepository repository() {
        return repository;
    }

    JobParametersResolver resolver() {
        return resolver;
    }

    Ownership ownership() {
        return ownership;
    }

    BatchProperties properties() {
        return properties;
    }

    String appVersion() {
        return appVersion;
    }

    Clock clock() {
        return clock;
    }

    boolean stopping() {
        return stopping;
    }

    void started(LocalRun run) {
        running.put(run, Boolean.TRUE);
    }

    void ended(LocalRun run) {
        running.remove(run);
    }

    long beyondCatchUp() {
        return beyondCatchUp.get();
    }

    void countBeyondCatchUp() {
        beyondCatchUp.incrementAndGet();
    }

    Map<String, Job> jobs() {
        return jobs;
    }

    BatchRunEventPublisher events() {
        return events;
    }

    /**
     * Records one fire: its meter, its trigger's next fire, and a report — twice.
     *
     * <p>A fire records itself from inside its own execution, while Quartz still holds a
     * non-concurrent job's triggers {@code BLOCKED}. A report written only then said {@code BLOCKED}
     * until the next fire, which wrote it again (an {@code inServiceBatch} service, 2026-12-15:
     * every trigger read {@code BLOCKED} all day). So a fire also asks for a write once it has
     * finished ({@link #FIRE_SETTLE}, then at most the report's min-interval later).
     *
     * @param bean    the job
     * @param trigger the trigger tag ({@link #triggerTag})
     * @param outcome what the fire did
     */
    void fired(String bean, String trigger, SlotOutcome outcome) {
        try {
            metrics.fired(scheduleNameOf(bean), trigger, outcome);
        } catch (RuntimeException ex) {
            log.debug("Could not record the fire of {}: {}", trigger, ex.getMessage());
        }
        triggersChanged();
        ScheduleReportWriter writer = report;
        if (writer != null && reconciled) {
            writer.requestAfter(FIRE_SETTLE);
        }
    }

    /**
     * @param key a trigger's key
     * @return its {@code trigger} tag: a configured trigger's name within its job, or a runtime
     *         trigger's kind ({@code now}, {@code at}, {@code resume}); never a run name
     */
    static String triggerTag(TriggerKey key, String kind) {
        if (CONFIG_GROUP.equals(key.getGroup())) {
            int dot = key.getName().indexOf('.');
            return dot >= 0 ? key.getName().substring(dot + 1) : key.getName();
        }
        return kind != null ? kind : "runtime";
    }

    /**
     * After a fire or a trigger change: the next-fire gauges, the instances gauge and a report.
     * A trigger that is gone (cancelled here or on another replica) clears its gauge: one left at
     * its last value would read as a stalled schedule ten minutes later. Advisory: nothing here
     * fails a fire.
     */
    void triggersChanged() {
        if (!reconciled) {
            return;
        }
        try {
            Set<List<String>> seen = new HashSet<>();
            for (Map.Entry<String, Job> entry : jobs.entrySet()) {
                if (entry.getValue().getJobParametersIncrementer() != null) {
                    continue;
                }
                for (Trigger trigger : scheduler.getTriggersOfJob(jobKey(entry.getKey()))) {
                    if (CONFIG_GROUP.equals(trigger.getKey().getGroup())) {
                        List<String> gauge = List.of(scheduleNameOf(entry.getKey()), triggerTag(trigger.getKey(), null));
                        Instant next = trigger.getNextFireTime() != null ? trigger.getNextFireTime().toInstant() : null;
                        metrics.nextFire(gauge.get(0), gauge.get(1), next);
                        if (next != null) {
                            seen.add(gauge);
                        }
                    }
                }
            }
            for (List<String> gone : new ArrayList<>(nextFireGauges)) {
                if (!seen.contains(gone)) {
                    metrics.nextFire(gone.get(0), gone.get(1), null);
                }
            }
            nextFireGauges.retainAll(seen);
            nextFireGauges.addAll(seen);
            Instant now = clock.instant();
            long alive = checkIns().values().stream().filter(checkin -> fresh(checkin, now)).count();
            metrics.instances((int) alive);
        } catch (SchedulerException | RuntimeException ex) {
            log.debug("Could not update the scheduler gauges: {}", ex.getMessage());
        }
        ScheduleReportWriter writer = report;
        if (writer != null) {
            writer.request();
        }
    }

    /**
     * @return the schedule report of this scheduler, now
     */
    ScheduleReportWriter.Report buildReport() {
        try {
            return QuartzScheduleReport.build(this);
        } catch (SchedulerException ex) {
            throw new IllegalStateException("Could not read the Quartz store: " + ex.getMessage(), ex);
        }
    }

    /**
     * @return the replicas' last check-ins in {@code QRTZ_SCHEDULER_STATE}, by instance id
     */
    Map<String, Instant> checkIns() {
        Map<String, Instant> checkIns = new TreeMap<>();
        try {
            jdbc.query("SELECT INSTANCE_NAME, LAST_CHECKIN_TIME FROM " + tablePrefix + "SCHEDULER_STATE WHERE "
                    + "SCHED_NAME = ?", rs -> {
                checkIns.put(rs.getString(1), Instant.ofEpochMilli(rs.getLong(2)));
            }, schedulerName());
        } catch (DataAccessException ex) {
            log.debug("Could not read the check-ins: {}", ex.getMessage());
        }
        return checkIns;
    }

    private boolean fresh(Instant checkin, Instant now) {
        Duration interval = properties.getQuartz().getClusterCheckinInterval();
        return !checkin.plus(interval.multipliedBy(2)).plus(CHECKIN_TOLERANCE).isBefore(now);
    }

    String instanceId() {
        try {
            return scheduler.getSchedulerInstanceId();
        } catch (SchedulerException ex) {
            throw new IllegalStateException("Could not read the Quartz instance id: " + ex.getMessage(), ex);
        }
    }

    String schedulerName() {
        try {
            return scheduler.getSchedulerName();
        } catch (SchedulerException ex) {
            throw new IllegalStateException("Could not read the Quartz scheduler name: " + ex.getMessage(), ex);
        }
    }

    /**
     * The owner check (design 0025 §5.20.5): a Quartz run's liveness is its instance's check-in in
     * {@code QRTZ_SCHEDULER_STATE}, which Quartz already maintains and which is the signal that makes
     * Quartz re-fire a dead instance's work. A check-in is fresh within one check-in interval plus
     * Quartz's own tolerance, plus one more interval of margin for clock skew between replicas:
     * skew below the margin leaves a live owner's run alone ({@code skipped(duplicate)}).
     *
     * @param instance a Quartz instance id
     * @return whether it checked in recently enough to be running
     */
    boolean instanceAlive(String instance) {
        List<long[]> rows;
        try {
            rows = jdbc.query("SELECT LAST_CHECKIN_TIME, CHECKIN_INTERVAL FROM " + tablePrefix
                            + "SCHEDULER_STATE WHERE SCHED_NAME = ? AND INSTANCE_NAME = ?",
                    (rs, row) -> new long[]{rs.getLong(1), rs.getLong(2)}, schedulerName(), instance);
        } catch (DataAccessException ex) {
            log.warn("Could not read the check-in of instance {}; treating it as alive: {}", instance, ex.getMessage());
            return true;
        }
        if (rows.isEmpty()) {
            return false;
        }
        long lastCheckin = rows.get(0)[0];
        long interval = rows.get(0)[1];
        long freshUntil = lastCheckin + 2 * interval + CHECKIN_TOLERANCE.toMillis();
        return clock.millis() <= freshUntil;
    }

    String beanNameOf(String jobName) {
        String bean = beanNameOrNull(jobName);
        if (bean == null) {
            throw new IllegalArgumentException("No job named [" + jobName + "] (the jobs are "
                    + new TreeSet<>(jobs.keySet()) + ")");
        }
        return bean;
    }

    private String beanNameOrNull(String jobName) {
        if (jobs.containsKey(jobName)) {
            return jobName;
        }
        return jobs.entrySet().stream().filter(entry -> jobName.equals(entry.getValue().getName()))
                .map(Map.Entry::getKey).findFirst().orElse(null);
    }

    // ------------------------------------------------------------------
    // Names and the Spring cron of adhar.batch.scheduler.jobs
    // ------------------------------------------------------------------

    private TriggerSettings springCronTrigger(String bean, String springCron) {
        ZoneId serviceZone = properties.getScheduler().getTimeZone();
        SpringCron.Conversion conversion = SpringCron.convert(springCron, serviceZone);
        if (!conversion.clockChanges().isEmpty()) {
            warnClockChanges(bean, springCron, serviceZone, conversion.clockChanges());
        }
        TriggerSettings settings = new TriggerSettings();
        settings.setName(SCHEDULE_TRIGGER);
        settings.setKind(TriggerSettings.Kind.CRON);
        settings.setExpression(conversion.quartz());
        return settings;
    }

    /**
     * R12 (design 0025 §5.20.6, decided 2026-11-22): a Spring cron whose fire times differ from its
     * Quartz conversion only at a clock change starts, with ONE warning naming every agreement zone
     * where it moves and one {@value SchedulerMetrics#CRON_DST_DIFFERENCES} count per zone. It is not a
     * wrong conversion: in a repeated hour Spring fires at the earlier offset (and again at the later
     * one), Quartz once at the later, so a service that switches engine sees that fire move.
     */
    private void warnClockChanges(String bean, String springCron, ZoneId serviceZone,
                                  List<SpringCron.ClockChange> changes) {
        String job = scheduleNames.getOrDefault(bean, bean);
        StringJoiner where = new StringJoiner("; ");
        boolean serviceZoneMoves = false;
        for (SpringCron.ClockChange change : changes) {
            where.add("in " + change.zone() + " on " + change.date() + " Spring fires at "
                    + SpringCron.local(change.spring(), change.zone()) + ", Quartz at "
                    + SpringCron.local(change.quartz(), change.zone()));
            serviceZoneMoves |= change.zone().getRules().equals(serviceZone.getRules());
            metrics.cronDstDifference(job);
        }
        String service;
        if (serviceZone.getRules().nextTransition(clock.instant()) == null) {
            service = "This service schedules in " + serviceZone + ", which has no clock changes, so its own fires are "
                    + "unaffected: only an engine switch in a daylight-saving zone would see that hour move.";
        } else if (serviceZoneMoves) {
            service = "This service schedules in " + serviceZone + ": the quartz engine fires it at Quartz's time "
                    + "there, and switching adhar.batch.scheduler.engine to simple moves that fire to Spring's.";
        } else {
            service = "This service schedules in " + serviceZone + ", where the two agree, so its own fires are "
                    + "unaffected: only an engine switch in one of the zones above would see that hour move.";
        }
        log.warn("Cron expression '{}' of job [{}] (adhar.batch.scheduler.jobs) fires at a local time a daylight-saving "
                        + "change repeats or skips, where Spring's and Quartz's fire times differ: {}. {} To make it "
                        + "unambiguous, move it out of the local hours those changes repeat or skip (01:00-02:59 in New "
                        + "York, London and Sydney), or write it as an adhar.batch.quartz.triggers cron "
                        + "trigger in Quartz syntax, whose fire times are Quartz's own.",
                springCron, bean, where, service);
    }

    /**
     * Converts a Spring cron expression (six fields, the schedules of
     * {@code adhar.batch.scheduler.jobs}) to Quartz syntax (design 0025 §5.20.6): macros expanded,
     * {@code ?} in the day field that is {@code *}, numeric days of the week renumbered (Spring 0 or
     * 7 = Sunday, 1 = Monday; Quartz 1 = Sunday). The converted days of the week are compared with
     * Spring's, and spelled out where renumbering alone would change them: a wrong day still parses.
     */
    static final class SpringCron {

        /** How many fire times the agreement check compares per zone. */
        static final int AGREEMENT_SLOTS = 400;

        /** Where the agreement check starts. */
        static final Instant AGREEMENT_FROM = Instant.parse("2026-01-01T00:00:00Z");

        /** UTC, and three zones with daylight saving on both hemispheres. */
        static final List<ZoneId> AGREEMENT_ZONES = List.of(ZoneOffset.UTC, ZoneId.of("America/New_York"),
                ZoneId.of("Europe/London"), ZoneId.of("Australia/Sydney"));

        /** How far from a transition its search looks: more than any clock change has ever moved. */
        private static final Duration TRANSITION_SEARCH = Duration.ofHours(3);

        private static final Map<String, String> MACROS = Map.of(
                "@yearly", "0 0 0 1 1 *", "@annually", "0 0 0 1 1 *", "@monthly", "0 0 0 1 * *",
                "@weekly", "0 0 0 * * 0", "@daily", "0 0 0 * * *", "@midnight", "0 0 0 * * *",
                "@hourly", "0 0 * * * *");

        private SpringCron() {
        }

        /**
         * An expression converted to Quartz syntax.
         *
         * @param quartz       the Quartz expression
         * @param clockChanges the agreement zones where its fire times differ from Spring's only at a
         *                     clock change, the first such difference of each; empty for none
         */
        record Conversion(String quartz, List<ClockChange> clockChanges) {
        }

        /**
         * The first slot of one zone at which Spring and Quartz fire at different instants only because
         * a clock change repeats or skips that local time.
         *
         * @param zone   the zone
         * @param slot   the slot of the agreement check
         * @param spring Spring's fire time
         * @param quartz Quartz's fire time
         */
        record ClockChange(ZoneId zone, int slot, Instant spring, Instant quartz) {

            /** @return the local date of Spring's fire, the date the clock change moves */
            LocalDate date() {
                return spring.atZone(zone).toLocalDate();
            }
        }

        /**
         * @param spring a Spring cron expression
         * @return its Quartz conversion
         * @throws IllegalArgumentException when it cannot be converted, or the conversion disagrees
         *                                  with Spring other than at a clock change
         */
        static String toQuartz(String spring) {
            return convert(spring, null).quartz();
        }

        /**
         * @param spring      a Spring cron expression
         * @param serviceZone the service's {@code adhar.batch.scheduler.time-zone}, checked with the
         *                    agreement zones; {@code null} for the agreement zones alone
         * @return its Quartz conversion and where its fire times move at a clock change
         * @throws IllegalArgumentException when it cannot be converted, or the conversion disagrees
         *                                  with Spring other than at a clock change
         */
        static Conversion convert(String spring, ZoneId serviceZone) {
            if (spring == null || spring.isBlank()) {
                throw new IllegalArgumentException("A cron expression is required");
            }
            String expanded = MACROS.getOrDefault(spring.strip().toLowerCase(Locale.ROOT), spring.strip());
            try {
                org.springframework.scheduling.support.CronExpression.parse(expanded);
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Invalid cron expression '" + spring + "': " + ex.getMessage()
                        + " (six fields, seconds first)", ex);
            }
            String[] fields = expanded.split("\\s+");
            String dayOfMonth = fields[3];
            String dayOfWeek = daysOfWeek(fields[5]);
            if (isAny(dayOfWeek)) {
                dayOfWeek = "?";
                dayOfMonth = isAny(dayOfMonth) ? "*" : dayOfMonth;
            } else if (isAny(dayOfMonth)) {
                dayOfMonth = "?";
            } else {
                throw new IllegalArgumentException("Cron expression '" + spring + "' restricts both the day of the month "
                        + "and the day of the week, which Quartz cannot express: write it as an "
                        + "adhar.batch.quartz.triggers cron trigger in Quartz syntax");
            }
            String quartz = String.join(" ", fields[0], fields[1], fields[2], dayOfMonth, fields[4], dayOfWeek);
            if (!CronExpression.isValidExpression(quartz)) {
                throw new IllegalArgumentException("Cron expression '" + spring + "' converts to '" + quartz
                        + "', which Quartz does not accept: write it as an adhar.batch.quartz.triggers cron trigger");
            }
            return new Conversion(quartz, verify(spring, expanded, quartz, AGREEMENT_FROM, zones(serviceZone)));
        }

        /**
         * @return the agreement zones, and the service's own zone when none of them has its rules
         */
        static List<ZoneId> zones(ZoneId serviceZone) {
            if (serviceZone == null || AGREEMENT_ZONES.stream()
                    .anyMatch(zone -> zone.getRules().equals(serviceZone.getRules()))) {
                return AGREEMENT_ZONES;
            }
            List<ZoneId> zones = new ArrayList<>(AGREEMENT_ZONES);
            zones.add(serviceZone);
            return List.copyOf(zones);
        }

        /**
         * The agreement check in the agreement zones, from {@link #AGREEMENT_FROM}.
         *
         * @see #verify(String, String, String, Instant, List)
         */
        static List<ClockChange> verify(String spring, String expanded, String quartz) {
            return verify(spring, expanded, quartz, AGREEMENT_FROM, AGREEMENT_ZONES);
        }

        /**
         * The agreement check (design 0025 §5.20.6, R12): both parsers' next {@value #AGREEMENT_SLOTS}
         * fire times from {@code from}, in each zone, are compared slot by slot. A wrong conversion
         * still parses; this is what catches it, and any such difference fails.
         *
         * <p>One kind of difference does not (decided 2026-11-22, replacing "fail"): one caused only by
         * a clock change, where the zone changes offset between the last agreeing fire and the two
         * that differ, and the parsers agree at both of its offsets (see {@link #atClockChange}).
         * Mostly a repeated local time: Spring takes its earlier offset and fires again at the later
         * one, Quartz fires once at the later; that is the two parsers' reading of an ambiguous time,
         * not a wrong conversion, and it moves a fire only for a service that switches engine. It is returned, one per zone (the first), and the iterators are
         * resynchronised past the later of the two instants: a doubled or skipped fire would otherwise
         * leave one parser a slot behind for the rest of the check, and every later slot would read as
         * a disagreement that is not one.</p>
         *
         * @return the zones where the fire times differ only at a clock change, the first slot of each
         * @throws IllegalArgumentException naming the first slot where they differ otherwise
         */
        static List<ClockChange> verify(String spring, String expanded, String quartz, Instant from,
                                        List<ZoneId> zones) {
            var springCron = org.springframework.scheduling.support.CronExpression.parse(expanded);
            List<ClockChange> clockChanges = new ArrayList<>();
            for (ZoneId zone : zones) {
                CronExpression quartzCron;
                try {
                    quartzCron = new CronExpression(quartz);
                } catch (ParseException ex) {
                    throw new IllegalArgumentException("Cron expression '" + spring + "' converts to '" + quartz
                            + "', which Quartz does not accept: " + ex.getMessage(), ex);
                }
                quartzCron.setTimeZone(TimeZone.getTimeZone(zone));
                ZonedDateTime springAfter = from.atZone(zone);
                Date quartzAfter = Date.from(from);
                ClockChange first = null;
                for (int slot = 1; slot <= AGREEMENT_SLOTS; slot++) {
                    ZonedDateTime springNext = springCron.next(springAfter);
                    Date quartzNext = quartzCron.getNextValidTimeAfter(quartzAfter);
                    Instant expected = springNext == null ? null : springNext.toInstant();
                    Instant actual = quartzNext == null ? null : quartzNext.toInstant();
                    if (actual == null && expected != null && springNext.getYear() >= CronExpression.MAX_YEAR) {
                        // Quartz computes no fire time beyond MAX_YEAR (a hundred years on); a yearly
                        // expression's slots reach it. That is Quartz's horizon, not a disagreement.
                        break;
                    }
                    if (!java.util.Objects.equals(expected, actual)) {
                        if (!atClockChange(springCron, quartz, springAfter.toInstant(), expected, actual, zone)) {
                            throw new IllegalArgumentException("Cron expression '" + spring + "' converts to Quartz '"
                                    + quartz + "', but the two disagree at slot " + slot + " after " + from
                                    + " in " + zone + ": Spring fires at " + local(expected, zone) + ", Quartz at "
                                    + local(actual, zone) + ". Write it as an adhar.batch.quartz.triggers cron "
                                    + "trigger in Quartz syntax, whose fire times are Quartz's own");
                        }
                        if (first == null) {
                            first = new ClockChange(zone, slot, expected, actual);
                        }
                        Instant later = expected.isAfter(actual) ? expected : actual;
                        springAfter = later.atZone(zone);
                        quartzAfter = Date.from(later);
                        continue;
                    }
                    if (springNext == null) {
                        break;
                    }
                    springAfter = springNext;
                    quartzAfter = quartzNext;
                }
                if (first != null) {
                    clockChanges.add(first);
                }
            }
            return List.copyOf(clockChanges);
        }

        /**
         * Whether two different next fire times, both computed from {@code after}, differ only
         * because the zone's clock changes between {@code after} and the later of them: the zone has
         * a transition there, and in a zone without clock changes at either of its offsets the two
         * parsers' next fire from {@code after} is the same instant. A wrong conversion fires
         * elsewhere in a fixed offset too, so it is never one, however close to a change it lands.
         *
         * <p>Two fire times a transition's shift apart are the common case (a repeated hour, Spring at
         * the earlier offset, Quartz at the later), but not the only one: around a change at 23:00 or
         * of 30 minutes or two hours (America/Nuuk, Australia/Lord_Howe, Antarctica/Troll) one parser
         * drops a fire the other keeps and lands a day later, which a distance bound would fail.</p>
         *
         * @param springCron the Spring expression
         * @param quartz     its Quartz conversion
         * @param after      the instant both next fire times were computed from
         * @param expected   Spring's next fire time
         * @param actual     Quartz's next fire time
         * @param zone       the zone they were computed in
         */
        static boolean atClockChange(org.springframework.scheduling.support.CronExpression springCron, String quartz,
                                     Instant after, Instant expected, Instant actual, ZoneId zone) {
            if (expected == null || actual == null) {
                return false;
            }
            Instant late = expected.isBefore(actual) ? actual : expected;
            boolean changes = false;
            ZoneOffsetTransition transition = zone.getRules().nextTransition(after.minus(TRANSITION_SEARCH));
            while (transition != null && !transition.getInstant().isAfter(late.plus(TRANSITION_SEARCH))) {
                for (ZoneOffset offset : List.of(transition.getOffsetBefore(), transition.getOffsetAfter())) {
                    if (!java.util.Objects.equals(springNext(springCron, after, offset), quartzNext(quartz, after, offset))) {
                        return false;
                    }
                }
                changes = true;
                transition = zone.getRules().nextTransition(transition.getInstant());
            }
            return changes;
        }

        private static Instant springNext(org.springframework.scheduling.support.CronExpression springCron,
                                          Instant after, ZoneOffset offset) {
            ZonedDateTime next = springCron.next(after.atZone(offset));
            return next == null ? null : next.toInstant();
        }

        private static Instant quartzNext(String quartz, Instant after, ZoneOffset offset) {
            try {
                CronExpression cron = new CronExpression(quartz);
                cron.setTimeZone(TimeZone.getTimeZone(offset));
                Date next = cron.getNextValidTimeAfter(Date.from(after));
                return next == null ? null : next.toInstant();
            } catch (ParseException ex) {
                return null;
            }
        }

        static String local(Instant instant, ZoneId zone) {
            return instant == null ? "never" : instant.atZone(zone).toOffsetDateTime().toString();
        }

        private static boolean isAny(String field) {
            return "*".equals(field) || "?".equals(field);
        }

        /**
         * The Quartz days of the week of a Spring field. Renumbering carries a day, a list, a range
         * and the month-relative forms ({@code 5L}, {@code 1#2}); it does not carry the forms whose
         * meaning rests on Spring's week running Monday to Sunday ({@code *}{@code /2}, {@code 1/2},
         * {@code 0-7}) nor a step after a named range, which Quartz reads differently. Those become
         * the list of days Spring fires on.
         */
        private static String daysOfWeek(String spring) {
            String renumbered = renumberDaysOfWeek(spring);
            if (isAny(spring) || spring.contains("L") || spring.contains("#")) {
                return renumbered;
            }
            Set<DayOfWeek> days = springDays(spring);
            if (days.equals(quartzDays(renumbered))) {
                return renumbered;
            }
            StringJoiner list = new StringJoiner(",");
            days.forEach(day -> list.add(day.name().substring(0, 3)));
            return list.toString();
        }

        private static Set<DayOfWeek> springDays(String field) {
            var cron = org.springframework.scheduling.support.CronExpression.parse("0 0 0 * * " + field);
            Set<DayOfWeek> days = new TreeSet<>();
            for (DayOfWeek day : DayOfWeek.values()) {
                ZonedDateTime midnight = midnightOf(day);
                if (midnight.equals(cron.next(midnight.minusSeconds(1)))) {
                    days.add(day);
                }
            }
            return days;
        }

        private static Set<DayOfWeek> quartzDays(String field) {
            Set<DayOfWeek> days = new TreeSet<>();
            try {
                CronExpression cron = new CronExpression("0 0 0 ? * " + field);
                cron.setTimeZone(TimeZone.getTimeZone(ZoneOffset.UTC));
                for (DayOfWeek day : DayOfWeek.values()) {
                    if (cron.isSatisfiedBy(Date.from(midnightOf(day).toInstant()))) {
                        days.add(day);
                    }
                }
            } catch (ParseException ex) {
                return Set.of();
            }
            return days;
        }

        /** Midnight UTC of that day in one fixed week (2024-01-01 is a Monday). */
        private static ZonedDateTime midnightOf(DayOfWeek day) {
            return LocalDate.of(2024, 1, 1).plusDays(day.getValue() - 1L).atStartOfDay(ZoneOffset.UTC);
        }

        private static String renumberDaysOfWeek(String field) {
            StringBuilder out = new StringBuilder();
            // A day number may carry Spring's 'L' (5L, the last Friday of the month): it is renumbered
            // too, or Quartz reads it as the last Thursday.
            java.util.regex.Matcher numbers = Pattern.compile("(?<![/#])\\b([0-7])(?=L?\\b)").matcher(field);
            while (numbers.find()) {
                int spring = Integer.parseInt(numbers.group(1));
                numbers.appendReplacement(out, Integer.toString(spring % 7 + 1));
            }
            numbers.appendTail(out);
            return out.toString();
        }
    }

    // ------------------------------------------------------------------
    // This replica's runs
    // ------------------------------------------------------------------

    /**
     * One run this replica is executing.
     */
    static final class LocalRun {

        final String bean;
        final String jobName;
        final String runName;
        final ZoneId zone;
        volatile Long executionId;
        /** Whether this replica's lease of the execution was written. */
        volatile boolean leased;

        LocalRun(String bean, String jobName, String runName, ZoneId zone) {
            this.bean = bean;
            this.jobName = jobName;
            this.runName = runName;
            this.zone = zone;
        }
    }

    /**
     * Writes the execution lease of the runs this replica's fires start, with
     * {@code OWNER_POD} = the Quartz instance id (design 0025 §5.20.5, the owner check), as the
     * Kubernetes runner writes its own. A bean of its own, not the engine: the kit's job listener
     * collects the run observers early, before the Quartz scheduler exists.
     */
    public static final class Ownership implements BatchRunObserver {

        private final ExecutionLease lease;
        private final ThreadLocal<Claim> claims = new ThreadLocal<>();

        /**
         * @param lease the execution leases, on the JobRepository's database
         */
        public Ownership(ExecutionLease lease) {
            this.lease = lease;
        }

        void begin(LocalRun run, ExecutionLease.Owner owner) {
            claims.set(new Claim(run, owner));
        }

        void end() {
            claims.remove();
        }

        /**
         * Claims an execution the launching thread got back without the job listener having seen it
         * start (a job run on an asynchronous task executor).
         */
        void claim(JobExecution execution) {
            Claim claim = claims.get();
            if (claim != null && claim.run.executionId == null) {
                acquire(claim, execution);
            }
        }

        /**
         * @param executionId an execution
         * @return the Quartz instance its lease names, {@code null} when it has none
         */
        String owner(long executionId) {
            try {
                return lease.find(executionId).map(found -> found.owner().pod()).orElse(null);
            } catch (RuntimeException ex) {
                log.warn("Could not read the lease of execution {}: {}", executionId, ex.getMessage());
                return null;
            }
        }

        /**
         * @param executionId an execution this replica leased
         * @param instance    this replica's Quartz instance id
         * @return whether the lease was read and is gone or names another instance: another replica
         *         recovered the execution. {@code false} when the lease could not be read.
         */
        boolean taken(long executionId, String instance) {
            try {
                return lease.find(executionId).map(found -> !instance.equals(found.owner().pod())).orElse(true);
            } catch (RuntimeException ex) {
                log.warn("Could not read the lease of execution {}: {}", executionId, ex.getMessage());
                return false;
            }
        }

        void release(long executionId) {
            try {
                lease.release(executionId);
            } catch (RuntimeException ex) {
                log.warn("Could not release the lease of execution {}: {}", executionId, ex.getMessage());
            }
        }

        @Override
        public void jobStarted(JobExecution execution) {
            Claim claim = claims.get();
            if (claim != null && claim.run.executionId == null
                    && claim.run.jobName.equals(execution.getJobInstance().getJobName())) {
                acquire(claim, execution);
            }
        }

        private void acquire(Claim claim, JobExecution execution) {
            claim.run.executionId = execution.getId();
            try {
                lease.acquire(execution.getId(), claim.owner);
                claim.run.leased = true;
            } catch (RuntimeException ex) {
                log.warn("Could not write the lease of execution {}: {}", execution.getId(), ex.getMessage());
            }
        }

        private record Claim(LocalRun run, ExecutionLease.Owner owner) {
        }
    }
}
