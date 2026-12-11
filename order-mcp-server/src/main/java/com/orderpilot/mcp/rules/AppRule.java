package com.orderpilot.mcp.rules;

/** One row of the app_rules table. */
public record AppRule(String ruleGroup, String ruleKey, String scope, String ruleValue, String valueType) {

    public static final String DEFAULT_SCOPE = "*";
}
