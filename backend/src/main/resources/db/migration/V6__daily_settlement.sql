-- 매장별 일 정산과 PG 거래 대사(docs/adr/0018). 이미 있는 결제는 바꾸지 않는다.
CREATE INDEX idx_payment_approved_at ON payment (approved_at);
CREATE INDEX idx_payment_refunded_at ON payment (refunded_at);

CREATE TABLE settlement_day (
    business_date  DATE PRIMARY KEY,
    closed_at      TIMESTAMP
);

CREATE TABLE settlement_item (
    id                  BIGSERIAL PRIMARY KEY,
    business_date       DATE          NOT NULL REFERENCES settlement_day (business_date),
    store_id            BIGINT        NOT NULL REFERENCES store (id),
    payment_id          BIGINT        NOT NULL REFERENCES payment (id),
    type                VARCHAR(10)   NOT NULL,
    amount              BIGINT        NOT NULL,
    fee                 BIGINT        NOT NULL,
    pg_transaction_key  VARCHAR(200)  NOT NULL,
    CONSTRAINT uk_settlement_item_payment_type UNIQUE (payment_id, type),
    CONSTRAINT uk_settlement_item_pg_transaction UNIQUE (pg_transaction_key),
    CONSTRAINT ck_settlement_item_sign CHECK ((type = 'SALE' AND amount >= 0) OR (type = 'REFUND' AND amount <= 0))
);
CREATE INDEX idx_settlement_item_date_store ON settlement_item (business_date, store_id);

CREATE TABLE reconciliation_issue (
    id                  BIGSERIAL PRIMARY KEY,
    issue_key           VARCHAR(230)  NOT NULL,
    business_date       DATE          NOT NULL,
    type                VARCHAR(10)   NOT NULL,
    payment_key         VARCHAR(200)  NOT NULL,
    reason              VARCHAR(20)   NOT NULL,
    pg_transaction_key  VARCHAR(200),
    pg_amount           INTEGER,
    our_amount          INTEGER,
    created_at          TIMESTAMP     NOT NULL,
    resolved_at         TIMESTAMP
);
CREATE UNIQUE INDEX uk_reconciliation_issue_key ON reconciliation_issue (issue_key);
CREATE INDEX idx_reconciliation_issue_payment ON reconciliation_issue (payment_key, type);
CREATE INDEX idx_reconciliation_issue_open ON reconciliation_issue (id) WHERE resolved_at IS NULL;

CREATE TABLE store_settlement (
    id             BIGSERIAL PRIMARY KEY,
    store_id       BIGINT  NOT NULL REFERENCES store (id),
    business_date  DATE    NOT NULL REFERENCES settlement_day (business_date),
    sale_count     BIGINT  NOT NULL,
    sale_amount    BIGINT  NOT NULL,
    refund_count   BIGINT  NOT NULL,
    refund_amount  BIGINT  NOT NULL,
    fee            BIGINT  NOT NULL,
    payout_amount  BIGINT  NOT NULL,
    CONSTRAINT uk_store_settlement UNIQUE (store_id, business_date),
    CONSTRAINT ck_store_settlement_payout CHECK (payout_amount = sale_amount - refund_amount - fee)
);

-- Spring Batch 6.0.4의 schema-postgresql.sql 그대로다. 라이브러리 메이저 버전을 올릴 때 표가 바뀌는지 확인한다.
CREATE TABLE BATCH_JOB_INSTANCE (
    JOB_INSTANCE_ID BIGINT  NOT NULL PRIMARY KEY,
    VERSION BIGINT,
    JOB_NAME VARCHAR(100) NOT NULL,
    JOB_KEY VARCHAR(32) NOT NULL,
    constraint JOB_INST_UN unique (JOB_NAME, JOB_KEY)
);

CREATE TABLE BATCH_JOB_EXECUTION (
    JOB_EXECUTION_ID BIGINT  NOT NULL PRIMARY KEY,
    VERSION BIGINT,
    JOB_INSTANCE_ID BIGINT NOT NULL,
    CREATE_TIME TIMESTAMP NOT NULL,
    START_TIME TIMESTAMP DEFAULT NULL,
    END_TIME TIMESTAMP DEFAULT NULL,
    STATUS VARCHAR(10),
    EXIT_CODE VARCHAR(2500),
    EXIT_MESSAGE VARCHAR(2500),
    LAST_UPDATED TIMESTAMP,
    constraint JOB_INST_EXEC_FK foreign key (JOB_INSTANCE_ID)
    references BATCH_JOB_INSTANCE(JOB_INSTANCE_ID)
);

CREATE TABLE BATCH_JOB_EXECUTION_PARAMS (
    JOB_EXECUTION_ID BIGINT NOT NULL,
    PARAMETER_NAME VARCHAR(100) NOT NULL,
    PARAMETER_TYPE VARCHAR(100) NOT NULL,
    PARAMETER_VALUE VARCHAR(2500),
    IDENTIFYING CHAR(1) NOT NULL,
    constraint JOB_EXEC_PARAMS_FK foreign key (JOB_EXECUTION_ID)
    references BATCH_JOB_EXECUTION(JOB_EXECUTION_ID)
);

CREATE TABLE BATCH_STEP_EXECUTION (
    STEP_EXECUTION_ID BIGINT  NOT NULL PRIMARY KEY,
    VERSION BIGINT NOT NULL,
    STEP_NAME VARCHAR(100) NOT NULL,
    JOB_EXECUTION_ID BIGINT NOT NULL,
    CREATE_TIME TIMESTAMP NOT NULL,
    START_TIME TIMESTAMP DEFAULT NULL,
    END_TIME TIMESTAMP DEFAULT NULL,
    STATUS VARCHAR(10),
    COMMIT_COUNT BIGINT,
    READ_COUNT BIGINT,
    FILTER_COUNT BIGINT,
    WRITE_COUNT BIGINT,
    READ_SKIP_COUNT BIGINT,
    WRITE_SKIP_COUNT BIGINT,
    PROCESS_SKIP_COUNT BIGINT,
    ROLLBACK_COUNT BIGINT,
    EXIT_CODE VARCHAR(2500),
    EXIT_MESSAGE VARCHAR(2500),
    LAST_UPDATED TIMESTAMP,
    constraint JOB_EXEC_STEP_FK foreign key (JOB_EXECUTION_ID)
    references BATCH_JOB_EXECUTION(JOB_EXECUTION_ID)
);

CREATE TABLE BATCH_STEP_EXECUTION_CONTEXT (
    STEP_EXECUTION_ID BIGINT NOT NULL PRIMARY KEY,
    SHORT_CONTEXT VARCHAR(2500) NOT NULL,
    SERIALIZED_CONTEXT TEXT,
    constraint STEP_EXEC_CTX_FK foreign key (STEP_EXECUTION_ID)
    references BATCH_STEP_EXECUTION(STEP_EXECUTION_ID)
);

CREATE TABLE BATCH_JOB_EXECUTION_CONTEXT (
    JOB_EXECUTION_ID BIGINT NOT NULL PRIMARY KEY,
    SHORT_CONTEXT VARCHAR(2500) NOT NULL,
    SERIALIZED_CONTEXT TEXT,
    constraint JOB_EXEC_CTX_FK foreign key (JOB_EXECUTION_ID)
    references BATCH_JOB_EXECUTION(JOB_EXECUTION_ID)
);

CREATE SEQUENCE BATCH_STEP_EXECUTION_SEQ MAXVALUE 9223372036854775807 NO CYCLE;
CREATE SEQUENCE BATCH_JOB_EXECUTION_SEQ MAXVALUE 9223372036854775807 NO CYCLE;
CREATE SEQUENCE BATCH_JOB_INSTANCE_SEQ MAXVALUE 9223372036854775807 NO CYCLE;
