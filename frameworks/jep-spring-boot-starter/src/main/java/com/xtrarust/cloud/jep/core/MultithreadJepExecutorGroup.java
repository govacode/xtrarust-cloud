package com.xtrarust.cloud.jep.core;

import jep.JepConfig;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import static com.xtrarust.cloud.jep.core.AbstractJepExecutor.DEFAULT_INIT_TIMEOUT_MILLIS;
import static com.xtrarust.cloud.jep.core.AbstractJepExecutor.DEFAULT_QUEUE_CAPACITY;
import static com.xtrarust.cloud.jep.core.AbstractJepExecutor.DEFAULT_SHUTDOWN_QUIET_PERIOD;
import static com.xtrarust.cloud.jep.core.AbstractJepExecutor.DEFAULT_SHUTDOWN_TIMEOUT;

public abstract class MultithreadJepExecutorGroup implements JepExecutorGroup {

    private final JepExecutor[] children;

    private final JepExecutorChooserFactory.JepExecutorChooser chooser;

    protected MultithreadJepExecutorGroup(boolean useSubInterpreter, JepConfig config, int nThreads) {
        this(useSubInterpreter, config, nThreads, DEFAULT_QUEUE_CAPACITY, DEFAULT_INIT_TIMEOUT_MILLIS);
    }

    protected MultithreadJepExecutorGroup(boolean useSubInterpreter, JepConfig config, int nThreads,
                                          int queueCapacity, long initTimeoutMillis) {
        this(useSubInterpreter, config, nThreads, null, DefaultJepExecutorChooserFactory.INSTANCE,
                queueCapacity, initTimeoutMillis);
    }

    protected MultithreadJepExecutorGroup(boolean useSubInterpreter, JepConfig config, int nThreads, ThreadFactory threadFactory) {
        this(useSubInterpreter, config, nThreads, threadFactory, DefaultJepExecutorChooserFactory.INSTANCE,
                DEFAULT_QUEUE_CAPACITY, DEFAULT_INIT_TIMEOUT_MILLIS);
    }

    protected MultithreadJepExecutorGroup(boolean useSubInterpreter, JepConfig config, int nThreads, ThreadFactory threadFactory,
                                          JepExecutorChooserFactory chooserFactory) {
        this(useSubInterpreter, config, nThreads, threadFactory, chooserFactory,
                DEFAULT_QUEUE_CAPACITY, DEFAULT_INIT_TIMEOUT_MILLIS);
    }

    protected MultithreadJepExecutorGroup(boolean useSubInterpreter, JepConfig config, int nThreads, ThreadFactory threadFactory,
                                          JepExecutorChooserFactory chooserFactory, int queueCapacity, long initTimeoutMillis) {
        if (nThreads <= 0) {
            throw new IllegalArgumentException("nThreads must be greater than 0");
        }
        if (queueCapacity <= 0) {
            throw new IllegalArgumentException("queueCapacity must be greater than 0");
        }
        if (initTimeoutMillis <= 0) {
            throw new IllegalArgumentException("initTimeoutMillis must be greater than 0");
        }
        if (threadFactory == null) {
            threadFactory = newDefaultThreadFactory();
        }
        this.children = new JepExecutor[nThreads];
        int created = 0;
        try {
            for (int i = 0; i < nThreads; i++) {
                children[i] = newChild(useSubInterpreter, config, threadFactory, queueCapacity, initTimeoutMillis);
                created = i + 1;
            }
            this.chooser = chooserFactory.newChooser(children);
        } catch (Throwable e) {
            shutdownCreatedChildren(created, e);
            if (e instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("failed to create jep executor group", e);
        }
    }

    private void shutdownCreatedChildren(int created, Throwable primary) {
        for (int i = 0; i < created; i++) {
            // 初始化阶段尚未提交任务，直接立即关闭即可，无需等待静默期
            try {
                children[i].shutdownGracefully(0, DEFAULT_SHUTDOWN_TIMEOUT, TimeUnit.SECONDS);
            } catch (Throwable shutdownError) {
                if (shutdownError != primary) {
                    primary.addSuppressed(shutdownError);
                }
            }
        }
    }

    protected ThreadFactory newDefaultThreadFactory() {
        return new DefaultThreadFactory(getClass());
    }

    protected abstract JepExecutor newChild(boolean useSubInterpreter, JepConfig config, ThreadFactory threadFactory,
                                            int queueCapacity, long initTimeoutMillis) throws Exception;

    @Override
    public JepExecutor next() {
        return chooser.next();
    }

    @Override
    public <T> CompletableFuture<T> submit(PythonTask<T> pythonTask) {
        return next().submit(pythonTask);
    }

    @Override
    public void shutdownGracefully() {
        shutdownGracefully(DEFAULT_SHUTDOWN_QUIET_PERIOD, DEFAULT_SHUTDOWN_TIMEOUT, TimeUnit.SECONDS);
    }

    @Override
    public void shutdownGracefully(long quietPeriod, long timeout, TimeUnit unit) {
        RuntimeException failure = null;
        for (JepExecutor l : children) {
            try {
                l.shutdownGracefully(quietPeriod, timeout, unit);
            } catch (RuntimeException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
