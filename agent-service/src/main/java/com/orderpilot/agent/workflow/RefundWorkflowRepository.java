package com.orderpilot.agent.workflow;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.orderpilot.agent.workflow.WorkflowModels.RefundWorkflowRecord;

/**
 * Workflow state in Postgres. Status changes are compare-and-set
 * (UPDATE ... WHERE status = expected), so a double click, two browser tabs or two pods
 * can never run the same step twice.
 */
@Repository
public class RefundWorkflowRepository {

    private final JdbcClient jdbc;

    public RefundWorkflowRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(RefundWorkflowRecord w) {
        jdbc.sql("""
                        INSERT INTO refund_workflows
                          (id, conversation_id, customer_id, order_number, reason, status, order_total_inr,
                           deduction_inr, refund_inr, approval_required, eligibility, policy_files)
                        VALUES (:id, :conv, :customer, :order, :reason, :status, :total,
                                :deduction, :refund, :approval, :eligibility, :files)""")
                .param("id", w.id())
                .param("conv", w.conversationId())
                .param("customer", w.customerId())
                .param("order", w.orderNumber())
                .param("reason", w.reason())
                .param("status", w.status())
                .param("total", w.orderTotalInr())
                .param("deduction", w.deductionInr())
                .param("refund", w.refundInr())
                .param("approval", w.approvalRequired())
                .param("eligibility", w.eligibility())
                .param("files", w.policyFiles())
                .update();
    }

    public Optional<RefundWorkflowRecord> findById(UUID id) {
        return jdbc.sql("SELECT * FROM refund_workflows WHERE id = :id")
                .param("id", id)
                .query(RefundWorkflowRepository::map)
                .optional();
    }

    public List<RefundWorkflowRecord> findByStatus(List<String> statuses) {
        return jdbc.sql("SELECT * FROM refund_workflows WHERE status IN (:statuses) ORDER BY created_at")
                .param("statuses", statuses)
                .query(RefundWorkflowRepository::map)
                .list();
    }

    /** true only for the one caller that moved the row from the expected status. */
    public boolean transition(UUID id, String expected, String next) {
        return jdbc.sql("""
                        UPDATE refund_workflows SET status = :next, updated_at = now()
                         WHERE id = :id AND status = :expected""")
                .param("id", id)
                .param("expected", expected)
                .param("next", next)
                .update() == 1;
    }

    public void recordDecision(UUID id, String status, String decidedBy, String note) {
        jdbc.sql("""
                        UPDATE refund_workflows
                           SET status = :status, decided_by = :by, decision_note = :note, updated_at = now()
                         WHERE id = :id""")
                .param("id", id)
                .param("status", status)
                .param("by", decidedBy)
                .param("note", note)
                .update();
    }

    /** Starting a new return for the same order replaces an unconfirmed one. */
    public void cancelOpen(String customerId, String orderNumber) {
        jdbc.sql("""
                        UPDATE refund_workflows SET status = 'CANCELLED', updated_at = now()
                         WHERE customer_id = :customer AND order_number = :order AND status = 'AWAITING_CUSTOMER'""")
                .param("customer", customerId)
                .param("order", orderNumber)
                .update();
    }

    private static RefundWorkflowRecord map(ResultSet rs, int row) throws SQLException {
        return new RefundWorkflowRecord(
                rs.getObject("id", UUID.class),
                rs.getString("conversation_id"),
                rs.getString("customer_id"),
                rs.getString("order_number"),
                rs.getString("reason"),
                rs.getString("status"),
                rs.getBigDecimal("order_total_inr"),
                rs.getBigDecimal("deduction_inr"),
                rs.getBigDecimal("refund_inr"),
                rs.getBoolean("approval_required"),
                rs.getString("eligibility"),
                rs.getString("policy_files"),
                rs.getString("decided_by"),
                rs.getString("decision_note"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
