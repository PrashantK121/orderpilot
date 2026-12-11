package com.orderpilot.mcp.rules;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AppRuleRepository {

    public static final String CACHE = "appRules";

    private static final Logger log = LoggerFactory.getLogger(AppRuleRepository.class);

    private final JdbcClient jdbc;

    public AppRuleRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * All active rules of one group, loaded with one query and cached per group.
     * The cache lives in this pod's memory with a short TTL (see spring.cache.caffeine.spec):
     * losing it costs one query, and a changed rule is picked up by every pod within the TTL.
     */
    @Cacheable(CACHE)
    public List<AppRule> findActiveByGroup(String ruleGroup) {
        // Only runs on a cache miss, so this log line shows exactly when the DB is hit
        log.info("Loading business rules for group '{}' from the database", ruleGroup);
        return jdbc.sql("""
                        SELECT rule_group, rule_key, scope, rule_value, value_type
                        FROM app_rules
                        WHERE rule_group = :group AND active = true""")
                .param("group", ruleGroup)
                .query(AppRule.class)
                .list();
    }
}
