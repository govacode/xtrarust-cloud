package com.xtrarust.cloud.jep.config;

import com.xtrarust.cloud.jep.core.JepTemplate;
import jep.Jep;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@ConditionalOnClass(Jep.class)
@ConditionalOnProperty(value = "jep.enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(JepProperties.class)
public class JepAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public JepTemplate jepTemplate(JepProperties jepProperties) {
        return new JepTemplate(jepProperties);
    }
}
