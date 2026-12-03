package com.duofolk.common.core.scheduling;

import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.util.ReflectionUtils;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;

/** Fails fast when a scheduled method is not assigned its own named executor. */
public class ScheduledTaskValidator implements BeanPostProcessor, BeanFactoryAware, SmartInitializingSingleton {
    private final Map<String, String> bindings = new LinkedHashMap<>();
    private BeanFactory beanFactory;

    @Override
    public void setBeanFactory(BeanFactory beanFactory) {
        this.beanFactory = beanFactory;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String name) {
        synchronized (bindings) {
            collect(AopUtils.getTargetClass(bean), name, bindings);
        }
        return bean;
    }

    @Override
    public void afterSingletonsInstantiated() {
        NamedSchedulerRegistry.validateBindings(bindings);
        bindings.forEach((method, scheduler) -> {
            if (!beanFactory.containsBean(scheduler)) {
                throw new IllegalStateException("scheduler does not exist for " + method + ": " + scheduler);
            }
            Object bean = beanFactory.getBean(scheduler);
            if (!(bean instanceof TaskScheduler) && !(bean instanceof ScheduledExecutorService)) {
                throw new IllegalStateException("invalid scheduler type for " + method + ": " + scheduler);
            }
        });
    }

    public static void validate(Class<?> type) {
        Map<String, String> bindings = new LinkedHashMap<>();
        collect(type, type.getName(), bindings);
        NamedSchedulerRegistry.validateBindings(bindings);
    }

    private static void collect(Class<?> type, String beanName, Map<String, String> bindings) {
        for (var method : ReflectionUtils.getUniqueDeclaredMethods(type)) {
            int index = 0;
            for (Scheduled scheduled : AnnotatedElementUtils.getMergedRepeatableAnnotations(method, Scheduled.class)) {
                bindings.put(beanName + ":" + method.toGenericString() + "[" + index++ + "]", scheduled.scheduler());
            }
        }
    }
}
