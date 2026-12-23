package com.xtrarust.cloud.jep.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Data
@ConfigurationProperties(prefix = "jep")
public class JepProperties {

    /**
     * 是否开启 JEP 自动配置
     */
    private boolean enabled = true;

    /**
     * 是否使用 SubInterpreter
     */
    private boolean useSubInterpreter = false;

    /**
     * 执行线程数
     */
    private int threads = 1;

    /**
     * 每个执行线程的任务队列容量
     */
    private int queueCapacity = 1024;

    /**
     * 解释器初始化超时时间
     */
    private Duration initTimeout = Duration.ofSeconds(10);

    /**
     * 单个任务超时时间，<= 0 表示不限制
     */
    private Duration taskTimeout = Duration.ofSeconds(30);

    /**
     * Python 模块搜索路径 (sys.path)
     */
    private List<String> includePaths = new ArrayList<>();

    /**
     * SubInterpreter 共享模块（如numpy）
     */
    private Set<String> sharedModules = new LinkedHashSet<>();
}
