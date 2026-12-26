package com.selva.authportal.config;

import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
@EnableAsync
@EnableScheduling
public class AsyncConfig {

    /** Carries the request reference and the actor into the log lines of background work. */
    private static final TaskDecorator KEEP_LOG_CONTEXT = task -> {
        var context = MDC.getCopyOfContextMap();
        return () -> {
            if (context != null) MDC.setContextMap(context);
            try {
                task.run();
            } finally {
                MDC.clear();
            }
        };
    };

    @Bean(name = "emailBatchExecutor")
    public ThreadPoolTaskExecutor emailBatchExecutor() {
        return executor("email-batch-", 2, 5, 100);
    }

    /**
     * Password recovery has its own threads, so a large batch cannot delay it. When too many requests wait, a new
     * one is dropped without an error, because the caller gets the same answer whatever happens.
     */
    @Bean(name = "recoveryExecutor")
    public ThreadPoolTaskExecutor recoveryExecutor() {
        ThreadPoolTaskExecutor executor = executor("recovery-", 2, 2, 100);
        executor.setRejectedExecutionHandler((task, pool) ->
                org.slf4j.LoggerFactory.getLogger(AsyncConfig.class).warn("password_recovery result=dropped_busy"));
        return executor;
    }

    /** Sends downloads to browsers. Spring MVC looks this bean up by its name. */
    @Bean(name = "applicationTaskExecutor")
    public ThreadPoolTaskExecutor applicationTaskExecutor() {
        ThreadPoolTaskExecutor executor = executor("download-", 32, 32, 200);
        executor.setAllowCoreThreadTimeOut(true);
        return executor;
    }

    private static ThreadPoolTaskExecutor executor(String name, int core, int max, int queue) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(core);
        executor.setMaxPoolSize(max);
        executor.setQueueCapacity(queue);
        executor.setThreadNamePrefix(name);
        executor.setTaskDecorator(KEEP_LOG_CONTEXT);
        return executor;
    }
}
