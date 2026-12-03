package com.duofolk.common.observability;

import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.micrometer.tracing.otel.bridge.Slf4JEventListener;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

@AutoConfiguration
public class ObservabilityConfiguration {
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    SdkTracerProvider tracerProvider(Environment environment) {
        var builder = SdkTracerProvider.builder();
        String endpoint = environment.getProperty("duofolk.observability.otlp-traces-endpoint");
        if (endpoint != null && !endpoint.isBlank()) {
            builder.addSpanProcessor(BatchSpanProcessor.builder(
                            OtlpHttpSpanExporter.builder().setEndpoint(endpoint).build())
                    .build());
        }
        return builder.build();
    }

    @Bean
    @ConditionalOnMissingBean(Tracer.class)
    Tracer tracer(SdkTracerProvider provider) {
        var listener = new Slf4JEventListener();
        return new OtelTracer(provider.get("com.duofolk"), new OtelCurrentTraceContext(), listener::onEvent);
    }
}
