package com.duofolk.common.web;

import com.duofolk.common.core.config.DeploymentProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Tracer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.time.Clock;
import java.util.List;

@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(InternalHttpProperties.class)
public class CommonWebConfiguration {
    @Bean
    InternalServiceClients internalServiceClients(DeploymentProperties deployment, InternalHttpProperties http) {
        return new InternalServiceClients(deployment, http);
    }

    @Bean
    RequestContextFilter signedRequestContextFilter(Tracer tracer, ObjectProvider<RawRequestBody> rawBodies) {
        return new RequestContextFilter(tracer, rawBodies.orderedStream().toList());
    }

    @Bean
    ResponseMetrics responseMetrics(MeterRegistry registry) {
        return new ResponseMetrics(registry);
    }

    @Bean
    CommonExceptionHandler commonExceptionHandler() {
        return new CommonExceptionHandler();
    }

    @Bean
    WebMvcConfigurer identityWebMvcConfigurer(DeploymentProperties properties) {
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(new IdentityInterceptor(
                                properties.internalSecret(), properties.internalSecretPrevious(), Clock.systemUTC()))
                        .addPathPatterns("/**")
                        .excludePathPatterns("/actuator/**", "/error");
            }

            @Override
            public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
                resolvers.add(new HandlerMethodArgumentResolver() {
                    @Override
                    public boolean supportsParameter(MethodParameter parameter) {
                        return parameter.getParameterType() == CurrentIdentity.class;
                    }

                    @Override
                    public Object resolveArgument(
                            MethodParameter parameter,
                            ModelAndViewContainer model,
                            NativeWebRequest request,
                            WebDataBinderFactory binder) {
                        return request.getAttribute(IdentityInterceptor.ATTRIBUTE, NativeWebRequest.SCOPE_REQUEST);
                    }
                });
            }
        };
    }
}
