package com.duofolk.common.test;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.duofolk.common.data.mapper.WorkerLeaseMapper;
import com.duofolk.common.mq.ReliableTasks;
import com.duofolk.common.mq.mapper.BusinessTaskMapper;
import com.duofolk.common.mq.mapper.ConsumedEventMapper;
import com.duofolk.common.mq.mapper.OutboxEventMapper;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;

/** Builds mapper proxies and transactional service proxies for tests that do not start an application context. */
public final class TestMybatis {
    private TestMybatis() {}

    public static SqlSessionTemplate template(DataSource source, String mapperLocation) {
        try {
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            var configuration = new MybatisConfiguration();
            configuration.setMapUnderscoreToCamelCase(true);
            factory.setConfiguration(configuration);
            factory.setMapperLocations(new PathMatchingResourcePatternResolver().getResources(mapperLocation));
            factory.afterPropertiesSet();
            return new SqlSessionTemplate(factory.getObject());
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot build MyBatis test mappers", failure);
        }
    }

    /** The common reliable task store on its own mappers, as the services' auto-configuration builds it. */
    public static ReliableTasks reliableTasks(DataSource source, TransactionTemplate transactions, JsonMapper json) {
        var sessions = template(source, "classpath*:mapper/common/*.xml");
        return new ReliableTasks(
                sessions.getMapper(OutboxEventMapper.class),
                sessions.getMapper(BusinessTaskMapper.class),
                sessions.getMapper(ConsumedEventMapper.class),
                transactions,
                json);
    }

    public static WorkerLeaseMapper workerLeases(DataSource source) {
        return template(source, "classpath*:mapper/common/*.xml").getMapper(WorkerLeaseMapper.class);
    }

    @SuppressWarnings("unchecked")
    public static <T> T transactional(T target, PlatformTransactionManager manager) {
        var factory = new ProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        return (T) factory.getProxy();
    }
}
