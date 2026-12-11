package com.orderpilot.mcp.order;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.orderpilot.mcp.order.OrderModels.OrderDetails;
import com.orderpilot.mcp.order.OrderModels.OrderItem;
import com.orderpilot.mcp.order.OrderModels.OrderSummary;
import com.orderpilot.mcp.order.OrderModels.ReturnReason;

@Repository
public class OrderRepository {

    private final JdbcClient jdbc;

    public OrderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<OrderDetails> findByNumber(String orderNumber) {
        List<OrderItem> items = jdbc.sql("""
                        SELECT sku, name, quantity, price_inr FROM order_items
                        WHERE order_number = :n ORDER BY sku""")
                .param("n", orderNumber)
                .query(OrderItem.class)
                .list();

        return jdbc.sql("SELECT * FROM orders WHERE order_number = :n")
                .param("n", orderNumber)
                .query((rs, i) -> new OrderDetails(
                        rs.getString("order_number"),
                        rs.getString("customer_id"),
                        rs.getString("status"),
                        rs.getString("product_category"),
                        rs.getBigDecimal("total_inr"),
                        rs.getObject("placed_on", java.time.LocalDate.class),
                        rs.getObject("delivered_on", java.time.LocalDate.class),
                        rs.getString("carrier"),
                        rs.getString("tracking_number"),
                        items))
                .optional();
    }

    public List<OrderSummary> findByCustomer(String customerId) {
        return jdbc.sql("""
                        SELECT order_number, status, total_inr, placed_on FROM orders
                        WHERE customer_id = :c ORDER BY placed_on DESC""")
                .param("c", customerId)
                .query(OrderSummary.class)
                .list();
    }

    public boolean returnExists(String orderNumber) {
        return jdbc.sql("SELECT count(*) FROM return_requests WHERE order_number = :n")
                .param("n", orderNumber)
                .query(Long.class)
                .single() > 0;
    }

    public void insertReturn(UUID id, String orderNumber, ReturnReason reason, String details, BigDecimal refund) {
        jdbc.sql("""
                        INSERT INTO return_requests (id, order_number, reason, details, status, refund_amount_inr)
                        VALUES (:id, :n, :reason, :details, 'REQUESTED', :refund)""")
                .param("id", id)
                .param("n", orderNumber)
                .param("reason", reason.name())
                .param("details", details)
                .param("refund", refund)
                .update();
    }
}
