-- Test schema of Section 3.10.1. Only primary keys are indexed on purpose:
-- missing indexes are what QueryDoctor has to find.
CREATE TABLE customers (
    id         bigint PRIMARY KEY,
    full_name  text        NOT NULL,
    email      text        NOT NULL,
    created_at timestamptz NOT NULL
);

CREATE TABLE products (
    id       bigint PRIMARY KEY,
    name     text          NOT NULL,
    category text          NOT NULL,
    price    numeric(10,2) NOT NULL
);

CREATE TABLE orders (
    id           bigint PRIMARY KEY,
    customer_id  bigint        NOT NULL REFERENCES customers (id),
    region       text          NOT NULL,
    status       text          NOT NULL,
    total_amount numeric(10,2) NOT NULL,
    created_at   timestamptz   NOT NULL
);

CREATE TABLE order_items (
    id         bigint PRIMARY KEY,
    order_id   bigint        NOT NULL REFERENCES orders (id),
    product_id bigint        NOT NULL REFERENCES products (id),
    quantity   integer       NOT NULL,
    unit_price numeric(10,2) NOT NULL
);
