package com.example.platform.prompt;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

/** Template names, categories and tags must be strings on the wire, without scalar coercion. */
public final class TemplateText extends ValueDeserializer<String> {
    @Override
    public String deserialize(JsonParser parser, DeserializationContext context) {
        if (parser.hasToken(JsonToken.VALUE_STRING)) return parser.getString();
        return context.reportInputMismatch(this, "Expected template text");
    }
}
