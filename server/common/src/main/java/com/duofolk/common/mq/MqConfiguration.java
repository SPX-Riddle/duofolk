package com.duofolk.common.mq;

import com.duofolk.common.mq.mapper.BusinessTaskMapper;
import com.duofolk.common.mq.mapper.ConsumedEventMapper;
import com.duofolk.common.mq.mapper.OutboxEventMapper;
import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@AutoConfiguration(afterName = "com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration")
@ConditionalOnClass(ClientConfiguration.class)
@EnableConfigurationProperties(RocketMqProperties.class)
public class MqConfiguration {
    @Bean
    @ConditionalOnMissingBean
    RocketMqClients rocketMqClients(RocketMqProperties properties) {
        return new RocketMqClients(properties);
    }

    /** Common mappers are bound through their XML namespace and read from the SqlSessionTemplate. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(SqlSessionTemplate.class)
    static class ReliableTaskConfiguration {
        @Bean
        @ConditionalOnBean(SqlSessionTemplate.class)
        @ConditionalOnMissingBean
        ReliableTasks reliableTasks(
                SqlSessionTemplate sessions, PlatformTransactionManager transactions, JsonMapper json) {
            return new ReliableTasks(
                    sessions.getMapper(OutboxEventMapper.class),
                    sessions.getMapper(BusinessTaskMapper.class),
                    sessions.getMapper(ConsumedEventMapper.class),
                    new TransactionTemplate(transactions),
                    json);
        }
    }
}
