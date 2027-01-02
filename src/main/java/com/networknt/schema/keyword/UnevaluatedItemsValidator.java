/*
 * Copyright (c) 2023 Network New Technologies Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.networknt.schema.keyword;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import com.networknt.schema.ExecutionContext;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRef;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaContext;
import com.networknt.schema.annotation.Annotation;
import com.networknt.schema.path.NodePath;
import com.networknt.schema.utils.SchemaRefs;

import static com.networknt.schema.SpecificationVersionRange.MIN_DRAFT_2020_12;

import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * {@link KeywordValidator} for unevaluatedItems.
 */
public class UnevaluatedItemsValidator extends BaseKeywordValidator {
    private final Schema schema;

    private final boolean isMinV202012;

    public UnevaluatedItemsValidator(SchemaLocation schemaLocation, JsonNode schemaNode,
            Schema parentSchema, SchemaContext schemaContext) {
        super(KeywordType.UNEVALUATED_ITEMS, schemaNode, schemaLocation, parentSchema, schemaContext);
        isMinV202012 = MIN_DRAFT_2020_12.getVersions().contains(schemaContext.getDialect().getSpecificationVersion());
        if (schemaNode.isObject() || schemaNode.isBoolean()) {
            this.schema = schemaContext.newSchema(schemaLocation, schemaNode, parentSchema);
        } else {
            throw new IllegalArgumentException("The value of 'unevaluatedItems' MUST be a valid JSON Schema.");
        }
    }

    @Override
    public void validate(ExecutionContext executionContext, JsonNode node, JsonNode rootNode, NodePath instanceLocation) {
        evaluate(executionContext, node, rootNode, instanceLocation, false);
    }

    @Override
    public void walk(ExecutionContext executionContext, JsonNode node, JsonNode rootNode, NodePath instanceLocation,
            boolean shouldValidateSchema) {
        // Identifying unevaluated items requires annotations from successful validation.
        if (shouldValidateSchema && node != null) {
            evaluate(executionContext, node, rootNode, instanceLocation, true);
        }
    }

    private void evaluate(ExecutionContext executionContext, JsonNode node, JsonNode rootNode,
            NodePath instanceLocation, boolean walk) {
        if (!node.isArray()) {
            return;
        }

        
        /*
         * Keywords renamed in 2020-12
         * 
         * items -> prefixItems additionalItems -> items
         */
        String itemsKeyword = isMinV202012 ? "prefixItems" : "items";
        String additionalItemsKeyword = isMinV202012 ? "items" : "additionalItems";

        boolean valid = false;
        int validCount = 0;

        // This indicates whether the "unevaluatedItems" subschema was used for
        // evaluated for setting the annotation
        boolean evaluated = false;

        // Get all the valid adjacent annotations
        Predicate<Annotation> validEvaluationPathFilter = a -> a.isValid();
        //Predicate<Annotation> validEvaluationPathFilter = a -> executionContext.getInstanceResults().isValid(instanceLocation, a.getEvaluationPath());

        // An annotation collected from a schema node may share a name with a keyword this
        // validator consumes. It reports the raw schema value, not the evaluation result, so it
        // must not count as an evaluated-items annotation or annotation collection would change
        // the result. This covers unknown keywords, document-container root fields, keywords a
        // dialect registers as annotation keywords, and readOnly/writeOnly.
        Predicate<Annotation> schemaNodeAnnotationFilter = a -> !a.isSchemaNodeAnnotation();

        Predicate<Annotation> adjacentEvaluationPathFilter = a -> a.getEvaluationPath()
                .startsWith(executionContext.getEvaluationPath().getParent());

        List<Annotation> instanceLocationAnnotations = executionContext.getAnnotations().asMap()
                .getOrDefault(instanceLocation, Collections.emptyList());

        // If schema is "unevaluatedItems: true" this is valid
        if (getSchemaNode().isBoolean() && getSchemaNode().booleanValue()) {
            valid = true;
            // No need to actually evaluate since the schema is true but if there are any
            // items the annotation needs to be set
            if (!node.isEmpty()) {
                evaluated = true;
            }
        } else {
            // Get all the "items" for the instanceLocation
            List<Annotation> items = instanceLocationAnnotations.stream()
                    .filter(a -> itemsKeyword.equals(a.getKeyword())).filter(schemaNodeAnnotationFilter)
                    .filter(adjacentEvaluationPathFilter).filter(validEvaluationPathFilter).collect(Collectors.toList());
            if (items.isEmpty()) {
                // The "items" wasn't applied meaning it is unevaluated if there is content
                valid = false;
            } else {
                // Annotation results for "items" keywords from multiple schemas applied to the
                // same instance location are combined by setting the combined result to true if
                // any of the values are true, and otherwise retaining the largest numerical
                // value.
                for (Annotation annotation : items) {
                    if (annotation.getValue() instanceof Number) {
                        Number value = annotation.getValue();
                        int existing = value.intValue();
                        if (existing > validCount) {
                            validCount = existing;
                        }
                    } else if (annotation.getValue() instanceof Boolean) {
                        // The annotation "items: true"
                        valid = true;
                    }
                }
            }
            if (!valid) {
                // Check the additionalItems annotation
                // If the "additionalItems" subschema is applied to any positions within the
                // instance array, it produces an annotation result of boolean true, analogous
                // to the single schema behavior of "items". If any "additionalItems" keyword
                // from any subschema applied to the same instance location produces an
                // annotation value of true, then the combined result from these keywords is
                // also true.
                List<Annotation> additionalItems = instanceLocationAnnotations.stream()
                        .filter(a -> additionalItemsKeyword.equals(a.getKeyword())).filter(schemaNodeAnnotationFilter)
                        .filter(adjacentEvaluationPathFilter).filter(validEvaluationPathFilter).collect(Collectors.toList());
                for (Annotation annotation : additionalItems) {
                    if (annotation.getValue() instanceof Boolean && Boolean.TRUE.equals(annotation.getValue())) {
                        // The annotation "additionalItems: true"
                        valid = true;
                    }
                }
            }
            if (!valid) {
                // Unevaluated
                // Check if there are any "unevaluatedItems" annotations
                List<Annotation> unevaluatedItems = instanceLocationAnnotations.stream()
                        .filter(a -> "unevaluatedItems".equals(a.getKeyword())).filter(schemaNodeAnnotationFilter)
                        .filter(adjacentEvaluationPathFilter).filter(validEvaluationPathFilter).collect(Collectors.toList());
                for (Annotation annotation : unevaluatedItems) {
                    if (annotation.getValue() instanceof Boolean && Boolean.TRUE.equals(annotation.getValue())) {
                        // The annotation "unevaluatedItems: true"
                        valid = true;
                    }
                }
            }
        }
        if (!valid) {
            int currentErrors = executionContext.getErrors().size();
            // Get all the "contains" for the instanceLocation
            // In Draft 2019-09 "contains" has no annotation result and does not evaluate items
            List<Annotation> contains = !isMinV202012 ? Collections.emptyList() : instanceLocationAnnotations.stream()
                    .filter(a -> "contains".equals(a.getKeyword())).filter(schemaNodeAnnotationFilter)
                    .filter(adjacentEvaluationPathFilter).filter(validEvaluationPathFilter).collect(Collectors.toList());

            Set<Integer> containsEvaluated = new HashSet<>();
            boolean containsEvaluatedAll = false;
            for (Annotation a : contains) {
                if (a.getValue() instanceof List) {
                    List<Integer> values = a.getValue();
                    containsEvaluated.addAll(values);
                } else if (a.getValue() instanceof Boolean) {
                    containsEvaluatedAll = true;
                }
            }

            if (!containsEvaluatedAll) {
                // Child listeners may modify the array. Keep the items that the annotations describe.
                int size = node.size();
                List<JsonNode> originalItems = walk && !this.schemaNode.isBoolean()
                        ? new ArrayList<>(node.values()) : Collections.emptyList();
                JsonNode defaultNode = null;
                if (walk && !this.schemaNode.isBoolean()
                        && executionContext.getWalkConfig().getApplyDefaultsStrategy().shouldApplyArrayDefaults()) {
                    defaultNode = getDefaultNode(this.schema, executionContext);
                }
                for (int x = validCount; x < size; x++) {
                    // The schema is either "false" or an object schema
                    if (!containsEvaluated.contains(x)) {
                        if (this.schemaNode.isBoolean() && this.schemaNode.booleanValue() == false) {
                            // All fails as "unevaluatedItems: false"
                            executionContext.addError(error().instanceNode(node).instanceLocation(instanceLocation).arguments(x)
                                    .evaluationPath(executionContext.getEvaluationPath()).locale(executionContext.getExecutionConfig().getLocale())
                                    .build());
                        } else if (walk) {
                            JsonNode item = originalItems.get(x);
                            if (item.isNull() && defaultNode != null && x < node.size()) {
                                item = defaultNode.deepCopy();
                                ((ArrayNode) node).set(x, item);
                            }
                            this.schema.walk(executionContext, item, rootNode, instanceLocation.append(x), true);
                        } else {
                            this.schema.validate(executionContext, node.get(x), rootNode, instanceLocation.append(x));
                        }
                        evaluated = true;
                    }
                }
            }
            if (currentErrors == executionContext.getErrors().size()) { // No new errors
                valid = true;
            }
        }
        // If the "unevaluatedItems" subschema is applied to any positions within the
        // instance array, it produces an annotation result of boolean true, analogous
        // to the single schema behavior of "items". If any "unevaluatedItems" keyword
        // from any subschema applied to the same instance location produces an
        // annotation value of true, then the combined result from these keywords is
        // also true.
        if (evaluated) {
            executionContext.getAnnotations()
                    .put(Annotation.builder().instanceLocation(instanceLocation)
                            .evaluationPath(executionContext.getEvaluationPath()).schemaLocation(this.schemaLocation)
                            .keyword("unevaluatedItems").value(true).build());
        }
    }

    private static JsonNode getDefaultNode(Schema schema, ExecutionContext executionContext) {
        JsonNode result = schema.getSchemaNode().get("default");
        if (result == null) {
            SchemaRef schemaRef = SchemaRefs.from(schema, executionContext);
            if (schemaRef != null) {
                result = getDefaultNode(schemaRef.getSchema(), executionContext);
            }
        }
        return result;
    }
}
