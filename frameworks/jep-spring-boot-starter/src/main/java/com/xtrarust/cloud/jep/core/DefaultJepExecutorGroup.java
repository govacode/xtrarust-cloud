package com.xtrarust.cloud.jep.core;

import jep.JepConfig;

import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;

public class DefaultJepExecutorGroup extends MultithreadJepExecutorGroup {

    public DefaultJepExecutorGroup(boolean useSubInterpreter, JepConfig config, int nThreads) {
        super(useSubInterpreter, config, nThreads);
    }

    public DefaultJepExecutorGroup(boolean useSubInterpreter, JepConfig config, int nThreads, int queueCapacity, long initTimeoutMillis) {
        super(useSubInterpreter, config, nThreads, queueCapacity, initTimeoutMillis);
    }

    public DefaultJepExecutorGroup(boolean useSubInterpreter, JepConfig config, int nThreads, ThreadFactory threadFactory) {
        super(useSubInterpreter, config, nThreads, threadFactory);
    }

    @Override
    protected JepExecutor newChild(boolean useSubInterpreter, JepConfig config, ThreadFactory threadFactory,
                                   int queueCapacity, long initTimeoutMillis) {
        return new SingleThreadJepExecutor(this, useSubInterpreter, config, threadFactory,
                new ThreadPoolExecutor.AbortPolicy(), queueCapacity, initTimeoutMillis);
    }
}
