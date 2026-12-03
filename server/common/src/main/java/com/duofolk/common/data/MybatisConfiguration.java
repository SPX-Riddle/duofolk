package com.duofolk.common.data;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.autoconfigure.MybatisPlusPropertiesCustomizer;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@ConditionalOnClass(MybatisPlusPropertiesCustomizer.class)
public class MybatisConfiguration {
    @Bean
    MybatisPlusPropertiesCustomizer mybatisDefaults() {
        return properties -> {
            properties.getGlobalConfig().setBanner(false);
            var database = properties.getGlobalConfig().getDbConfig();
            if (database.getLogicDeleteField() != null) {
                throw new IllegalArgumentException("Global logical deletion is not supported");
            }
            database.setIdType(IdType.INPUT);
        };
    }

    @Bean
    IdentifierGenerator leasedMybatisIdentifierGenerator(ObjectProvider<IdGenerator> generators) {
        // Explicit ASSIGN_ID mappings must also pass through the worker-lease safety check.
        return entity -> generators.getObject().nextId();
    }
}
