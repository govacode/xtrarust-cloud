package com.xtrarust.cloud.jep.core;

import jep.*;
import lombok.extern.apachecommons.CommonsLog;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

@CommonsLog
public class SingleThreadJepExecutor extends AbstractJepExecutor {

    private static final int FULL_GC_THRESHOLD = 1000;

    private static final String CLEANUP_FN = "__jep_internal_cleanup__";

    public static final String VALIDATE_FN = "__jep_internal_validate__";

    private static final String INIT_SCRIPT = """
            import sys, gc
            __JEP_WHITE_LIST__ = set(globals().keys()) | {'__JEP_WHITE_LIST__', '__jep_internal_cleanup__', '__jep_internal_validate__'}

            def __jep_internal_cleanup__():
                v_white = globals().get('__JEP_WHITE_LIST__')
                if not v_white:
                    return
                for k in list(globals().keys()):
                    if k not in v_white:
                        try:
                            del globals()[k]
                        except:
                            pass
            def __jep_internal_validate__(code):
                try:
                    compile(code, '<string>', 'exec')
                    return None
                except SyntaxError as e:
                    return {
                        "lineno": e.lineno,
                        "offset": e.offset,
                        "msg": e.msg,
                        "text": e.text.strip() if e.text else ""
                    }
            """;

    private final ExecutorService executor;

    private volatile Jep interpreter;

    private final AtomicInteger taskCounter = new AtomicInteger(0);

    private final AtomicLong lastTaskEndTime = new AtomicLong(System.nanoTime());

    private final AtomicBoolean shutdownStarted = new AtomicBoolean(false);

    public SingleThreadJepExecutor(JepExecutorGroup parent, boolean useSubInterpreter, JepConfig config, ThreadFactory threadFactory) {
        this(parent, useSubInterpreter, config, threadFactory, new ThreadPoolExecutor.AbortPolicy());
    }

    public SingleThreadJepExecutor(JepExecutorGroup parent, boolean useSubInterpreter, JepConfig config, ThreadFactory threadFactory, RejectedExecutionHandler rejectedHandler) {
        this(parent, useSubInterpreter, config, threadFactory, rejectedHandler, DEFAULT_QUEUE_CAPACITY, DEFAULT_INIT_TIMEOUT_MILLIS);
    }

    public SingleThreadJepExecutor(JepExecutorGroup parent, boolean useSubInterpreter, JepConfig config, ThreadFactory threadFactory,
                                   RejectedExecutionHandler rejectedHandler, int queueCapacity, long initTimeoutMillis) {
        super(parent);
        if (queueCapacity <= 0) {
            throw new IllegalArgumentException("queueCapacity must be greater than 0");
        }
        if (initTimeoutMillis <= 0) {
            throw new IllegalArgumentException("initTimeoutMillis must be greater than 0");
        }
        this.executor = new ThreadPoolExecutor(1, 1,
                0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(queueCapacity),
                threadFactory, rejectedHandler);
        initialize(useSubInterpreter, config, initTimeoutMillis);
    }

    private void initialize(boolean useSubInterpreter, JepConfig config, long initTimeoutMillis) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean abandoned = new AtomicBoolean(false);
        AtomicReference<Throwable> initFailure = new AtomicReference<>();
        try {
            this.executor.execute(() -> {
                Jep jep = null;
                try {
                    if (useSubInterpreter) {
                        jep = new SubInterpreter(config);
                    } else {
                        jep = new SharedInterpreter();
                    }
                    jep.exec(INIT_SCRIPT);
                    if (abandoned.get()) {
                        try {
                            jep.close();
                        } catch (Exception ignored) {
                        }
                        return;
                    }
                    this.interpreter = jep;
                } catch (Throwable e) {
                    initFailure.set(e);
                    this.interpreter = null;
                    if (jep != null) {
                        try {
                            jep.close();
                        } catch (Exception closeException) {
                            e.addSuppressed(closeException);
                        }
                    }
                } finally {
                    latch.countDown();
                }
            });
        } catch (RejectedExecutionException e) {
            this.executor.shutdownNow();
            throw new IllegalStateException("Jep initialization task rejected", e);
        }
        try {
            if (!latch.await(initTimeoutMillis, TimeUnit.MILLISECONDS)) {
                abandoned.set(true);
                this.executor.shutdownNow();
                throw new IllegalStateException("Jep initialization timeout after " + initTimeoutMillis + "ms");
            }
        } catch (InterruptedException e) {
            abandoned.set(true);
            Thread.currentThread().interrupt();
            this.executor.shutdownNow();
            throw new IllegalStateException("Jep initialization interrupted", e);
        }
        Throwable failure = initFailure.get();
        if (failure != null) {
            this.executor.shutdownNow();
            if (failure instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("Jep initialization failed", failure);
        }
    }

    @Override
    public JepExecutor next() {
        return this;
    }

    @Override
    public <T> CompletableFuture<T> submit(PythonTask<T> pythonTask) {
        Jep currentInterpreter = this.interpreter;
        if (currentInterpreter == null) {
            throw new PythonTaskFailedException("Jep interpreter not initialized, please check python environment or java library path");
        }
        if (shutdownStarted.get()) {
            throw new PythonTaskFailedException("Jep executor is shutting down");
        }
        try {
            return CompletableFuture.supplyAsync(() -> {
                int taskCount = taskCounter.incrementAndGet();
                boolean fullGC = taskCount >= FULL_GC_THRESHOLD;
                if (fullGC) {
                    taskCounter.set(0);
                }
                try {
                    return pythonTask.run(currentInterpreter);
                } catch (Exception e) {
                    throw new PythonTaskFailedException("Python script execution failed", e);
                } finally {
                    cleanup(currentInterpreter, fullGC);
                    // 任务执行完，更新静默期计时起点
                    lastTaskEndTime.set(System.nanoTime());
                }
            }, this.executor);
        } catch (RejectedExecutionException e) {
            if (shutdownStarted.get()) {
                throw new PythonTaskFailedException("Jep executor is shutting down", e);
            }
            throw new PythonTaskFailedException("Jep task queue is full, task rejected", e);
        }
    }

    private void cleanup(Jep currentInterpreter, boolean fullGC) {
        try {
            currentInterpreter.invoke(CLEANUP_FN);
            if (fullGC) {
                currentInterpreter.exec("gc.collect(2)");
            } else {
                currentInterpreter.exec("gc.collect(0)");
            }
        } catch (Exception e) {
            log.warn("Jep interpreter cleanup failed", e);
        }
    }

    @Override
    public void shutdownGracefully(long quietPeriod, long timeout, TimeUnit unit) {
        if (!shutdownStarted.compareAndSet(false, true)) {
            return;
        }
        long quietPeriodNanos = unit.toNanos(quietPeriod);
        long timeoutNanos = unit.toNanos(timeout);
        long deadline = System.nanoTime() + timeoutNanos;

        while (true) {
            long now = System.nanoTime();
            if (now - lastTaskEndTime.get() >= quietPeriodNanos || now >= deadline) {
                break;
            }

            try {
                TimeUnit.MILLISECONDS.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        try {
            executor.execute(() -> {
                Jep currentInterpreter = this.interpreter;
                if (currentInterpreter != null) {
                    try {
                        currentInterpreter.close();
                    } catch (Exception e) {
                        log.warn("Jep interpreter close failed", e);
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            log.debug("Jep executor already shut down, skip close task");
        }
        executor.shutdown();
        try {
            long remaining = deadline - System.nanoTime();
            if (!executor.awaitTermination(Math.max(0, remaining), TimeUnit.NANOSECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isShutdown() {
        return executor.isShutdown();
    }

    @Override
    public boolean isTerminated() {
        return executor.isTerminated();
    }

    @Override
    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        return executor.awaitTermination(timeout, unit);
    }
}
