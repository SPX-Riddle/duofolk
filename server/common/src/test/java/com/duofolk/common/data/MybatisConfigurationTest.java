package com.duofolk.common.data;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.autoconfigure.MybatisPlusProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MybatisConfigurationTest {
    @Test
    void idsCannotBypassTheApplicationLeaseAndGlobalLogicalDeletionIsRejected() {
        var configuration = new MybatisConfiguration();
        var properties = new MybatisPlusProperties();
        configuration.mybatisDefaults().customize(properties);
        assertEquals(IdType.INPUT, properties.getGlobalConfig().getDbConfig().getIdType());
        properties.getGlobalConfig().getDbConfig().setLogicDeleteField("deleted");
        assertThrows(
                IllegalArgumentException.class,
                () -> configuration.mybatisDefaults().customize(properties));
        var beans = new StaticListableBeanFactory();
        beans.addBean("leasedIds", (IdGenerator) () -> {
            throw new IllegalStateException("lease unavailable");
        });
        var generator = configuration.leasedMybatisIdentifierGenerator(beans.getBeanProvider(IdGenerator.class));
        assertThrows(IllegalStateException.class, () -> generator.nextId(new Object()));
    }
}
