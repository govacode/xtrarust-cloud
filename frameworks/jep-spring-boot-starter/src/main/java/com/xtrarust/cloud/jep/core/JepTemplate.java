package com.xtrarust.cloud.jep.core;

import com.xtrarust.cloud.jep.config.JepProperties;
import jep.JepConfig;
import lombok.extern.apachecommons.CommonsLog;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@CommonsLog
public class JepTemplate implements InitializingBean, DisposableBean {

    private final JepExecutorGroup jepExecutorGroup;

    private final Duration initTimeout;

    private final Duration taskTimeout;

    public JepTemplate(JepProperties properties) {
        if (properties.getInitTimeout() == null || properties.getInitTimeout().isZero() || properties.getInitTimeout().isNegative()) {
            throw new IllegalArgumentException("jep.init-timeout must be greater than 0");
        }
        this.initTimeout = properties.getInitTimeout();
        this.taskTimeout = properties.getTaskTimeout();
        boolean useSubInterpreter = properties.isUseSubInterpreter();
        JepConfig config = null;
        if (useSubInterpreter) {
            config = new JepConfig();
            if (!CollectionUtils.isEmpty(properties.getIncludePaths())) {
                properties.getIncludePaths().stream()
                        .filter(StringUtils::hasText)
                        .forEach(config::addIncludePaths);
            }
            if (!CollectionUtils.isEmpty(properties.getSharedModules())) {
                properties.getSharedModules().stream()
                        .filter(StringUtils::hasText)
                        .forEach(config::addSharedModules);
            }
        }
        this.jepExecutorGroup = new DefaultJepExecutorGroup(useSubInterpreter, config, properties.getThreads(),
                properties.getQueueCapacity(), initTimeout.toMillis());
    }

    public CompletableFuture<ScriptValidationResult> validate(String script) {
        return submit(new ScriptValidationTask(script));
    }

    public <T> CompletableFuture<T> submit(PythonTask<T> pythonTask) {
        CompletableFuture<T> future = jepExecutorGroup.submit(pythonTask);
        if (taskTimeout != null && !taskTimeout.isZero() && !taskTimeout.isNegative()) {
            future = future.orTimeout(taskTimeout.toMillis(), TimeUnit.MILLISECONDS);
        }
        return future;
    }

    @Override
    public void afterPropertiesSet() throws Exception {
        try {
            CompletableFuture<Void> future = this.jepExecutorGroup.submit(new PrintPythonInfoTask());
            future.get(initTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Jep initialization check interrupted", e);
        } catch (Exception e) {
            throw new IllegalStateException("Jep initialization check failed, please check python environment and java library path", e);
        }
    }

    @Override
    public void destroy() throws Exception {
        this.jepExecutorGroup.shutdownGracefully();
        log.info("Jep executor group graceful shutdown complete");
    }
}
