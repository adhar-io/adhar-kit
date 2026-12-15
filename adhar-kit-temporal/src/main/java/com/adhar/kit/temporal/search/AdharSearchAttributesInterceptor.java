package com.adhar.kit.temporal.search;

import io.temporal.client.WorkflowOptions;
import io.temporal.common.SearchAttributeKey;
import io.temporal.common.SearchAttributes;
import io.temporal.common.interceptors.WorkflowClientCallsInterceptor;
import io.temporal.common.interceptors.WorkflowClientCallsInterceptorBase;
import io.temporal.common.interceptors.WorkflowClientInterceptorBase;

/**
 * Stamps {@code AdharApplication} and {@code AdharEnvironment} on every workflow this service starts
 * (start, signal-with-start, update-with-start; design 0029 §4.7), so the Console, the CLI and the
 * project dashboards can find a run by the application and environment that started it. A value the
 * caller set itself is kept. Both keys are registered by the namespace's TemporalNamespace composition.
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public class AdharSearchAttributesInterceptor extends WorkflowClientInterceptorBase {

    /** The application the run belongs to. */
    public static final SearchAttributeKey<String> APPLICATION = SearchAttributeKey.forKeyword("AdharApplication");

    /** The environment the run belongs to. */
    public static final SearchAttributeKey<String> ENVIRONMENT = SearchAttributeKey.forKeyword("AdharEnvironment");

    private final String application;
    private final String environment;

    /**
     * @param application AdharApplication
     * @param environment AdharEnvironment
     */
    public AdharSearchAttributesInterceptor(String application, String environment) {
        this.application = application;
        this.environment = environment;
    }

    @Override
    public WorkflowClientCallsInterceptor workflowClientCallsInterceptor(WorkflowClientCallsInterceptor next) {
        return new WorkflowClientCallsInterceptorBase(next) {
            @Override
            public WorkflowStartOutput start(WorkflowStartInput input) {
                return super.start(stamp(input));
            }

            @Override
            public WorkflowSignalWithStartOutput signalWithStart(WorkflowSignalWithStartInput input) {
                return super.signalWithStart(new WorkflowSignalWithStartInput(stamp(input.getWorkflowStartInput()),
                        input.getSignalName(), input.getSignalArguments()));
            }

            @Override
            public <R> WorkflowUpdateWithStartOutput<R> updateWithStart(WorkflowUpdateWithStartInput<R> input) {
                return super.updateWithStart(new WorkflowUpdateWithStartInput<>(stamp(input.getWorkflowStartInput()),
                        input.getStartUpdateInput()));
            }
        };
    }

    /**
     * @param input a start
     * @return the same start with the two attributes added where the caller left them unset
     */
    public WorkflowClientCallsInterceptor.WorkflowStartInput stamp(WorkflowClientCallsInterceptor.WorkflowStartInput input) {
        WorkflowOptions options = input.getOptions();
        SearchAttributes current = options.getTypedSearchAttributes();
        SearchAttributes.Builder attributes = current == null ? SearchAttributes.newBuilder() : SearchAttributes.newBuilder(current);
        boolean changed = false;
        if (has(application) && (current == null || !current.containsKey(APPLICATION))) {
            attributes.set(APPLICATION, application);
            changed = true;
        }
        if (has(environment) && (current == null || !current.containsKey(ENVIRONMENT))) {
            attributes.set(ENVIRONMENT, environment);
            changed = true;
        }
        if (!changed) {
            return input;
        }
        WorkflowOptions stamped = WorkflowOptions.newBuilder(options).setTypedSearchAttributes(attributes.build()).build();
        return new WorkflowClientCallsInterceptor.WorkflowStartInput(input.getWorkflowId(), input.getWorkflowType(), input.getHeader(),
                input.getArguments(), stamped);
    }

    private static boolean has(String s) {
        return s != null && !s.isBlank();
    }
}
