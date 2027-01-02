package org.artifactory.schedule.dapr;

import org.artifactory.api.common.BasicStatusHolder;
import org.artifactory.api.context.ContextHelper;
import org.artifactory.dapr.HttpDaprClient;
import org.artifactory.dapr.app.DaprAppChannel;
import org.artifactory.dapr.workflow.CheckpointedWorkflows;
import org.artifactory.schedule.QuartzCommand;
import org.artifactory.schedule.Task;
import org.artifactory.schedule.TaskService;
import org.artifactory.schedule.TaskUtils;
import org.artifactory.spring.ConditionalOnExpression;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Wires {@link DaprScheduledWorkflows} when {@code artifactory.scheduler.transport=dapr}; without it (the default,
 * {@code quartz}) nothing Dapr-related is created and every task stays on Quartz.
 * <p>
 * Needs the Dapr scheduler service next to daprd (self-hosted: the {@code scheduler} binary and daprd's
 * {@code --scheduler-host-address}; Kubernetes: the control plane's {@code dapr-scheduler-server}) and daprd's
 * {@code --app-port} set to the channel port. Properties:
 * <ul>
 *     <li>{@code artifactory.scheduler.dapr.appPort} (default 3001): the application channel daprd calls back on,
 *     bound to {@code artifactory.scheduler.dapr.appAddress} (default 127.0.0.1);</li>
 *     <li>{@code artifactory.scheduler.dapr.statestore} (default {@code statestore}): where workflow checkpoints
 *     live;</li>
 *     <li>{@code artifactory.scheduler.dapr.leaseSeconds} (default 300): how long a run's claim holds without
 *     renewal, so how soon another process resumes a run whose owner died;</li>
 *     <li>{@code artifactory.scheduler.dapr.endpoint}, {@code artifactory.scheduler.dapr.timeoutSeconds} (default 10):
 *     the sidecar, as for the other Dapr seams.</li>
 * </ul>
 */
@Configuration
@ConditionalOnExpression(DaprSchedulingConfiguration.ENABLED_EXPRESSION)
public class DaprSchedulingConfiguration {

    static final String ENABLED_EXPRESSION = "'${artifactory.scheduler.transport:quartz}' == 'dapr'";

    @Bean(destroyMethod = "close")
    public DaprScheduledWorkflows daprScheduledWorkflows(
            @Value("${artifactory.scheduler.dapr.endpoint:}") String endpoint,
            @Value("${artifactory.scheduler.dapr.timeoutSeconds:10}") long timeoutSeconds,
            @Value("${artifactory.scheduler.dapr.appAddress:127.0.0.1}") String appAddress,
            @Value("${artifactory.scheduler.dapr.appPort:3001}") int appPort,
            @Value("${artifactory.scheduler.dapr.statestore:statestore}") String store,
            @Value("${artifactory.scheduler.dapr.leaseSeconds:300}") long leaseSeconds) throws IOException {
        HttpDaprClient client = HttpDaprClient.fromEnvironment(System.getenv(), endpoint,
                Duration.ofSeconds(timeoutSeconds));
        DaprAppChannel channel = DaprAppChannel.start(new InetSocketAddress(appAddress, appPort),
                Executors.newCachedThreadPool(daemon("dapr-app-channel")));
        // The returned bean owns (and closes) the channel and the workflows; until it exists they are ours to close,
        // so a bad setting (for example a lease under a second) doesn't leave the channel's port bound.
        CheckpointedWorkflows workflows = null;
        DaprScheduledWorkflows scheduled = null;
        try {
            workflows = new CheckpointedWorkflows(client, store,
                    Executors.newCachedThreadPool(daemon("dapr-workflow")),
                    Executors.newSingleThreadScheduledExecutor(daemon("dapr-workflow-lease")), Clock.systemUTC(),
                    Duration.ofSeconds(leaseSeconds));
            scheduled = new DaprScheduledWorkflows(client, channel, workflows,
                    DaprSchedulingConfiguration::runThroughTaskService);
            return scheduled;
        } finally {
            if (scheduled == null) {
                if (workflows != null) {
                    workflows.close();
                }
                channel.close();
            }
        }
    }

    /**
     * Runs {@code command} the way a manual trigger from the UI does (StorageServiceImpl.callManualTask): the task
     * service's manual-start checks, then start and wait.
     */
    static void runThroughTaskService(Class<? extends QuartzCommand> command) {
        TaskService taskService = ContextHelper.get().beanForType(TaskService.class);
        Task task = TaskUtils.createManualTask(command, 0L);
        BasicStatusHolder status = new BasicStatusHolder();
        taskService.checkCanStartManualTask(task, command, status);
        if (status.isError()) {
            throw new IllegalStateException("Cannot start " + command.getSimpleName() + ": " + status.getStatusMsg());
        }
        taskService.waitForTaskCompletion(taskService.startTask(task, true, true));
    }

    private static ThreadFactory daemon(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }
}
