package com.orderpilot.mcp.rules;

import java.math.BigDecimal;
import java.util.Optional;

import org.springframework.stereotype.Service;

/**
 * Typed access to business rules.
 * Lookup order: exact scope (e.g. "electronics") first, then the default scope "*".
 * A missing rule is a configuration error, so it fails loudly instead of guessing a value.
 */
@Service
public class AppRuleService {

    private final AppRuleRepository repository;

    public AppRuleService(AppRuleRepository repository) {
        this.repository = repository;
    }

    public int getInt(String group, String key) {
        return getInt(group, key, AppRule.DEFAULT_SCOPE);
    }

    public int getInt(String group, String key, String scope) {
        return Integer.parseInt(require(group, key, scope, "INT").ruleValue());
    }

    public BigDecimal getDecimal(String group, String key) {
        return new BigDecimal(require(group, key, AppRule.DEFAULT_SCOPE, "DECIMAL").ruleValue());
    }

    public boolean getBoolean(String group, String key) {
        return Boolean.parseBoolean(require(group, key, AppRule.DEFAULT_SCOPE, "BOOLEAN").ruleValue());
    }

    public String getString(String group, String key) {
        return require(group, key, AppRule.DEFAULT_SCOPE, "STRING").ruleValue();
    }

    private AppRule require(String group, String key, String scope, String expectedType) {
        AppRule rule = find(group, key, scope)
                .or(() -> find(group, key, AppRule.DEFAULT_SCOPE))
                .orElseThrow(() -> new IllegalStateException(
                        "Missing business rule %s.%s (scope %s or *)".formatted(group, key, scope)));
        if (!expectedType.equals(rule.valueType())) {
            throw new IllegalStateException("Business rule %s.%s is %s, expected %s"
                    .formatted(group, key, rule.valueType(), expectedType));
        }
        return rule;
    }

    private Optional<AppRule> find(String group, String key, String scope) {
        String s = scope == null ? AppRule.DEFAULT_SCOPE : scope;
        return repository.findActiveByGroup(group).stream()
                .filter(r -> r.ruleKey().equals(key) && r.scope().equals(s))
                .findFirst();
    }
}
