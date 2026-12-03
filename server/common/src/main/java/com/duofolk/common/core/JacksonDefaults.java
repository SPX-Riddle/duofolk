package com.duofolk.common.core;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.EnumNamingStrategies;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

import java.time.Instant;

/** The single JSON policy shared by HTTP, events and tests. */
public final class JacksonDefaults {
    private JacksonDefaults() {}

    public static JsonMapper mapper() {
        var time = new SimpleModule("duofolk-utc");
        time.addSerializer(Instant.class, new ValueSerializer<>() {
            @Override
            public void serialize(Instant value, JsonGenerator generator, SerializationContext context) {
                generator.writeString(UtcTimestamp.format(value));
            }
        });
        time.addDeserializer(Instant.class, new ValueDeserializer<>() {
            @Override
            public Instant deserialize(JsonParser parser, DeserializationContext context) {
                if (!parser.hasToken(JsonToken.VALUE_STRING)) {
                    return (Instant) context.handleUnexpectedToken(Instant.class, parser);
                }
                try {
                    return UtcTimestamp.parse(parser.getString());
                } catch (IllegalArgumentException invalid) {
                    return (Instant) context.handleWeirdStringValue(
                            Instant.class, parser.getString(), "Expected a valid UTC yyyy-MM-dd HH:mm:ss timestamp");
                }
            }
        });
        return JsonMapper.builder()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .addModule(time)
                .changeDefaultPropertyInclusion(
                        value -> JsonInclude.Value.construct(JsonInclude.Include.NON_NULL, JsonInclude.Include.ALWAYS))
                .enumNamingStrategy(EnumNamingStrategies.LOWER_CAMEL_CASE)
                .build();
    }
}
