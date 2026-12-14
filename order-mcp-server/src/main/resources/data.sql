-- Return rules (values from docs/samples/returns-refund-policy.pdf).
-- ON CONFLICT DO NOTHING: a value changed in the table is never overwritten by a restart.
INSERT INTO app_rules (rule_group, rule_key, scope, rule_value, value_type, description) VALUES
  ('returns', 'window_days',            '*',           '30',    'INT',     'Days after delivery to return an item (change of mind)'),
  ('returns', 'window_days',            'electronics', '15',    'INT',     'Return window for electronics'),
  ('returns', 'damage_report_hours',    '*',           '48',    'INT',     'Hours after delivery to report a damaged or wrong item'),
  ('returns', 'change_of_mind_fee_inr', '*',           '99.00', 'DECIMAL', 'Return shipping fee deducted for change-of-mind returns'),
  ('returns', 'approval_limit_inr',     '*',         '5000.00', 'DECIMAL', 'Refunds above this amount need approval by a staff member')
ON CONFLICT (rule_group, rule_key, scope) DO NOTHING;

-- Sample orders. Dates are relative to the day the database is first seeded.
-- ON CONFLICT keeps this safe on every start and with several pods.

INSERT INTO orders (order_number, customer_id, status, product_category, total_inr, placed_on, delivered_on, carrier, tracking_number) VALUES
  ('OP-1042', 'ravi',  'SHIPPED',    'home',        2499.00, current_date - 3,  NULL,              'Delhivery', 'DLV100042'),
  ('OP-1043', 'ravi',  'DELIVERED',  'electronics', 7999.00, current_date - 14, current_date - 10, 'BlueDart',  'BD100043'),
  ('OP-1044', 'ravi',  'DELIVERED',  'fashion',     1299.00, current_date - 45, current_date - 40, 'Delhivery', 'DLV100044'),
  ('OP-1045', 'priya', 'PROCESSING', 'home',         599.00, current_date - 1,  NULL,              NULL,        NULL),
  ('OP-1046', 'priya', 'DELIVERED',  'electronics',12499.00, current_date - 6,  current_date - 2,  'BlueDart',  'BD100046'),
  ('OP-1047', 'priya', 'CANCELLED',  'fashion',      899.00, current_date - 20, NULL,              NULL,        NULL),
  -- Phase 6: a small refund that is approved automatically (no staff approval)
  ('OP-1048', 'ravi',  'DELIVERED',  'home',        1499.00, current_date - 6,  current_date - 1,  'Delhivery', 'DLV100048')
ON CONFLICT (order_number) DO NOTHING;

INSERT INTO order_items (order_number, sku, name, quantity, price_inr) VALUES
  ('OP-1042', 'HOME-LAMP-01',   'Brass table lamp',            1, 2499.00),
  ('OP-1043', 'ELEC-EARBUD-02', 'Wireless earbuds',            1, 7999.00),
  ('OP-1044', 'FASH-JKT-11',    'Denim jacket',                1, 1299.00),
  ('OP-1045', 'HOME-MUG-04',    'Ceramic mugs (set of 2)',     1,  599.00),
  ('OP-1046', 'ELEC-WATCH-07',  'Smartwatch',                  1,12499.00),
  ('OP-1047', 'FASH-SCF-03',    'Cotton scarf',                1,  899.00),
  ('OP-1048', 'HOME-CUSH-05',   'Cushion covers (set of 4)',   1, 1499.00)
ON CONFLICT (order_number, sku) DO NOTHING;
