package com.duofolk.common.core.config;

import com.duofolk.common.core.JacksonDefaults;
import com.duofolk.common.core.scheduling.ScheduledTaskValidator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.json.JsonMapper;

@AutoConfiguration
@EnableConfigurationProperties({DeploymentProperties.class, S3Properties.class})
public class CommonCoreConfiguration {
    @Bean
    static ScheduledTaskValidator scheduledTaskValidator() {
        return new ScheduledTaskValidator();
    }

    @Bean
    JsonMapper duofolkJsonMapper() {
        return JacksonDefaults.mapper();
    }

    @Bean
    DeploymentConfig deploymentConfig(DeploymentProperties properties) {
        return properties.toConfig();
    }
}
