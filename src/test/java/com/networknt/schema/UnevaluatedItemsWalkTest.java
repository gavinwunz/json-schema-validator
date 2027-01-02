package com.networknt.schema;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.networknt.schema.dialect.Dialect;
import com.networknt.schema.dialect.Dialects;
import com.networknt.schema.keyword.AbstractKeyword;
import com.networknt.schema.keyword.AbstractKeywordValidator;
import com.networknt.schema.keyword.KeywordValidator;
import com.networknt.schema.path.NodePath;
import com.networknt.schema.serialization.JsonMapperFactory;
import com.networknt.schema.walk.ApplyDefaultsStrategy;
import com.networknt.schema.walk.KeywordWalkHandler;
import com.networknt.schema.walk.WalkEvent;
import com.networknt.schema.walk.WalkFlow;
import com.networknt.schema.walk.WalkListener;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

class UnevaluatedItemsWalkTest {
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void childValidatorReceivesOriginalRoot(boolean walk) {
        JsonNode input = JsonMapperFactory.getInstance().readTree("{\"outer\":[1]}");
        List<String> visits = new ArrayList<>();
        Dialect dialect = Dialect.builder(Dialects.getDraft202012()).keyword(new AbstractKeyword("checkRoot") {
            @Override
            public KeywordValidator newValidator(SchemaLocation schemaLocation, JsonNode schemaNode,
                    Schema parentSchema, SchemaContext schemaContext) {
                return new AbstractKeywordValidator(this, schemaNode, schemaLocation) {
                    @Override
                    public void validate(ExecutionContext context, JsonNode node, JsonNode rootNode,
                            NodePath instanceLocation) {
                        assertSame(input, rootNode);
                        assertSame(input.at("/outer/0"), node);
                        visits.add(instanceLocation.toString());
                    }
                };
            }
        }).build();
        Schema schema = SchemaRegistry.withDialect(dialect).getSchema("""
                {"properties":{"outer":{"unevaluatedItems":{"checkRoot":true}}}}
                """);
        List<Error> errors = walk ? schema.walk(input, true).getErrors() : schema.validate(input);
        assertTrue(errors.isEmpty());
        assertEquals(List.of("/outer/0"), visits);
    }

    @Test
    void validatingWalkVisitsOnlyOriginalUnevaluatedItems() {
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema("""
                {"properties":{"outer":{"prefixItems":[true],
                  "unevaluatedItems":{"type":"object","properties":{"added":{"default":1}},"required":["added"]}}}}
                """);
        JsonNode input = JsonMapperFactory.getInstance().readTree("""
                {"outer":[{},{}]}
                """);
        List<String> visits = new ArrayList<>();
        WalkListener listener = new WalkListener() {
            @Override
            public WalkFlow onWalkStart(WalkEvent event) {
                assertSame(input, event.getRootNode());
                visits.add(event.getInstanceLocation().toString());
                if (visits.size() == 1) {
                    ((ArrayNode) input.get("outer")).addObject();
                }
                return WalkFlow.CONTINUE;
            }

            @Override
            public void onWalkEnd(WalkEvent event, List<Error> errors) {
                assertTrue(errors.isEmpty());
            }
        };
        Result result = schema.walk(input, true, context -> context.walkConfig(config -> config
                .applyDefaultsStrategy(ApplyDefaultsStrategy.builder().applyPropertyDefaults(true).build())
                .keywordWalkHandler(KeywordWalkHandler.builder().keywordWalkListener("type", listener).build())));
        assertEquals(List.of("/outer/1"), visits);
        assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
        assertEquals(JsonMapperFactory.getInstance().readTree("""
                {"outer":[{},{"added":1},{}]}
                """), input);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void validatingWalkAppliesArrayDefaultsToNullUnevaluatedItems(boolean applyArrayDefaults) {
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema("""
                {"prefixItems":[true],"unevaluatedItems":{"type":"object","default":{"enabled":true}}}
                """);
        JsonNode input = JsonMapperFactory.getInstance().readTree("[null,null,null]");
        Result result = schema.walk(input, true, context -> context.walkConfig(config -> config
                .applyDefaultsStrategy(ApplyDefaultsStrategy.builder().applyArrayDefaults(applyArrayDefaults).build())));
        if (applyArrayDefaults) {
            assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
            assertEquals(JsonMapperFactory.getInstance().readTree("""
                    [null,{"enabled":true},{"enabled":true}]
                    """), input);
            assertNotSame(input.get(1), input.get(2));
            assertNotSame(schema.getSchemaNode().at("/unevaluatedItems/default"), input.get(1));
        } else {
            assertEquals(List.of("/1", "/2"), result.getErrors().stream()
                    .map(error -> error.getInstanceLocation().toString()).toList());
            assertEquals(JsonMapperFactory.getInstance().readTree("[null,null,null]"), input);
        }
    }

    @Test
    void validatingWalkAppliesArrayDefaultThroughRef() {
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema("""
                {"$defs":{"item":{"type":"integer","default":7}},"unevaluatedItems":{"$ref":"#/$defs/item"}}
                """);
        JsonNode input = JsonMapperFactory.getInstance().readTree("[1,null]");
        Result result = schema.walk(input, true, context -> context.walkConfig(config -> config
                .applyDefaultsStrategy(ApplyDefaultsStrategy.builder().applyArrayDefaults(true).build())));
        assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
        assertEquals(JsonMapperFactory.getInstance().readTree("[1,7]"), input);
    }
}
