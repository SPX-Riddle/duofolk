package com.duofolk.chat;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** MyBatis keys statements by method name, so an overloaded mapper method silently runs the other overload's SQL. */
class MapperMethodNamesTest {
    @Test
    void mapperMethodsAreNotOverloaded() throws IOException, ClassNotFoundException {
        var resolver = new PathMatchingResourcePatternResolver();
        var readers = new CachingMetadataReaderFactory(resolver);
        var mappers = 0;
        var overloaded = new ArrayList<String>();
        for (var resource : resolver.getResources("classpath*:com/duofolk/**/mapper/*.class")) {
            var type = Class.forName(
                    readers.getMetadataReader(resource).getClassMetadata().getClassName());
            if (!type.isInterface()) {
                continue;
            }
            mappers++;
            var names = new HashSet<String>();
            Arrays.stream(type.getDeclaredMethods())
                    .map(Method::getName)
                    .filter(name -> !names.add(name))
                    .forEach(name -> overloaded.add(type.getSimpleName() + "." + name));
        }
        assertFalse(mappers == 0, "No mapper interfaces found");
        assertEquals(List.of(), overloaded);
    }
}
