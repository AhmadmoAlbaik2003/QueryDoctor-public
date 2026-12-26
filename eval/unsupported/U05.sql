SELECT id FROM orders WHERE customer_id IN (SELECT id FROM customers WHERE email = 'customer1@example.com');
